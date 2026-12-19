package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.settings.MicMode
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
    private val openEnhanced: (wav: File, direct: Boolean) -> PcmSource = SpeechEnhancer::open,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Označí hovor jako nezpracovaný (např. po vyčerpání pokusů workeru); hotový hovor nemění. */
    suspend fun markFailed(callId: Long, message: String) {
        val call = dao.getById(callId) ?: return
        if (call.status == CallStatus.RECORDED) return
        dao.update(call.copy(status = CallStatus.FAILED, errorMessage = message))
    }

    suspend fun finalize(callId: Long) {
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
        val info = lookUp(call.startedAt, endedAt)
        if (info?.unanswered == true) {
            storage.deleteFiles(call)
            dao.delete(call)
            return
        }
        if (info != null) {
            // Jméno je v seznamu vidět hned, převod zvuku může u dlouhého hovoru trvat.
            call = call.copy(phoneNumber = info.number, contactName = info.contactName, direction = info.direction)
            if (dao.update(call) == 0) return storage.deleteFiles(call)
        }
        // Zůstane jen po pádu uprostřed hovoru; platí nahrávka z mikrofonu.
        storage.directFor(wav).delete()
        val levels = call.levelsCsv?.parseLevelsCsv() ?: LevelMeter.measureWav(wav)
        try {
            encodeForListening(wav, m4a!!, direct = call.micMode == MicMode.DIRECT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            dao.update(
                call.copy(
                    endedAt = endedAt, levelsCsv = levels.toLevelsCsv(), status = CallStatus.FAILED,
                    errorMessage = "Převod zvuku selhal: ${e.message}",
                ),
            )
            return
        }
        // Jen pomůcka pro rozlišení mluvčích, nahrávku nesmí ohrozit.
        runCatching { ChannelLevels.measure(wav).write(storage.levelsFor(wav)) }
        val original = backUp(wav, flac!!)
        commit(callId, levels, endedAt, m4a, original, keptWarning, info)
        // WAV se maže až po zapsání výsledku – pád nebo opakování nikdy nepřijde o audio.
        if (original != wav) wav.delete()
    }

    /** Převede upravený zvuk; když úprava selže, použije původní. */
    private fun encodeForListening(wav: File, m4a: File, direct: Boolean) {
        try {
            openEnhanced(wav, direct).use { encoder.encode(it, m4a) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MonoSource(WavSource(wav)).use { encoder.encode(it, m4a) }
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
    private suspend fun lookUp(startedAt: Long, endedAt: Long): CallInfo? = try {
        callInfo.lookup(startedAt, endedAt).takeIf { it.direction != CallDirection.UNKNOWN || it.number != null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** [known]: údaje zjištěné před převodem zvuku; když chyběly, mohly se do výpisu zapsat mezitím. */
    private suspend fun commit(
        callId: Long, levels: List<Int>, endedAt: Long, m4a: File, original: File?, warning: String?, known: CallInfo? = null,
    ) {
        // Když uživatel hovor mezitím smazal, nesmí po něm zůstat zvuk.
        fun deleteOutputs() = listOfNotNull(m4a, original, storage.levelsFor(m4a)).forEach { it.delete() }
        val call = dao.getById(callId) ?: return deleteOutputs()
        val info = known ?: lookUp(call.startedAt, endedAt) ?: CallInfo(call.phoneNumber, call.contactName, call.direction)
        if (info.unanswered) {
            deleteOutputs()
            dao.delete(call)
            return
        }
        val silent = SilenceDetector.isMostlySilent(levels)
        val updated = dao.update(
            call.copy(
                endedAt = endedAt,
                durationSec = call.durationSec ?: levels.size,
                wavPath = null,
                audioPath = m4a.path,
                originalPath = original?.path,
                phoneNumber = info.number,
                contactName = info.contactName,
                direction = info.direction,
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
