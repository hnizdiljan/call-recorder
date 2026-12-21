package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mustNotLeave
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.recording.isPlayable
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    private val isPlayable: (File, Int?) -> Boolean = ::isPlayable,
    /** Přepis staženým modelem v telefonu a jeho fronta (bez sítě, na popředí). */
    private val local: Transcriber = Transcriber { _, _, _ -> throw ServiceException.Rejected("Přepis v telefonu tu není") },
    private val localReady: (String) -> Boolean = { false },
    private val localScheduler: StepScheduler = scheduler,
) : CallStep {
    /** Má přepis z čeho vzniknout: stažený model, nebo připojení k Azure. */
    private fun canRun(settings: AzureSettings) =
        if (settings.transcribesLocally) localReady(settings.localModel) else settings.isConfigured

    private fun queueFor(settings: AzureSettings) = if (settings.transcribesLocally) localScheduler else scheduler

    /** Hovor, který nesmí z telefonu, jde přepsat jen v telefonu. */
    private fun forbidden(call: CallEntity, settings: AzureSettings) = call.mustNotLeave && !settings.transcribesLocally

    /** Po dokončení nahrávky; tiché nahrávky se neposílají, jejich přepis by byl zbytečný. */
    suspend fun startAfterRecording(callId: Long) {
        val call = calls.getById(callId) ?: return
        if (call.status != CallStatus.RECORDED || call.silentWarning) return
        try {
            val settings = azure.current()
            if (!settings.transcribes) return dropOriginal(call)
            if (!settings.autoTranscribe || !canRun(settings)) return
            if (transcripts.claimForAuto(callId, inPhone = settings.transcribesLocally) == 1) queueFor(settings).enqueue(callId, restart = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(callId, "Přepis se nepodařilo spustit (${e.javaClass.simpleName})")
        }
    }

    /** Bez přepisu by se původní zvuk nikdy nesmazal. Čitelná nahrávka k přehrání ho nahradí. */
    private suspend fun dropOriginal(call: CallEntity) {
        val original = call.originalPath ?: return
        val audio = call.audioPath?.let(::File) ?: return
        if (original == audio.path || !isPlayable(audio, call.durationSec)) return
        File(original).delete()
        transcripts.clearOriginal(call.id)
    }

    /** Ruční spuštění nebo opakování. Odchod z obrazovky ho nesmí přerušit v půlce. */
    suspend fun request(callId: Long) = withContext(NonCancellable) {
        val settings = azure.current()
        // Při přepisu v telefonu nesmíme nastavit sendApproved=1, jinak by soukromý hovor směl odejít do cloudového shrnutí.
        if (!settings.transcribesLocally) transcripts.approve(callId)
        if (transcripts.setStatus(callId, StepStatus.QUEUED, null) == 1) queueFor(settings).enqueue(callId, restart = true)
    }

    /** Doplní přepis všem hovorům, které ho nemají; tiché nahrávky vynechá. Vrací jejich počet. */
    suspend fun requestMissing(): Int = withContext(NonCancellable) {
        val settings = azure.current()
        val ids = transcripts.findMissing(inPhone = settings.transcribesLocally)
        if (ids.isEmpty()) return@withContext 0
        val queue = queueFor(settings)
        val limit = maxActive(settings)
        var scheduled = 0
        for (id in ids) {
            // Hromadný lokální přepis nesmí udělit souhlas s odesláním soukromých hovorů do cloudu.
            if (!settings.transcribesLocally) transcripts.approve(id)
            if (transcripts.setStatus(id, StepStatus.QUEUED, null) == 1 && scheduled < limit) {
                queue.enqueue(id, restart = true)
                scheduled++
            }
        }
        ids.size
    }

    /** Po startu služby nebo aplikace naváže na přepisy, kterým se ztratila naplánovaná úloha. */
    suspend fun recover() {
        val settings = azure.current()
        val queue = queueFor(settings)
        transcripts.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING)
            .take(maxActive(settings))
            .forEach { queue.enqueue(it, restart = false) }
    }

    private fun maxActive(settings: AzureSettings) = if (settings.transcribesLocally) MAX_ACTIVE_LOCAL else MAX_ACTIVE_CLOUD

    /** Posune další čekající hovory do WorkManageru, aby jich běželo nejvýš [maxActive] najednou. */
    private suspend fun drainNext(settings: AzureSettings?) = runCatching {
        val s = settings ?: azure.current()
        val queue = queueFor(s)
        transcripts.findCallIds(StepStatus.QUEUED)
            .take(maxActive(s))
            .forEach { queue.enqueue(it, restart = false) }
    }

    override suspend fun run(callId: Long): Outcome {
        val call = calls.getById(callId)
        if (call == null) {
            drainNext(null)
            return Outcome.DONE
        }
        var resolvedSettings: AzureSettings? = null
        val outcome = try {
            val settings = azure.current()
            resolvedSettings = settings
            if (forbidden(call, settings) || !settings.transcribes) {
                transcripts.setStatus(callId, if (transcripts.countPhrases(callId) > 0) StepStatus.DONE else StepStatus.NONE, null)
                Outcome.DONE
            } else if (!canRun(settings)) {
                fail(callId, if (settings.transcribesLocally) "Model pro přepis v telefonu není stažený" else "Chybí připojení k Azure")
            } else if (settings.transcribesLocally && call.transcriptStatus == StepStatus.RUNNING) {
                // Rozběhnutý přepis v telefonu ukončil pád aplikace (knihovna modelu, nedostatek paměti). Úloha by
                // spadla znovu a dokola; zrušení běhu systémem vrací přepis do fronty, ne sem.
                fail(callId, "Přepis v telefonu se nedokončil, aplikace během něj skončila. Zkuste to znovu nebo zvolte jiný model.")
            } else {
                val audio = call.audioPath?.let(::File)?.takeIf { it.exists() }
                if (audio == null) {
                    fail(callId, "Nahrávka chybí")
                } else {
                    transcripts.setStatus(callId, StepStatus.RUNNING, null)
                    val heard = transcribe(call, audio, settings)
                    if (heard.phrases.isEmpty() && transcripts.countPhrases(callId) > 0) {
                        fail(callId, "V nahrávce nebyla rozpoznaná řeč, zůstal původní přepis")
                    } else {
                        save(call, audio, heard)
                        Outcome.DONE
                    }
                }
            }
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
        if (outcome != Outcome.RETRY) drainNext(resolvedSettings)
        return outcome
    }

    override suspend fun giveUp(callId: Long) {
        val call = calls.getById(callId)
        if (call != null) fail(callId, call.transcriptError ?: "Služba pro přepis neodpovídá")
        // I po vyčerpání pokusů musíme posunout další čekající hovory, jinak by se dávka zastavila.
        drainNext(null)
    }

    /** [fromOriginal]: služba přečetla až původní zvuk, ne upravenou nahrávku. [bySides]: mluvčí je strana hovoru. */
    private class Heard(val phrases: List<TranscribedPhrase>, val fromOriginal: Boolean = false, val bySides: Boolean = false)

    private suspend fun transcribe(call: CallEntity, audio: File, settings: AzureSettings): Heard {
        val vocabulary = (listOfNotNull(call.contactName) + settings.vocabulary).distinct()
        val service = when {
            settings.transcribesLocally -> local
            usesGemini(settings, call.durationSec) -> gemini
            else -> transcriber
        }
        transcribeSides(call, audio, settings, service, vocabulary)?.let { return it }
        return try {
            Heard(service.transcribe(audio, settings, vocabulary))
        } catch (e: ServiceException.BadAudio) {
            val original = call.originalPath?.let(::File)?.takeIf { it.exists() } ?: throw e
            Heard(service.transcribe(original, settings, vocabulary), fromOriginal = true)
        }
    }

    /** Každou stranu přímého záznamu přepíše zvlášť; null, když strany nejsou nebo je služba nepřečetla. */
    private suspend fun transcribeSides(
        call: CallEntity, audio: File, settings: AzureSettings, service: Transcriber, vocabulary: List<String>,
    ): Heard? {
        if (!settings.splitSides || call.micMode != MicMode.DIRECT) return null
        val sides = storage.sidesFor(audio)
        if (sides.any { it.length() == 0L }) return null
        val (mine, others) = try {
            coroutineScope { sides.map { async { service.transcribe(it, settings, vocabulary) } }.awaitAll() }
        } catch (e: ServiceException.BadAudio) {
            return null
        } catch (e: ServiceException.Rejected) {
            // Třeba strana, která celý hovor mlčela; společná nahrávka ukáže, jestli je chyba jinde.
            return null
        }
        return Heard(SideTranscripts.merge(mine, others, ChannelLevels.read(storage.levelsFor(audio))), bySides = true)
    }

    /**
     * Záloha původního zvuku po přepisu splnila účel. Maže se ale jen tehdy, když služba přečetla
     * upravenou nahrávku – jinak by mohla zůstat jediná, a přitom poškozená kopie.
     */
    private suspend fun save(call: CallEntity, audio: File, heard: Heard) {
        val phrases = heard.phrases
        val levels = ChannelLevels.read(storage.levelsFor(audio))
        val mine = SpeakerSides.mySpeakers(phrases, levels, call.direction, call.headsetWarning, call.onlyMyVoice)
        val isMine = when {
            heard.bySides -> phrases.map { it.speaker == SideTranscripts.ME }
            call.micMode == MicMode.DIRECT -> SpeakerSides.mineByChannel(phrases, levels)
            else -> null
        } ?: phrases.map { it.speaker in mine }
        val saved = transcripts.replace(
            call.id,
            phrases.mapIndexed { i, it ->
                PhraseEntity(
                    callId = call.id, speaker = it.speaker, isMe = isMine[i],
                    startMs = it.startMs, durationMs = it.durationMs, text = it.text,
                )
            },
        )
        // Ke shrnutí je hovor zařazený už v databázi; kdyby se úloha nenaplánovala, naváže na něj recover().
        if (saved && phrases.isNotEmpty()) runCatching { summaryScheduler.enqueue(call.id, restart = true) }
        val original = call.originalPath
        if (!saved || heard.fromOriginal || phrases.isEmpty() || original == null) return
        // Z přepisu po stranách se nepozná, jestli je v pořádku i nahrávka k přehrání.
        if (heard.bySides && !isPlayable(audio, call.durationSec)) return
        File(original).delete()
        transcripts.clearOriginal(call.id)
    }

    private suspend fun fail(callId: Long, message: String): Outcome {
        if (transcripts.setStatus(callId, StepStatus.FAILED, message) == 1) notifier.showTranscriptFailed(callId, message)
        return Outcome.FAILED
    }

    companion object {
        const val MAX_ACTIVE_CLOUD = 3
        const val MAX_ACTIVE_LOCAL = 1
    }
}
