package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

fun interface TranscriptNotifier {
    fun showTranscriptFailed(callId: Long, message: String)
}

/** Přepis jednoho hovoru: odeslání do zvolené služby, určení mluvčích, uložení a úklid zálohy zvuku. */
class TranscriptionProcessor(
    private val calls: CallDao,
    private val transcripts: TranscriptDao,
    private val storage: CallStorage,
    private val azure: AzureSettingsStore,
    private val transcriber: Transcriber,
    private val gemini: Transcriber,
    private val scheduler: StepScheduler,
    private val summaryScheduler: StepScheduler,
    private val notifier: TranscriptNotifier,
) : CallStep {
    /** Po dokončení nahrávky; tiché nahrávky se neposílají, jejich přepis by byl zbytečný. */
    suspend fun startAfterRecording(callId: Long) {
        val call = calls.getById(callId) ?: return
        if (call.status != CallStatus.RECORDED || call.silentWarning) return
        try {
            val settings = azure.current()
            if (!settings.autoTranscribe || !settings.isConfigured) return
            if (transcripts.claimForAuto(callId) == 1) scheduler.enqueue(callId, restart = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(callId, "Přepis se nepodařilo spustit (${e.javaClass.simpleName})")
        }
    }

    /** Ruční spuštění nebo opakování. Odchod z obrazovky ho nesmí přerušit v půlce. */
    suspend fun request(callId: Long) = withContext(NonCancellable) {
        if (transcripts.setStatus(callId, StepStatus.QUEUED, null) == 1) scheduler.enqueue(callId, restart = true)
    }

    /** Doplní přepis všem hovorům, které ho nemají; tiché nahrávky vynechá. Vrací jejich počet. */
    suspend fun requestMissing(): Int = transcripts.findMissing().onEach { request(it) }.size

    /** Po startu služby nebo aplikace naváže na přepisy, kterým se ztratila naplánovaná úloha. */
    suspend fun recover() =
        transcripts.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).forEach { scheduler.enqueue(it, restart = false) }

    override suspend fun run(callId: Long): Outcome {
        val call = calls.getById(callId) ?: return Outcome.DONE
        return try {
            val settings = azure.current()
            if (!settings.isConfigured) return fail(callId, "Chybí připojení k Azure")
            val audio = call.audioPath?.let(::File)?.takeIf { it.exists() } ?: return fail(callId, "Nahrávka chybí")
            transcripts.setStatus(callId, StepStatus.RUNNING, null)
            val (readFile, phrases) = transcribe(call, audio, settings)
            if (phrases.isEmpty() && transcripts.countPhrases(callId) > 0) {
                return fail(callId, "V nahrávce nebyla rozpoznaná řeč, zůstal původní přepis")
            }
            save(call, audio, phrases, deleteBackup = readFile == audio && phrases.isNotEmpty())
            Outcome.DONE
        } catch (e: CancellationException) {
            withContext(NonCancellable) { transcripts.requeue(callId) }
            throw e
        } catch (e: ServiceException.Temporary) {
            transcripts.setStatus(callId, StepStatus.QUEUED, e.message)
            Outcome.RETRY
        } catch (e: ServiceException) {
            fail(callId, e.message!!)
        } catch (e: Exception) {
            // Podrobnosti výjimky by mohly obsahovat části přepisu, stačí její druh.
            fail(callId, "Přepis selhal (${e.javaClass.simpleName})")
        }
    }

    override suspend fun giveUp(callId: Long) {
        val call = calls.getById(callId) ?: return
        fail(callId, call.transcriptError ?: "Služba pro přepis neodpovídá")
    }

    /** Vrátí věty a soubor, který služba přečetla. */
    private suspend fun transcribe(call: CallEntity, audio: File, settings: AzureSettings): Pair<File, List<TranscribedPhrase>> {
        val vocabulary = (listOfNotNull(call.contactName) + settings.vocabulary).distinct()
        if (usesGemini(settings, call.durationSec)) return audio to gemini.transcribe(audio, settings, vocabulary)
        return try {
            audio to transcriber.transcribe(audio, settings, vocabulary)
        } catch (e: ServiceException.BadAudio) {
            val original = call.originalPath?.let(::File)?.takeIf { it.exists() } ?: throw e
            original to transcriber.transcribe(original, settings, vocabulary)
        }
    }

    /**
     * Záloha původního zvuku po přepisu splnila účel. Maže se ale jen tehdy, když služba přečetla
     * upravenou nahrávku – jinak by mohla zůstat jediná, a přitom poškozená kopie.
     */
    private suspend fun save(call: CallEntity, audio: File, phrases: List<TranscribedPhrase>, deleteBackup: Boolean) {
        val levels = ChannelLevels.read(storage.levelsFor(audio))
        val mine = SpeakerSides.mySpeakers(phrases, levels, call.direction, call.headsetWarning, call.onlyMyVoice)
        fun isMine(phrase: TranscribedPhrase): Boolean =
            (if (call.micMode == MicMode.DIRECT) SpeakerSides.isMineByChannel(phrase, levels) else null) ?: (phrase.speaker in mine)
        val saved = transcripts.replace(
            call.id,
            phrases.map {
                PhraseEntity(
                    callId = call.id, speaker = it.speaker, isMe = isMine(it),
                    startMs = it.startMs, durationMs = it.durationMs, text = it.text,
                )
            },
        )
        // Ke shrnutí je hovor zařazený už v databázi; kdyby se úloha nenaplánovala, naváže na něj recover().
        if (saved && phrases.isNotEmpty()) runCatching { summaryScheduler.enqueue(call.id, restart = true) }
        val original = call.originalPath
        if (!saved || !deleteBackup || original == null) return
        File(original).delete()
        transcripts.clearOriginal(call.id)
    }

    private suspend fun fail(callId: Long, message: String): Outcome {
        if (transcripts.setStatus(callId, StepStatus.FAILED, message) == 1) notifier.showTranscriptFailed(callId, message)
        return Outcome.FAILED
    }
}
