package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.sameNumber
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.ui.safeErrorMessage
import java.io.File
import kotlinx.coroutines.CancellationException

/**
 * Dokončí nahrávku po hovoru: oprava WAV, upravené M4A pro přehrávání a přepis, bezztrátová
 * záloha původního zvuku, údaje o hovoru a kontrola ticha.
 */
class RecordingFinalizer(
    private val dao: CallDao,
    private val storage: CallStorage,
    private val encoder: AudioEncoder,
    private val backupEncoder: AudioEncoder,
    private val callInfo: CallInfoProvider,
    private val notifier: RecordingNotifier,
    private val ruleFor: suspend (number: String?, name: String?) -> PrivacyRule? = { _, _ -> null },
    private val anyRules: suspend () -> Boolean = { false },
    private val sideEncoder: AudioEncoder = encoder,
    private val splitSides: suspend () -> Boolean = { false },
    private val openEnhanced: ((wav: File, direct: Boolean) -> PcmSource)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Označí hovor jako nezpracovaný (např. po vyčerpání pokusů workeru); hotový hovor nemění. */
    suspend fun markFailed(callId: Long, message: String) {
        val call = dao.getById(callId) ?: return
        if (call.status == CallStatus.RECORDED) return
        dao.update(call.copy(status = CallStatus.FAILED, errorMessage = message))
    }

    /** [again]: předchozí pokus systém zastavil, teď se dělá jen to nejnutnější. */
    suspend fun finalize(callId: Long, again: Boolean = false) {
        var call = dao.getById(callId) ?: return
        if (call.status == CallStatus.RECORDED) {
            deleteLeftoverWav(call)
            return
        }
        // Varování z nahrávání (přerušení) zůstává; chyba předchozího pokusu o zpracování ne.
        val keptWarning = call.errorMessage.takeIf { call.status != CallStatus.FAILED }
        val wav = call.wavPath?.let(::File)
        val m4a = wav?.let(storage::m4aFor)
        val flac = wav?.let(storage::flacFor)
        val endedAt = call.endedAt ?: wav?.lastModified()?.takeIf { it > 0 } ?: clock()

        if (wav == null || !wav.exists()) {
            if (m4a != null && m4a.length() > 0) {
                // Převod proběhl, jen se nestihl zapsat výsledek.
                commit(callId, call.levelsCsv?.parseLevelsCsv().orEmpty(), endedAt, m4a, flac?.takeIf { it.length() > 0 }, keptWarning)
            } else {
                dao.update(call.copy(status = CallStatus.FAILED, errorMessage = "Nahrávka chybí"))
            }
            return
        }
        if (!WavWriter.repairHeader(wav)) {
            dao.update(call.copy(endedAt = endedAt, status = CallStatus.FAILED, errorMessage = "Nahrávka je prázdná"))
            return
        }
        val info = lookUp(call, endedAt)
        val rule = privacy(call, info)
        if (info?.unanswered == true || rule == PrivacyRule.NO_RECORD) {
            storage.deleteFiles(call)
            dao.delete(call)
            return
        }
        if (info != null) {
            // Jméno je v seznamu vidět hned, převod zvuku může u dlouhého hovoru trvat.
            call = call.with(info).copy(localOnly = rule != null)
            if (dao.update(call) == 0) return storage.deleteFiles(call)
        }
        // Zůstane jen po pádu uprostřed hovoru; platí nahrávka z mikrofonu.
        storage.directFor(wav).delete()
        val direct = call.micMode == MicMode.DIRECT
        val needLevels = call.levelsCsv == null
        // Jeden průchod WAV změří výkon po 50 ms pro mix, strany, ChannelLevels i případný LevelMeter.
        val analysis = runCatching { SpeechAnalysis.measureBlockPowers(wav, measureLevels = needLevels) }.getOrNull()
        val levels = call.levelsCsv?.parseLevelsCsv() ?: analysis?.levels ?: LevelMeter.measureWav(wav)
        val wantSides = direct && !again && runCatching { splitSides() }.getOrDefault(false)
        val prepared = try {
            encodeForListening(wav, m4a!!, direct, analysis, wantSides)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            dao.update(
                call.copy(
                    endedAt = endedAt, levelsCsv = levels.toLevelsCsv(), status = CallStatus.FAILED,
                    errorMessage = safeErrorMessage("Převod zvuku selhal", e),
                ),
            )
            return
        }
        if (wantSides) encodeSides(wav, prepared)
        // Jen pomůcka pro rozlišení mluvčích, nahrávku nesmí ohrozit.
        runCatching {
            val channelLevels = if (analysis != null && analysis.sampleRate % SpeechAnalysis.BLOCKS_PER_SECOND == 0) {
                ChannelLevels.fromBlockPowers(analysis)
            } else {
                ChannelLevels.measure(wav)
            }
            channelLevels.write(storage.levelsFor(wav))
        }
        val original = backUp(wav, flac!!)
        commit(callId, levels, endedAt, m4a, original, keptWarning, info)
        // WAV se maže až po zapsání výsledku – pád nebo opakování nikdy nepřijde o audio.
        if (original != wav) wav.delete()
    }

    /** Převede upravený zvuk; když úprava selže, použije původní. */
    private fun encodeForListening(
        wav: File, m4a: File, direct: Boolean, analysis: WavBlockPowers?, withSides: Boolean,
    ): SpeechEnhancer.Prepared? {
        val custom = openEnhanced
        if (custom != null) {
            try {
                custom(wav, direct).use { encoder.encode(it, m4a) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MonoSource(WavSource(wav)).use { encoder.encode(it, m4a) }
            }
            return null
        }
        val prepared = try {
            analysis?.let { SpeechEnhancer.prepareAll(wav, it, direct, withSides) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (prepared != null) {
            try {
                prepared.openMain().use { encoder.encode(it, m4a) }
                return prepared
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Úprava selhala při čtení; zkusíme původní zvuk.
            }
        }
        MonoSource(WavSource(wav)).use { encoder.encode(it, m4a) }
        return null
    }

    /** Strany zvlášť jen zpřesňují přepis; když se nepovedou obě, přepíše se společná nahrávka. */
    private fun encodeSides(wav: File, prepared: SpeechEnhancer.Prepared?) {
        val sides = storage.sidesFor(wav)
        try {
            sides.forEachIndexed { channel, file ->
                val source = prepared?.openSide?.invoke(channel) ?: SpeechEnhancer.openSide(wav, channel)
                source.use { sideEncoder.encode(it, file) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sides.forEach { it.delete() }
        }
    }

    /** Bezztrátová záloha původního zvuku; když FLAC nejde vytvořit, zůstane zálohou samotný WAV. */
    private fun backUp(wav: File, flac: File): File = try {
        WavSource(wav).use { backupEncoder.encode(it, flac) }
        flac
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        wav
    }

    /** Proces mohl skončit mezi zápisem výsledku a smazáním WAV. */
    private fun deleteLeftoverWav(call: CallEntity) {
        val original = call.originalPath?.let(::File) ?: return
        if (original.extension == "flac" && original.length() > 0) storage.wavFor(original).delete()
    }

    /** Údaje o hovoru nesmí stát nahrávku; null = ve výpisu zatím nejsou. */
    private suspend fun lookUp(call: CallEntity, endedAt: Long): CallInfo? = try {
        callInfo.lookup(call.startedAt, endedAt, call.phoneNumber).takeIf { it.direction != CallDirection.UNKNOWN || it.number != null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Číslo, které telefon ukázal během hovoru, patří k nahrávce určitě; výpis ho jen doplňuje. */
    private fun CallEntity.with(info: CallInfo) =
        if (phoneNumber != null) copy(
            contactName = contactName ?: info.contactName.takeIf { info.number != null && sameNumber(info.number, phoneNumber) }, direction = info.direction,
        )
        else copy(phoneNumber = info.number, contactName = info.contactName, direction = info.direction)

    /**
     * Pravidlo pro soukromé kontakty. Číslo z průběhu hovoru je spolehlivější než výpis, ve kterém může být zatím jen
     * hovor předchozí; podle nejistého záznamu se proto nemaže, hovor jen zůstane v telefonu. Zůstane v něm i ten,
     * u kterého se neví, s kým byl, pokud nějaká pravidla jsou.
     */
    private suspend fun privacy(call: CallEntity, info: CallInfo?): PrivacyRule? {
        val rule = if (call.phoneNumber != null) ruleFor(call.phoneNumber, call.contactName) else info?.let { ruleFor(it.number, it.contactName) }
        return when {
            // Opakovaný pokus už má číslo z výpisu uložené; jednou nejistý hovor zůstává nejistý.
            rule == PrivacyRule.NO_RECORD && (call.localOnly || call.phoneNumber == null && info?.certain == false) -> PrivacyRule.LOCAL_ONLY
            rule != null -> rule
            call.localOnly -> PrivacyRule.LOCAL_ONLY
            others(call, info).any { ruleFor(it.number, it.name) != null } -> PrivacyRule.LOCAL_ONLY
            call.phoneNumber == null && (info == null || !info.certain) && anyRules() -> PrivacyRule.LOCAL_ONLY
            else -> null
        }
    }

    /** Kdo další byl v nahrávce slyšet; patří k nim i záznam s jiným číslem, než jaké telefon ukázal. */
    private fun others(call: CallEntity, info: CallInfo?): List<Caller> {
        if (info == null) return emptyList()
        val logged = Caller(info.number, info.contactName)
        val known = call.phoneNumber
        return info.others + listOfNotNull(logged.takeIf { known != null && info.number != null && info.certain && !sameNumber(known, info.number) })
    }

    /** [known]: údaje zjištěné před převodem zvuku; když chyběly, mohly se do výpisu zapsat mezitím. */
    private suspend fun commit(
        callId: Long, levels: List<Int>, endedAt: Long, m4a: File, original: File?, warning: String?, known: CallInfo? = null,
    ) {
        // Když uživatel hovor mezitím smazal, nesmí po něm zůstat zvuk.
        fun deleteOutputs() = (listOfNotNull(m4a, original, storage.levelsFor(m4a)) + storage.sidesFor(m4a)).forEach { it.delete() }
        val call = dao.getById(callId) ?: return deleteOutputs()
        val info = known ?: lookUp(call, endedAt) ?: CallInfo(call.phoneNumber, call.contactName, call.direction, certain = false)
        val rule = privacy(call, info)
        if (info.unanswered || rule == PrivacyRule.NO_RECORD) {
            deleteOutputs()
            dao.delete(call)
            return
        }
        val silent = SilenceDetector.isMostlySilent(levels)
        val updated = dao.update(
            call.with(info).copy(
                endedAt = endedAt,
                durationSec = call.durationSec ?: levels.size,
                wavPath = null,
                audioPath = m4a.path,
                originalPath = original?.path,
                localOnly = rule != null,
                levelsCsv = levels.toLevelsCsv(),
                silentWarning = silent,
                status = CallStatus.RECORDED,
                errorMessage = warning,
            ),
        )
        if (updated == 0) return deleteOutputs()
        if (silent) notifier.showSilent(callId)
    }
}
