package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.AiService
import cz.hnizdil.callrecorder.local.timesWordsInPhone
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.recording.isPlayable
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.account
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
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
    private val local: Transcriber = Transcriber { _, _, _ -> throw ServiceException.Rejected(tr("Přepis v telefonu tu není")) },
    private val localReady: (String) -> Boolean = { false },
    private val localScheduler: StepScheduler = scheduler,
    /** Fronta v telefonu, která čeká na nabíječku (volba „jen při nabíjení“). */
    private val chargingScheduler: StepScheduler = localScheduler,
    /** Ruční pokus o přepis v telefonu; běží hned a přepíše v telefonu, i když je zvolená jiná služba. */
    private val trialScheduler: StepScheduler = localScheduler,
    /** Hovor už má naplánovaný nebo běžící přepis (v jakékoli frontě). */
    private val hasWork: suspend (Long) -> Boolean = { false },
    /** Čekající úloha hovoru je ruční pokus v telefonu. */
    private val isTrial: suspend (Long) -> Boolean = { false },
    /** Hovor, který se shrnovat nebude, je po přepisu připravený k záloze. */
    private val backUp: suspend (Long) -> Unit = {},
) : CallStep {
    private val inPhoneOne = Mutex()
    /** Který hovor se v telefonu právě přepisuje. */
    @Volatile private var inPhoneCall: Long? = null
    /** Hotové strany hovorů, u kterých ta druhá selhala; další pokus za ně znovu neplatí. */
    private val finishedSides = ConcurrentHashMap<Long, Map<SideKey, List<TranscribedPhrase>>>()
    /** Má přepis z čeho vzniknout: stažený model, nebo připojení k Azure. */
    private fun canRun(settings: AzureSettings) =
        if (settings.transcribesLocally) localReady(settings.localModel) else settings.isConfigured

    private fun queueFor(settings: AzureSettings) = when {
        !settings.transcribesLocally -> scheduler
        settings.inPhoneWhenCharging -> chargingScheduler
        else -> localScheduler
    }

    /** Hovor, který nesmí z telefonu, jde přepsat jen v telefonu. */
    private fun forbidden(call: CallEntity, settings: AzureSettings) = !settings.mayHear(call)

    /** Po dokončení nahrávky; tiché nahrávky se neposílají, jejich přepis by byl zbytečný. */
    suspend fun startAfterRecording(callId: Long) {
        val call = calls.getById(callId) ?: return
        if (call.status != CallStatus.RECORDED || call.silentWarning) return
        try {
            val settings = azure.current()
            if (!settings.transcribes) return dropOriginal(call)
            val ready = canRun(settings)
            // Na model hovor počká ve frontě, pustí ho přeřazení po stažení. Bez připojené služby by nebylo na co čekat.
            if (!settings.autoTranscribe || !ready && !settings.transcribesLocally) return
            if (transcripts.claimForAuto(callId, inPhone = settings.transcribesLocally) == 1 && ready) queueFor(settings).enqueue(callId, restart = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(callId, tr("Přepis se nepodařilo spustit ({0})", e.javaClass.simpleName))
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

    /**
     * Ruční spuštění nebo opakování. Odchod z obrazovky ho nesmí přerušit v půlce. Soukromý hovor schválí k odeslání,
     * jen když [approve] a přepis opravdu odchází do služby; v telefonu nahrávka zůstává a souhlas by platil i pro
     * pozdější přepnutí na službu.
     */
    suspend fun request(callId: Long, approve: Boolean = false) = withContext(NonCancellable) {
        val settings = azure.current()
        val call = calls.getById(callId) ?: return@withContext
        if (settings.transcribes && forbidden(call, settings)) {
            if (!approve) return@withContext
            transcripts.approveAudio(callId, settings.recipient(call))
            // Dotaz zmiňoval i shrnutí, jen když ho dělá služba; jinak se na odeslání textu aplikace zeptá znovu.
            if (settings.summaryService.account != null) transcripts.approveText(callId, settings.summaryService)
        }
        if (transcripts.setStatus(callId, StepStatus.QUEUED, null) == 1) queueFor(settings).enqueue(callId, restart = true)
    }

    /**
     * Pokus: přepíše jeden hovor v telefonu, i když se jinak přepisuje jinde. Na rozdíl od [request] nedává souhlas
     * s odesláním soukromého hovoru, protože nic odesílat nepotřebuje.
     */
    suspend fun requestInPhone(callId: Long) = withContext(NonCancellable) {
        if (transcripts.setStatus(callId, StepStatus.QUEUED, null) == 1) trialScheduler.enqueue(callId, restart = true)
    }

    /**
     * Po změně služby, volby „jen při nabíjení“ nebo paměti přeřadí čekající přepisy do fronty, která teď platí. Všechny
     * fronty mají pro hovor tutéž úlohu, nová tak tu starou nahradí; jinak by třeba hovory dál čekaly na nabíječku.
     */
    suspend fun reroute() {
        val settings = azure.current()
        // Do služby, která ještě nejde (model se stahuje, chybí klíč), se nepřeřazuje; hovory čekající na model
        // pustí přeřazení po jeho stažení.
        if (settings.transcribes && !canRun(settings)) return
        val queue = queueFor(settings)
        transcripts.findCallIds(StepStatus.QUEUED).filterNot { isTrial(it) }.forEachIndexed { i, id ->
            // Chyba staré fronty („málo paměti, zkusím to znovu“) už neplatí; rozběhnutý hovor zůstane, jak je.
            // Úlohu ve staré frontě je třeba nahradit vždy, hovory bez úlohy pouští postupně ty dokončené.
            if (transcripts.clearQueuedError(id) == 1 && (i < maxActive(settings) || hasWork(id))) queue.enqueue(id, restart = true)
        }
    }

    /** Kam a jestli vůbec teď přepisy jdou; přeřazovat má smysl, jen když se to změní. */
    fun route(settings: AzureSettings): Any = Triple(queueFor(settings), canRun(settings), settings.keepFreeMb)

    /** Doplní přepis všem hovorům, které ho nemají; tiché nahrávky vynechá. Vrací jejich počet. */
    suspend fun requestMissing(): Int = withContext(NonCancellable) {
        val settings = azure.current()
        val queue = queueFor(settings)
        var left = maxActive(settings)
        transcripts.findMissing(inPhone = settings.transcribesLocally).onEach { id ->
            // Naplánuje se jen pár hovorů, další pouští ty dokončené; stovky úloh najednou by zahltily síť i paměť.
            if (transcripts.setStatus(id, StepStatus.QUEUED, null) == 1 && left > 0) {
                queue.enqueue(id, restart = true)
                left--
            }
        }.size
    }

    private fun maxActive(settings: AzureSettings) = if (settings.transcribesLocally) MAX_ACTIVE_LOCAL else MAX_ACTIVE_CLOUD

    /** Po startu služby nebo aplikace naváže na přepisy, kterým se ztratila naplánovaná úloha. */
    suspend fun recover() {
        val settings = azure.current()
        // Hovory čekající na model by se jen probudily a čekaly dál; pustí je přeřazení po stažení modelu.
        if (settings.transcribesLocally && !canRun(settings)) return
        val queue = queueFor(settings)
        // Co svou úlohu má, se neztratilo; pokusný přepis by odtud odešel i do zvolené služby.
        val lost = transcripts.findCallIds(StepStatus.RUNNING) + transcripts.findCallIds(StepStatus.QUEUED).take(maxActive(settings))
        lost.filterNot { hasWork(it) }.forEach { queue.enqueue(it, restart = false) }
    }

    override suspend fun run(callId: Long): Outcome = run(callId, inPhone = false)

    /** Krok ručního pokusu: přepíše se v telefonu, i když je zvolená jiná služba. Vypnutý přepis platí i tady. */
    val inPhone = object : CallStep {
        override suspend fun run(callId: Long) = run(callId, inPhone = true)
        override suspend fun giveUp(callId: Long) = this@TranscriptionProcessor.giveUp(callId)
    }

    private suspend fun run(callId: Long, inPhone: Boolean): Outcome {
        val chosen = try {
            azure.current()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nastavení nejde přečíst (třeba klíč v úložišti klíčů); hovor to ukáže, jinak by čekal donekonečna.
            return if (calls.getById(callId) == null) Outcome.DONE else fail(callId, tr("Přepis selhal ({0})", e.javaClass.simpleName))
        }
        val settings = effective(chosen, inPhone)
        if (!settings.transcribesLocally) return attempt(callId, settings, chosen).also { if (it != Outcome.RETRY) startNext() }
        // V telefonu se přepisuje jeden hovor po druhém. Úloha dalšího hovoru nečeká (držela by telefon vzhůru a každé
        // odpojení nabíječky by jí ubralo pokus): skončí, hovor zůstane ve frontě a pustí ho ten dokončený. Počká jen
        // ruční pokus a nový běh téhož hovoru, dokud zrušený běh nedopočítá rozpracovaný úsek a nevrátí stav.
        if (!inPhoneOne.tryLock()) {
            if (!inPhone && inPhoneCall != callId) return Outcome.DONE
            inPhoneOne.lock()
        }
        var cancelled = false
        val outcome = try {
            inPhoneCall = callId
            // Po čekání na zámek platí nastavení, jaké je teď (jiný model, vypnutý přepis).
            attempt(callId, inPhone)
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            inPhoneCall = null
            inPhoneOne.unlock()
            // Zrušený přepis zůstává ve frontě a naváže; po smazaném hovoru by další nikdo nepustil.
            if (cancelled) withContext(NonCancellable) { if (calls.getById(callId) == null) startNext() }
        }
        // Po dočasné chybě (málo paměti) by další hovor dopadl stejně; pustí ho až opakovaný pokus.
        if (outcome != Outcome.RETRY) startNext()
        return outcome
    }

    /** Pustí další čekající hovory: v telefonu jeden, do služby tolik, aby jich běželo nejvýš [MAX_ACTIVE_CLOUD]. */
    private suspend fun startNext() = withContext(NonCancellable) {
        runCatching {
            val settings = azure.current()
            if (!settings.transcribesLocally) {
                // Kdo už úlohu má (třeba čeká na další pokus), tomu zůstane a své místo zabírá dál.
                waiting(MAX_ACTIVE_CLOUD).forEach { queueFor(settings).enqueue(it, restart = false) }
            } else if (canRun(settings)) {
                waiting(MAX_ACTIVE_LOCAL).firstOrNull()?.let { queueFor(settings).enqueue(it, restart = true) }
            }
        }
    }

    /** Prvních [limit] čekajících hovorů bez ručních pokusů; kvůli celé frontě by se úlohy zbytečně dohledávaly stokrát. */
    private suspend fun waiting(limit: Int): List<Long> {
        val found = mutableListOf<Long>()
        for (id in transcripts.findCallIds(StepStatus.QUEUED)) {
            if (found.size == limit) break
            if (!isTrial(id)) found += id
        }
        return found
    }

    private suspend fun attempt(callId: Long, inPhone: Boolean): Outcome {
        val chosen = try {
            azure.current()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(callId, tr("Přepis selhal ({0})", e.javaClass.simpleName))
        }
        return attempt(callId, effective(chosen, inPhone), chosen)
    }

    /** Ruční pokus přepisuje v telefonu, i když je zvolená jiná služba; vypnutý přepis platí i pro něj. */
    private fun effective(chosen: AzureSettings, inPhone: Boolean) =
        if (inPhone && chosen.transcribes) chosen.copy(transcriptService = TranscriptService.LOCAL) else chosen

    private suspend fun attempt(callId: Long, settings: AzureSettings, chosen: AzureSettings): Outcome {
        val call = calls.getById(callId) ?: return Outcome.DONE
        // Ruční pokus v telefonu nic nestojí a hotový přepis má nahradit.
        val trial = settings.transcribesLocally && !chosen.transcribesLocally
        // Systém může zopakovat úlohu, které nestihl zapsat výsledek; hotový přepis se nesmí platit podruhé.
        if (call.transcriptStatus == StepStatus.DONE && !trial) return Outcome.DONE.also { finishAfter(call) }
        // Klíč mezitím odmítla služba u jiného hovoru; nový pokus by dopadl stejně.
        if (call.transcriptStatus == StepStatus.FAILED && !trial) return Outcome.FAILED
        return try {
            if (forbidden(call, settings) || !settings.transcribes) return leaveAsIs(callId)
            if (!canRun(settings)) {
                // Model se třeba ještě stahuje; hovor počká ve frontě a po stažení ho přeřazení pustí dál.
                if (settings.transcribesLocally) return Outcome.DONE.also { transcripts.setStatus(callId, StepStatus.QUEUED, null) }
                return fail(callId, tr("Chybí připojení k Azure"))
            }
            val audio = call.audioPath?.let(::File)?.takeIf { it.exists() } ?: return fail(callId, tr("Nahrávka chybí"))
            transcribeNow(call, audio, settings, chosen)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { transcripts.requeue(callId) }
            throw e
        } catch (e: ServiceException.Temporary) {
            transcripts.setStatus(callId, StepStatus.QUEUED, e.message)
            Outcome.RETRY
        } catch (e: BecamePrivate) {
            leaveAsIs(callId)
        } catch (e: ServiceException.BadKey) {
            val service = settings.recipient(call)
            // Odmítnutý byl ještě starý klíč, uživatel ho mezitím vyměnil.
            if (!azure.current().hasSameKey(settings, service.account)) {
                transcripts.setStatus(callId, StepStatus.QUEUED, null)
                return Outcome.RETRY
            }
            // Souběžný hovor už stejnou chybu ohlásil.
            if (calls.getById(callId)?.transcriptStatus != StepStatus.FAILED) fail(callId, e.message!!)
            failSameService(settings, service, e.message!!)
            azure.update { it.copy(rejectedKey = service.account) }
            Outcome.FAILED
        } catch (e: ServiceException) {
            fail(callId, e.message!!)
        } catch (e: Exception) {
            // Podrobnosti výjimky by mohly obsahovat části přepisu, stačí její druh.
            fail(callId, tr("Přepis selhal ({0})", e.javaClass.simpleName))
        }
    }

    /** Systém úlohu zastavil po uložení přepisu, ale před tím, co na něj navazuje. */
    private suspend fun finishAfter(call: CallEntity) {
        storage.forgetProgress(call.id, AiService.TRANSCRIPT)
        if (call.summaryStatus == StepStatus.QUEUED) summaryScheduler.enqueue(call.id, restart = false) else backUp(call.id)
    }

    /** Ostatní hovory čekající na tutéž službu by dopadly stejně. Dlouhé hovory jdou i s Gemini do Azure. */
    private suspend fun failSameService(settings: AzureSettings, service: TranscriptService, message: String) {
        transcripts.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).forEach { id ->
            val call = calls.getById(id) ?: return@forEach
            if (settings.recipient(call) == service && !isTrial(id)) transcripts.failWaiting(id, message)
        }
    }

    /** Hovor se přepisovat nemá; dřívější přepis platí dál. */
    private suspend fun leaveAsIs(callId: Long): Outcome {
        transcripts.setStatus(callId, if (transcripts.countPhrases(callId) > 0) StepStatus.DONE else StepStatus.NONE, null)
        return Outcome.DONE
    }

    /** Uživatel hovor během přepisu označil za soukromý nebo smazal. */
    private class BecamePrivate : Exception()

    private suspend fun transcribeNow(call: CallEntity, audio: File, settings: AzureSettings, chosen: AzureSettings): Outcome {
        transcripts.setStatus(call.id, StepStatus.RUNNING, null)
        val heard = transcribe(call, audio, settings)
        if (heard.phrases.isEmpty() && transcripts.countPhrases(call.id) > 0) {
            return fail(call.id, tr("V nahrávce nebyla rozpoznaná řeč, zůstal původní přepis"))
        }
        finishedSides.remove(call.id)
        // Klíč, který služba dřív odmítla, zase platí.
        if (settings.isRejected(settings.recipient(call).account)) azure.update { it.copy(rejectedKey = null) }
        val trial = settings.transcribesLocally && !chosen.transcribesLocally
        save(call, audio, heard, keepOriginal = trial, summarize = chosen.canSummarize(localReady) || chosen.summarizesInPhone && !trial, summaryService = chosen.summaryService)
        return Outcome.DONE
    }

    override suspend fun giveUp(callId: Long) {
        val call = calls.getById(callId) ?: return
        // Systém mohl poslední pokus zastavit až po uložení výsledku.
        if (call.transcriptStatus != StepStatus.DONE) fail(callId, call.transcriptError ?: tr("Přepis se nepodařilo dokončit"))
        startNext()
    }

    /** [fromOriginal]: služba přečetla až původní zvuk, ne upravenou nahrávku. [bySides]: mluvčí je strana hovoru. */
    private class Heard(
        val phrases: List<TranscribedPhrase>,
        val fromOriginal: Boolean = false,
        val bySides: Boolean = false,
        val levels: ChannelLevels? = null,
    )

    private suspend fun transcribe(call: CallEntity, audio: File, settings: AzureSettings): Heard {
        val vocabulary = (listOfNotNull(call.contactName, settings.userName.ifBlank { null }) + settings.vocabulary).distinct()
        val chosen = when {
            settings.transcribesLocally -> local
            usesGemini(settings, call.durationSec) -> gemini
            else -> transcriber
        }
        // Jeden přepis posílá i několik souborů; před každým se ověří, že hovor mezitím nemá zůstat v telefonu.
        val service = Transcriber { file, azure, words ->
            if (calls.getById(call.id)?.let { forbidden(it, azure) } != false) throw BecamePrivate()
            chosen.transcribe(file, azure, words)
        }
        transcribeTogether(call, audio, settings, vocabulary)?.let { return it }
        transcribeSides(call, audio, settings, service, vocabulary)?.let { return it }
        return orOriginal(call, audio) { file, fromOriginal -> Heard(service.transcribe(file, settings, vocabulary), fromOriginal) }
    }

    /** Nečitelnou nahrávku zastoupí původní zvuk, pokud ještě je. */
    private suspend fun orOriginal(call: CallEntity, audio: File, read: suspend (File, fromOriginal: Boolean) -> Heard): Heard = try {
        read(audio, false)
    } catch (e: ServiceException.BadAudio) {
        read(call.originalPath?.let(::File)?.takeIf { it.exists() } ?: throw e, true)
    }

    /**
     * Model v telefonu, který zná časy slov: přepíše společnou nahrávku a slova rozdělí mezi mluvčí podle hlasitosti
     * stran nebo mikrofonů. Null, když to nejde (jiný model, chybí hlasitost, mluvčí se podle ní nepoznají).
     */
    private suspend fun transcribeTogether(call: CallEntity, audio: File, settings: AzureSettings, vocabulary: List<String>): Heard? {
        if (!settings.timesWordsInPhone || call.onlyMyVoice) return null
        val levels = ChannelLevels.read(storage.levelsFor(audio))?.takeIf { it.channels == 2 } ?: return null
        val voices = (if (call.micMode == MicMode.DIRECT) Voices.byTracks(levels) else Voices.byMicrophones(levels)) ?: return null
        return orOriginal(call, audio) { file, fromOriginal ->
            Heard(WordSpeakers.split(local.transcribe(file, settings, vocabulary).flatMap { it.words }, voices), fromOriginal, bySides = true)
        }
    }

    /** Každou stranu přímého záznamu přepíše zvlášť; null, když strany nejsou nebo je služba nepřečetla. */
    private suspend fun transcribeSides(
        call: CallEntity, audio: File, settings: AzureSettings, service: Transcriber, vocabulary: List<String>,
    ): Heard? {
        if (!settings.splitSides || call.micMode != MicMode.DIRECT) return null
        val sides = storage.sidesFor(audio)
        if (sides.any { it.length() == 0L }) return null
        val known = finishedSides[call.id].orEmpty()
        val keys = sides.map { SideKey(it.name, settings.transcriptService, settings.localModel, vocabulary) }
        // Chyba jedné strany nezruší tu druhou: co se už přepsalo (a zaplatilo), se při dalším pokusu použije.
        val results = coroutineScope {
            sides.mapIndexed { i, file ->
                async {
                    known[keys[i]]?.let { return@async Result.success(it) }
                    try {
                        Result.success(service.transcribe(file, settings, vocabulary).also { heard -> finishedSides.merge(call.id, mapOf(keys[i] to heard)) { a, b -> a + b } })
                    } catch (e: ServiceException) {
                        Result.failure(e)
                    }
                }
            }.awaitAll()
        }
        val errors = results.mapNotNull { it.exceptionOrNull() }
        // Odmítnutá může být třeba strana, která celý hovor mlčela; společná nahrávka ukáže, jestli je chyba jinde.
        if (errors.any { it is ServiceException.BadAudio || it is ServiceException.Rejected }) return null
        errors.firstOrNull()?.let { throw it }
        val (mine, others) = results.map { it.getOrThrow() }
        val levels = ChannelLevels.read(storage.levelsFor(audio))
        return Heard(SideTranscripts.merge(mine, others, levels), bySides = true, levels = levels)
    }

    /**
     * Záloha původního zvuku po přepisu splnila účel. Maže se ale jen tehdy, když služba přečetla
     * upravenou nahrávku – jinak by mohla zůstat jediná, a přitom poškozená kopie. Pokusný přepis v telefonu ji nechá
     * ([keepOriginal]) pro službu, kterou se přepisuje jinak.
     */
    private suspend fun save(call: CallEntity, audio: File, heard: Heard, keepOriginal: Boolean, summarize: Boolean, summaryService: SummaryService) {
        val phrases = heard.phrases
        val isMine = if (heard.bySides) {
            phrases.map { it.speaker == SideTranscripts.ME }
        } else {
            val levels = heard.levels ?: ChannelLevels.read(storage.levelsFor(audio))
            val byChannel = if (call.micMode == MicMode.DIRECT) SpeakerSides.mineByChannel(phrases, levels) else null
            byChannel ?: SpeakerSides.mySpeakers(phrases, levels, call.direction, call.headsetWarning, call.onlyMyVoice).let { mine ->
                phrases.map { it.speaker in mine }
            }
        }
        val saved = transcripts.replace(
            call.id,
            phrases.mapIndexed { i, it ->
                PhraseEntity(
                    callId = call.id, speaker = it.speaker, isMe = isMine[i],
                    startMs = it.startMs, durationMs = it.durationMs, text = it.text,
                )
            },
        )
        storage.forgetProgress(call.id, AiService.TRANSCRIPT.takeIf { saved })
        // Ke shrnutí je hovor zařazený už v databázi; kdyby se úloha nenaplánovala, naváže na něj recover().
        if (saved && phrases.isNotEmpty()) {
            // Soukromý hovor bez souhlasu shrne jen telefon, jinam by shrnutí poslalo jeho text; nabídne se „Přesto shrnout“.
            val mayLeave = calls.getById(call.id)?.mayRead(summaryService) == true
            if (summarize && mayLeave) {
                runCatching { summaryScheduler.enqueue(call.id, restart = true) }
            } else {
                transcripts.setSummaryStatus(call.id, StepStatus.NONE)
                backUp(call.id)
            }
        }
        val original = call.originalPath
        if (!saved || keepOriginal || heard.fromOriginal || phrases.isEmpty() || original == null) return
        // Z přepisu po stranách se nepozná, jestli je v pořádku i nahrávka k přehrání.
        if (heard.bySides && !isPlayable(audio, call.durationSec)) return
        File(original).delete()
        transcripts.clearOriginal(call.id)
    }

    private data class SideKey(val file: String, val service: TranscriptService, val model: String, val vocabulary: List<String>)

    private suspend fun fail(callId: Long, message: String): Outcome {
        finishedSides.remove(callId)
        if (transcripts.setStatus(callId, StepStatus.FAILED, message) == 1) notifier.showTranscriptFailed(callId, message)
        return Outcome.FAILED
    }

    companion object {
        /** Kolik hovorů se přepisuje najednou; další pouští ty dokončené. */
        const val MAX_ACTIVE_CLOUD = 3
        const val MAX_ACTIVE_LOCAL = 1
    }
}
