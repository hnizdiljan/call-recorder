package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.local.Model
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
import cz.hnizdil.callrecorder.settings.StepMode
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
    private val local: Transcriber? = null,
    private val ready: (Model) -> Boolean = { true },
) : CallStep {
    /** Po dokončení nahrávky; tiché nahrávky se neposílají, jejich přepis by byl zbytečný. */
    suspend fun startAfterRecording(callId: Long) {
        val call = calls.getById(callId) ?: return
        if (call.status != CallStatus.RECORDED || call.silentWarning) return
        try {
            val settings = azure.current()
            if (settings.transcriptMode == StepMode.OFF) return dropOriginal(call)
            if (!settings.autoTranscribe || !settings.canTranscribe || (settings.localTranscript && !ready(settings.transcriptModel))) return
            if (transcripts.claimForAuto(callId, settings.localTranscript) == 1) scheduler.enqueue(callId, restart = false, settings.transcriptPlan())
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
    suspend fun request(callId: Long) = enqueue(callId, false)
    suspend fun requestLocal(callId: Long) = enqueue(callId, true)

    private suspend fun enqueue(callId: Long, once: Boolean) = withContext(NonCancellable) {
        val settings = azure.current()
        val route = settings.transcriptPlan(once)
        val effective = settings.forRoute(true, route.substringBefore('|')) ?: return@withContext
        if (effective.localTranscript && !ready(effective.transcriptModel)) return@withContext
        if (calls.getById(callId)?.mustNotLeave == true && !effective.localTranscript) return@withContext
        if (transcripts.setStatus(callId, StepStatus.QUEUED, null) == 1) scheduler.enqueue(callId, restart = true, route)
    }

    /** Doplní přepis všem hovorům, které ho nemají; tiché nahrávky vynechá. Vrací jejich počet. */
    suspend fun requestMissing(): Int {
        val settings = azure.current()
        if (!settings.canTranscribe || (settings.localTranscript && !ready(settings.transcriptModel))) return 0
        return transcripts.findMissing(settings.localTranscript).onEach { request(it) }.size
    }

    /** Po startu služby nebo aplikace naváže na přepisy, kterým se ztratila naplánovaná úloha. */
    suspend fun recover() =
        transcripts.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).forEach { scheduler.enqueue(it, restart = false, "unknown") }

    override suspend fun run(callId: Long, expected: String?): Outcome {
        val call = calls.getById(callId) ?: return Outcome.DONE
        return try {
            val settings = azure.current().forRoute(true, expected?.substringBefore('|'))
                ?: return fail(callId, "Nastavení se změnilo. Spusťte zpracování znovu.")
            if (settings.transcriptMode == StepMode.OFF || (call.mustNotLeave && !settings.localTranscript)) {
                transcripts.setStatus(callId, if (transcripts.countPhrases(callId) > 0) StepStatus.DONE else StepStatus.NONE, null)
                return Outcome.DONE
            }
            if (!settings.localTranscript && (!settings.canTranscribe || (!settings.isConfigured && !usesGemini(settings, call.durationSec)))) return fail(callId, "Chybí připojení k Azure")
            if (settings.localTranscript && !ready(settings.transcriptModel)) return fail(callId, "Model pro přepis v telefonu není stažený")
            // Řádné přerušení vrací stav do fronty. RUNNING zůstal po pádu procesu.
            if (settings.localTranscript && call.transcriptStatus == StepStatus.RUNNING) {
                return fail(callId, "Přepis v telefonu se nedokončil, aplikace během něj skončila. Zkuste to znovu nebo zvolte jiný model.")
            }
            val audio = call.audioPath?.let(::File)?.takeIf { it.exists() } ?: return fail(callId, "Nahrávka chybí")
            transcripts.setStatus(callId, StepStatus.RUNNING, null)
            val heard = transcribe(call, audio, settings)
            if (heard.phrases.isEmpty() && transcripts.countPhrases(callId) > 0) {
                return fail(callId, "V nahrávce nebyla rozpoznaná řeč, zůstal původní přepis")
            }
            // Přepis může běžet dlouho. Volbu shrnutí čteme až po jeho dokončení.
            val next = azure.current()
            val auto = next.shouldAutoSummarize(call.localOnly) && (!next.localSummary || ready(next.summaryModel)) &&
                next.route(false) == settings.route(false) &&
                (expected == null || expected.substringAfter('|', "off") == next.route(false))
            save(call, audio, heard, if (auto) next.route(false) else null)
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

    /** [fromOriginal]: služba přečetla až původní zvuk, ne upravenou nahrávku. [bySides]: mluvčí je strana hovoru. */
    private class Heard(val phrases: List<TranscribedPhrase>, val fromOriginal: Boolean = false, val bySides: Boolean = false)

    private suspend fun transcribe(call: CallEntity, audio: File, settings: AzureSettings): Heard {
        val vocabulary = (listOfNotNull(call.contactName) + settings.vocabulary).distinct()
        val selected = when {
            settings.localTranscript -> checkNotNull(local)
            usesGemini(settings, call.durationSec) -> gemini
            else -> transcriber
        }
        // Pravidlo se může změnit i během prvního pokusu, před opakováním s originálem.
        val service = if (settings.localTranscript) selected else Transcriber { file, config, words ->
            if (calls.getById(call.id)?.localOnly != false) throw ServiceException.Rejected("Soukromý hovor vyžaduje místní přepis")
            selected.transcribe(file, config, words)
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
            if (settings.localTranscript) sides.map { service.transcribe(it, settings, vocabulary) }
            else coroutineScope { sides.map { async { service.transcribe(it, settings, vocabulary) } }.awaitAll() }
        } catch (e: ServiceException.BadAudio) {
            if (settings.localTranscript) throw e
            return null
        } catch (e: ServiceException.Rejected) {
            if (settings.localTranscript) throw e
            // Třeba strana, která celý hovor mlčela; společná nahrávka ukáže, jestli je chyba jinde.
            return null
        }
        return Heard(SideTranscripts.merge(mine, others, ChannelLevels.read(storage.levelsFor(audio))), bySides = true)
    }

    /**
     * Záloha původního zvuku po přepisu splnila účel. Maže se ale jen tehdy, když služba přečetla
     * upravenou nahrávku – jinak by mohla zůstat jediná, a přitom poškozená kopie.
     */
    private suspend fun save(call: CallEntity, audio: File, heard: Heard, summaryRoute: String?) {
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
            summaryRoute != null,
        )
        // Ke shrnutí je hovor zařazený už v databázi; kdyby se úloha nenaplánovala, naváže na něj recover().
        if (saved && summaryRoute != null && phrases.isNotEmpty()) runCatching { summaryScheduler.enqueue(call.id, restart = true, summaryRoute) }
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
}
