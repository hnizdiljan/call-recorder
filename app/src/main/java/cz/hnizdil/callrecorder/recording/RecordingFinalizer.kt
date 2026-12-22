package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.alsoCalled
import cz.hnizdil.callrecorder.data.sameNumber
import cz.hnizdil.callrecorder.data.withAlsoCalled
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.ui.safeErrorMessage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job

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
    private val enhance: (File, WavBlockPowers, direct: Boolean, withSides: Boolean) -> SpeechEnhancer.Prepared = SpeechEnhancer::prepareAll,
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
        if (wav != null && directIsBetter(wav)) {
            // Nejdřív zápis: po pádu mezi oběma kroky se přesun jen zopakuje a nahrávka stran se nevydá za dva mikrofony.
            val before = call
            call = call.copy(micMode = MicMode.DIRECT, levelsCsv = null)
            if (dao.update(call) == 0) return storage.deleteFiles(call)
            if (runCatching { Files.move(storage.directFor(wav).toPath(), wav.toPath(), StandardCopyOption.REPLACE_EXISTING) }.isFailure) {
                call = before
                dao.update(call)
            }
        }
        wav?.let(storage::directFor)?.delete()
        val m4a = wav?.let(storage::m4aFor)
        val flac = wav?.let(storage::flacFor)
        val endedAt = call.endedAt ?: wav?.lastModified()?.takeIf { it > 0 } ?: clock()

        // Nepřijatý hovor ani hovor s tím, kdo se nahrávat nemá, nezanechá stopu, ani když se nic nenahrálo.
        val info = lookUp(call, endedAt)
        val rule = privacy(call, info)
        if (info?.unanswered == true || rule == PrivacyRule.NO_RECORD) {
            storage.deleteFiles(call)
            dao.delete(call)
            return
        }
        if (wav == null || !wav.exists()) {
            if (m4a != null && m4a.length() > 0) {
                // Převod proběhl, jen se nestihl zapsat výsledek.
                commit(callId, call.levelsCsv?.parseLevelsCsv().orEmpty(), endedAt, m4a, flac?.takeIf { it.length() > 0 }, keptWarning)
            } else {
                dao.update(call.copy(status = CallStatus.FAILED, errorMessage = tr("Nahrávka chybí")))
            }
            return
        }
        if (!WavWriter.repairHeader(wav)) {
            wav.delete()
            dao.update(call.copy(endedAt = endedAt, wavPath = null, status = CallStatus.FAILED, errorMessage = tr("Nahrávka je prázdná")))
            return
        }
        if (info != null) {
            // Jméno je v seznamu vidět hned, převod zvuku může u dlouhého hovoru trvat.
            call = call.with(info).copy(localOnly = rule != null)
            if (dao.update(call) == 0) return storage.deleteFiles(call)
        }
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
                    errorMessage = tr("Převod zvuku se nepovedl ({0})", e.javaClass.simpleName),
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

    /**
     * Po pádu uprostřed hovoru zůstane přímý záznam vedle nahrávky z mikrofonu. Když je stejně dlouhý a slyšet jsou obě
     * strany, nahradí ji: mikrofon při něm nahrává jen jako záloha. Nahradí ji i tehdy, když mikrofon nahrál výrazně méně.
     */
    private fun directIsBetter(wav: File): Boolean {
        val direct = storage.directFor(wav)
        if (!direct.exists()) return false
        return runCatching {
            WavWriter.repairHeader(direct) && (seconds(wav) < seconds(direct) * 0.9 || seconds(direct) >= seconds(wav) * 0.9 &&
                SpeechAnalysis.measureBlockPowers(direct).powers.all { side -> side.any { it > AUDIBLE_POWER } })
        }.getOrDefault(false)
    }

    private fun seconds(wav: File): Double {
        val bytes = wav.length() - WavWriter.HEADER_SIZE
        return if (bytes <= 0) 0.0 else WavSource(wav).use { bytes / (2.0 * it.channels * it.sampleRate) }
    }

    /** Převede upravený zvuk; když úprava selže, použije původní. */
    private suspend fun encodeForListening(
        wav: File, m4a: File, direct: Boolean, analysis: WavBlockPowers?, withSides: Boolean,
    ): SpeechEnhancer.Prepared? {
        val job = currentCoroutineContext().job
        fun encodePlain() = MonoSource(WavSource(wav)).use { encoder.encode(it.whileActive(job), m4a) }
        val prepared = try {
            analysis?.let { enhance(wav, it, direct, withSides) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (prepared != null) {
            try {
                prepared.openMain().use { encoder.encode(it.whileActive(job), m4a) }
                return prepared
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Úprava selhala při čtení; zkusíme původní zvuk.
            }
        }
        encodePlain()
        return null
    }

    /** Strany zvlášť jen zpřesňují přepis; když se nepovedou obě, přepíše se společná nahrávka. */
    private suspend fun encodeSides(wav: File, prepared: SpeechEnhancer.Prepared?) {
        val sides = storage.sidesFor(wav)
        val job = currentCoroutineContext().job
        try {
            sides.forEachIndexed { channel, file ->
                val source = prepared?.openSide?.invoke(channel) ?: SpeechEnhancer.openSide(wav, channel)
                source.use { sideEncoder.encode(it.whileActive(job), file) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sides.forEach { it.delete() }
        }
    }

    /** Bezztrátová záloha původního zvuku; když FLAC nejde vytvořit, zůstane zálohou samotný WAV. */
    private suspend fun backUp(wav: File, flac: File): File = try {
        val job = currentCoroutineContext().job
        WavSource(wav).use { backupEncoder.encode(it.whileActive(job), flac) }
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

    /**
     * Číslo, které telefon ukázal během hovoru, patří k nahrávce určitě; výpis ho jen doplňuje. Další lidé z výpisu
     * a přepsané jméno z aplikace se uloží také, ať se na ně vztahuje i pravidlo změněné později.
     */
    private fun CallEntity.with(info: CallInfo): CallEntity {
        val known = named(info)
        val more = others(this, info).flatMap { listOfNotNull(it.name, it.number) } + listOfNotNull(contactName.takeIf { it != known.contactName })
        return known.withAlsoCalled(alsoCalled + more)
    }

    private fun CallEntity.named(info: CallInfo) =
        if (phoneNumber != null) copy(
            contactName = contactName ?: info.contactName.takeIf { info.number != null && sameNumber(info.number, phoneNumber) }, direction = info.direction,
        )
        // Nejistý záznam je nejspíš předchozí běžný hovor; jméno z oznámení aplikace nesmí přepsat.
        else if (app != null && contactName != null && !info.certain) this
        else copy(phoneNumber = info.number, contactName = info.contactName, direction = info.direction)

    /**
     * Pravidlo pro soukromé kontakty. Číslo z průběhu hovoru je spolehlivější než výpis, ve kterém může být zatím jen
     * hovor předchozí; podle nejistého záznamu se proto nemaže, hovor jen zůstane v telefonu. Zůstane v něm i ten,
     * u kterého se neví, s kým byl, pokud nějaká pravidla jsou.
     */
    private suspend fun privacy(call: CallEntity, info: CallInfo?): PrivacyRule? {
        // U hovoru z aplikace je číslo neznámé, zato jméno z jejího oznámení platí víc než výpis běžných hovorů.
        val inApp = if (call.app != null && call.phoneNumber == null) call.contactName?.let { ruleFor(null, it) } else null
        if (inApp != null) {
            // Smazat jde jen hovor, ve kterém nikdo jiný být nemohl.
            val joined = call.alsoCalled.isNotEmpty() || info != null && (info.certain || info.others.isNotEmpty())
            return if (inApp == PrivacyRule.NO_RECORD && !call.localOnly && !joined) inApp else PrivacyRule.LOCAL_ONLY
        }
        val rule = if (call.phoneNumber != null) ruleFor(call.phoneNumber, call.contactName) else info?.let { ruleFor(it.number, it.contactName) }
        val others = others(call, info)
        // Smazat jde jen hovor, ve kterém určitě nebyl nikdo jiný. Opakovaný pokus už má číslo z výpisu uložené; jednou
        // nejistý hovor zůstává nejistý.
        val shared = call.localOnly || others.isNotEmpty() || call.alsoCalled.isNotEmpty() || call.phoneNumber == null && (info?.certain == false || call.app != null)
        return when {
            rule == PrivacyRule.NO_RECORD && shared -> PrivacyRule.LOCAL_ONLY
            rule != null -> rule
            call.localOnly -> PrivacyRule.LOCAL_ONLY
            others.any { ruleFor(it.number, it.name) != null } -> PrivacyRule.LOCAL_ONLY
            call.alsoCalled.any { if (it.isEmpty()) anyRules() else ruleFor(it, it) != null } -> PrivacyRule.LOCAL_ONLY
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

    private companion object {
        /** Výkon zvuku asi −50 dB; řeč ho překročí vždy, šum linky ne. */
        const val AUDIBLE_POWER = 1e-5f
    }
}
