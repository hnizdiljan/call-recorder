package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.PhraseCorrection
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mustNotLeave
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.ui.who
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

interface SummaryNotifier {
    fun showSummaryReady(callId: Long, who: String, title: String, myTasks: Int)
    fun showSummaryFailed(callId: Long, message: String)
    /** Zruší předchozí hlášení o zpracování hovoru, které už neplatí. */
    fun clear(callId: Long)
}

/** Shrnutí, úkoly a opravy přeslechů jednoho přepsaného hovoru. */
class SummaryProcessor(
    private val calls: CallDao,
    private val transcripts: TranscriptDao,
    private val summaries: SummaryDao,
    private val azure: AzureSettingsStore,
    private val summarizer: Summarizer,
    private val scheduler: StepScheduler,
    private val notifier: SummaryNotifier,
    private val backUp: suspend (Long) -> Unit = {},
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val local: Summarizer? = null,
) : CallStep {
    /** Ruční spuštění nebo opakování. Odchod z obrazovky ho nesmí přerušit v půlce. */
    suspend fun request(callId: Long) = withContext(NonCancellable) {
        if (calls.getById(callId)?.mustNotLeave == true && !azure.current().localSummary) return@withContext
        if (transcripts.countPhrases(callId) > 0 && summaries.setStatus(callId, StepStatus.QUEUED, null) == 1) {
            scheduler.enqueue(callId, restart = true)
        }
    }

    /** Doplní shrnutí všem přepsaným hovorům, které ho nemají. Vrací jejich počet. */
    suspend fun requestMissing(): Int = summaries.findMissing(azure.current().localSummary).onEach { request(it) }.size

    suspend fun recover() =
        summaries.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).forEach { scheduler.enqueue(it, restart = false) }

    override suspend fun run(callId: Long): Outcome {
        val call = calls.getById(callId) ?: return Outcome.DONE
        return try {
            val settings = azure.current()
            if (call.mustNotLeave && !settings.localSummary) {
                summaries.setStatus(callId, if (summaries.hasSummary(callId)) StepStatus.DONE else StepStatus.NONE, null)
                return Outcome.DONE
            }
            if (!settings.localSummary && !settings.isConfigured) return fail(callId, "Chybí připojení k Azure")
            // Stav se mění před načtením vět: pozdější nový přepis ho vrátí do fronty a naplánuje nový pokus.
            summaries.setStatus(callId, StepStatus.RUNNING, null)
            val phrases = transcripts.getPhrases(callId)
            if (phrases.isEmpty()) {
                summaries.setStatus(callId, StepStatus.NONE, null)
                return Outcome.DONE
            }
            val request = SummaryRequest(
                call.direction, call.contactName ?: call.phoneNumber, settings.userName,
                Instant.ofEpochMilli(call.startedAt).atZone(zone()), phrases.map { it.isMe to it.text },
                summaries.doneTasks(callId).map { SummaryTask(it.text, it.owner, it.due, it.time) }, call.onlyMyVoice,
            )
            if (!settings.localSummary && calls.getById(callId)?.localOnly != false) {
                summaries.setStatus(callId, StepStatus.NONE, null)
                return Outcome.DONE
            }
            val service = if (settings.localSummary) checkNotNull(local) else summarizer
            save(call, phrases, service.summarize(request, settings))
            Outcome.DONE
        } catch (e: CancellationException) {
            withContext(NonCancellable) { summaries.requeue(callId) }
            throw e
        } catch (e: ServiceException.Temporary) {
            summaries.setStatus(callId, StepStatus.QUEUED, e.message)
            Outcome.RETRY
        } catch (e: ServiceException) {
            fail(callId, e.message!!)
        } catch (e: Exception) {
            // Podrobnosti výjimky by mohly obsahovat části hovoru, stačí její druh.
            fail(callId, "Shrnutí selhalo (${e.javaClass.simpleName})")
        }
    }

    override suspend fun giveUp(callId: Long) {
        val call = calls.getById(callId) ?: return
        fail(callId, call.summaryError ?: "Azure neodpovídá")
    }

    private suspend fun save(call: CallEntity, phrases: List<PhraseEntity>, result: CallSummary) {
        val first = !summaries.hasSummary(call.id)
        val title = result.title.ifBlank { "Hovor" }
        val corrections = result.corrections.mapNotNull { c ->
            val phrase = phrases.getOrNull(c.index) ?: return@mapNotNull null
            when {
                c.uncertain -> PhraseCorrection(phrase.id, null, true)
                c.text.isBlank() || c.text == phrase.text -> null
                else -> PhraseCorrection(phrase.id, c.text, false)
            }
        }
        val saved = summaries.replace(
            call.id, phrases,
            SummaryEntity(call.id, title, result.summary, result.keyPoints),
            result.tasks.map { TaskEntity(callId = call.id, text = it.text, owner = it.owner, due = it.due, time = it.time) },
            corrections,
        )
        if (!saved) return
        if (!call.localOnly) backUp(call.id)
        if (!first) {
            notifier.clear(call.id)
        } else {
            notifier.showSummaryReady(
                call.id, call.who, title,
                result.tasks.count { it.owner == TaskOwner.ME },
            )
        }
    }

    private suspend fun fail(callId: Long, message: String): Outcome {
        if (summaries.setStatus(callId, StepStatus.FAILED, message) == 1) {
            notifier.showSummaryFailed(callId, message)
            backUp(callId)
        }
        return Outcome.FAILED
    }
}
