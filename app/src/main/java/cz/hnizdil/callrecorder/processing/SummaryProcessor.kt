package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.data.PhraseCorrection
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.data.speakersKnown
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.account
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Kdo z ostatních mluví v které větě, když je jich v hovoru víc; prázdné = druhá strana je jeden člověk. Komu patří jen
 * pár vět nebo malý díl hovoru, je spíš chyba rozpoznání hlasu.
 */
private fun participants(phrases: List<PhraseEntity>): List<Int?> {
    val counts = phrases.filter { !it.isMe && it.speaker != null }.groupingBy { it.speaker!! }.eachCount()
    val others = counts.filterValues { it >= (counts.values.sum() * MIN_PERCENT / 100).coerceIn(MIN_SENTENCES, ENOUGH_SENTENCES) }.keys
    if (others.size < 2) return emptyList()
    val numbers = others.withIndex().associate { (i, speaker) -> speaker to i + 1 }
    return phrases.map { if (it.isMe) null else numbers[it.speaker] }
}

private const val MIN_SENTENCES = 3
private const val MIN_PERCENT = 12
/** Tolik vět už na schůzce řekne i ten, kdo mluví málo. */
private const val ENOUGH_SENTENCES = 8

interface SummaryNotifier {
    /** [contact] = kdo nejspíš je na neznámém čísle; upozornění pak navrhne kontakt uložit. */
    fun showSummaryReady(call: CallEntity, title: String, myTasks: Int, contact: ContactDetails? = null)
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
    /** Před odesláním upozornění načte stav zámku aplikace z DataStore (důležité při studeném startu workeru). */
    private val beforeNotify: suspend () -> Unit = {},
    /** Shrnutí staženým modelem v telefonu a jeho fronta (bez sítě, na popředí). */
    private val local: Summarizer = Summarizer { _, _ -> throw ServiceException.Rejected(tr("Shrnutí v telefonu tu není")) },
    private val localReady: (String) -> Boolean = { false },
    private val localScheduler: StepScheduler = scheduler,
    /** Fronta v telefonu, která čeká na nabíječku (volba „jen při nabíjení“). */
    private val chargingScheduler: StepScheduler = localScheduler,
    /** Ruční shrnutí v telefonu; běží hned, i když je zvolená jiná služba. */
    private val trialScheduler: StepScheduler = localScheduler,
    /** Čekající úloha hovoru je ruční shrnutí v telefonu. */
    private val isTrial: suspend (Long) -> Boolean = { false },
    /** Hovor už má naplánované nebo běžící shrnutí (v jakékoli frontě). */
    private val hasWork: suspend (Long) -> Boolean = { false },
    /** Výsledek je uložený, rozpracovaný text z telefonu už není potřeba. */
    private val forgetProgress: (Long) -> Unit = {},
    private val openAi: Summarizer = Summarizer { _, _ -> throw ServiceException.Rejected(tr("Shrnutí přes OpenAI tu není")) },
    private val contacts: ContactSuggestions? = null,
) : CallStep {
    private fun queueFor(settings: AzureSettings) = when {
        !settings.summarizesInPhone -> scheduler
        settings.inPhoneWhenCharging -> chargingScheduler
        else -> localScheduler
    }

    /** Text soukromého hovoru smí bez souhlasu shrnout jen telefon. */
    private fun forbidden(call: CallEntity, settings: AzureSettings) = !call.mayRead(settings.summaryService)

    private fun summarizer(settings: AzureSettings) = when (settings.summaryService) {
        SummaryService.LOCAL -> local
        SummaryService.OPENAI -> openAi
        else -> summarizer
    }

    private fun maxActive(settings: AzureSettings) = if (settings.summarizesInPhone) 1 else MAX_ACTIVE

    /** Model ještě není stažený; hovory počkají ve frontě, pustí je [reroute] po stažení. */
    private fun waitsForModel(settings: AzureSettings) = settings.summarizesInPhone && !localReady(settings.summaryModel)

    /** Ruční spuštění nebo opakování. Odchod z obrazovky ho nesmí přerušit v půlce. */
    suspend fun request(callId: Long, approve: Boolean = false) = withContext(NonCancellable) {
        val settings = azure.current()
        val call = calls.getById(callId) ?: return@withContext
        // Do služby jde soukromý hovor, jen když to uživatel výslovně potvrdil.
        if (forbidden(call, settings)) {
            if (!approve) return@withContext
            transcripts.approveText(callId, settings.summaryService)
        }
        if (transcripts.countPhrases(callId) > 0 && summaries.setStatus(callId, StepStatus.QUEUED, null) == 1) {
            queueFor(settings).enqueue(callId, restart = true)
        }
    }

    /** Naplánuje hovor zařazený ke shrnutí; co čeká na model, pustí [reroute] po jeho stažení. */
    suspend fun enqueue(callId: Long, restart: Boolean) {
        val settings = azure.current()
        // Přepis se mezitím zálohuje sám, shrnutí se doplní.
        if (waitsForModel(settings)) backUp(callId) else queueFor(settings).enqueue(callId, restart)
    }

    /** Shrne jeden hovor v telefonu, i když se jinak shrnuje jinde. Souhlas s odesláním nepotřebuje ani nedává. */
    suspend fun requestInPhone(callId: Long) = withContext(NonCancellable) {
        if (transcripts.countPhrases(callId) > 0 && summaries.setStatus(callId, StepStatus.QUEUED, null) == 1) {
            trialScheduler.enqueue(callId, restart = true)
        }
    }

    /** Kam a jestli vůbec teď shrnutí jdou; viz [TranscriptionProcessor.route]. */
    fun route(settings: AzureSettings): Any =
        listOf(queueFor(settings), settings.summaryService, settings.canSummarize(localReady), settings.keepFreeMb)

    /** Po změně služby, volby „jen při nabíjení“ nebo paměti přeřadí čekající hovory do fronty, která teď platí. */
    suspend fun reroute() {
        val settings = azure.current()
        if (waitsForModel(settings)) return
        summaries.findCallIds(StepStatus.QUEUED).filterNot { isTrial(it) }.forEachIndexed { i, id ->
            // Hovory bez úlohy pouští postupně ty dokončené.
            if (i < maxActive(settings) || hasWork(id)) queueFor(settings).enqueue(id, restart = true)
        }
    }

    /** Doplní shrnutí všem přepsaným hovorům, které ho nemají. Vrací jejich počet. Soukromé hovory tím neschválí. */
    suspend fun requestMissing(): Int = withContext(NonCancellable) {
        val settings = azure.current()
        var left = maxActive(settings)
        summaries.findMissing(settings.summarizesInPhone).onEach { id ->
            // Naplánuje se jen pár hovorů, další pouští ty dokončené.
            if (summaries.setStatus(id, StepStatus.QUEUED, null) == 1 && left > 0) {
                queueFor(settings).enqueue(id, restart = true)
                left--
            }
        }.size
    }

    suspend fun recover() {
        val settings = azure.current()
        if (waitsForModel(settings)) return
        (summaries.findCallIds(StepStatus.RUNNING) + summaries.findCallIds(StepStatus.QUEUED).take(maxActive(settings)))
            .forEach { queueFor(settings).enqueue(it, restart = false) }
    }

    /** Pustí další čekající hovory, aby jich v telefonu běžel jeden a do služby nejvýš [MAX_ACTIVE]. */
    private suspend fun startNext() = withContext(NonCancellable) {
        runCatching {
            val settings = azure.current()
            if (waitsForModel(settings)) return@runCatching
            val queue = queueFor(settings)
            var left = maxActive(settings)
            for (id in summaries.findCallIds(StepStatus.QUEUED)) {
                if (left == 0) break
                if (isTrial(id)) continue
                queue.enqueue(id, restart = false)
                left--
            }
        }
    }

    override suspend fun run(callId: Long): Outcome = run(callId, inPhone = false)

    /** Krok ručního shrnutí v telefonu, i když je zvolená jiná služba. */
    val inPhone = object : CallStep {
        override suspend fun run(callId: Long) = run(callId, inPhone = true)
        override suspend fun giveUp(callId: Long) = this@SummaryProcessor.giveUp(callId)
    }

    private suspend fun run(callId: Long, inPhone: Boolean): Outcome = try {
        attempt(callId, inPhone).also { if (it != Outcome.RETRY) startNext() }
    } catch (e: CancellationException) {
        // Zrušené shrnutí zůstává ve frontě a naváže; po smazaném hovoru by další nikdo nepustil.
        withContext(NonCancellable) { if (calls.getById(callId) == null) startNext() }
        throw e
    }

    private suspend fun attempt(callId: Long, inPhone: Boolean): Outcome {
        val call = calls.getById(callId) ?: return Outcome.DONE
        // Zopakovaná úloha, které systém nestihl zapsat výsledek; hotové shrnutí se nesmí platit podruhé.
        if (call.summaryStatus == StepStatus.DONE && !inPhone) return Outcome.DONE.also { forgetProgress(callId); backUp(callId) }
        // Klíč mezitím odmítla služba u jiného hovoru; nový pokus by dopadl stejně.
        if (call.summaryStatus == StepStatus.FAILED && !inPhone) return Outcome.FAILED
        var used: AzureSettings? = null
        return try {
            val settings = azure.current().let { if (inPhone) it.copy(summaryService = SummaryService.LOCAL) else it }
            used = settings
            if (forbidden(call, settings) || !inPhone && !settings.transcribes || settings.summaryService == SummaryService.NONE) {
                summaries.setStatus(callId, if (summaries.hasSummary(callId)) StepStatus.DONE else StepStatus.NONE, null)
                backUp(callId)
                return Outcome.DONE
            }
            if (waitsForModel(settings)) return Outcome.DONE.also { summaries.setStatus(callId, StepStatus.QUEUED, null); backUp(callId) }
            if (!settings.summarizesInPhone && !settings.summarizesInCloud) {
                // Přepis v telefonu jde i bez připojené služby, jen shrnutí pak není.
                if (!settings.transcribesLocally) return fail(callId, if (settings.summaryService == SummaryService.OPENAI) tr("Chybí připojení k OpenAI") else tr("Chybí připojení k Azure"))
                summaries.setStatus(callId, StepStatus.NONE, null)
                backUp(callId)
                return Outcome.DONE
            }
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
                speakersKnown = speakersKnown(phrases, call.micMode),
                inApp = call.app != null,
                voices = if (call.app == null) emptyList() else participants(phrases),
                vocabulary = settings.vocabulary,
                language = Texts.output.toLanguageTag(),
            )
            val first = !summaries.hasSummary(callId)
            val result = summarizer(settings).summarize(request, settings)
            val saved = save(call, phrases, result, first)
            if (settings.isRejected(settings.summaryService.account)) azure.update { it.copy(rejectedKey = null) }
            if (saved) suggestContact(callId, request, settings, result, first)
            Outcome.DONE
        } catch (e: CancellationException) {
            withContext(NonCancellable) { summaries.requeue(callId) }
            throw e
        } catch (e: ServiceException.Temporary) {
            summaries.setStatus(callId, StepStatus.QUEUED, e.message)
            Outcome.RETRY
        } catch (e: ServiceException) {
            if (e !is ServiceException.BadKey && e !is ServiceException.NoAccess) return fail(callId, e.message!!)
            // Odmítnutý byl ještě starý klíč nebo služba, uživatel je mezitím vyměnil; čekající hovory za to nemohou.
            val now = azure.current()
            val service = used?.summaryService ?: now.summaryService
            if (service != now.summaryService || used?.hasSameKey(now, service.account) == false) {
                summaries.setStatus(callId, StepStatus.QUEUED, null)
                return Outcome.RETRY
            }
            // Souběžný hovor už stejnou chybu ohlásil. Nejdřív všechny, ať je záloha spuštěná za tímto hovorem vezme taky.
            val first = calls.getById(callId)?.summaryStatus != StepStatus.FAILED
            summaries.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).forEach { if (!isTrial(it)) summaries.failWaiting(it, e.message!!) }
            if (e is ServiceException.BadKey) azure.update { it.copy(rejectedKey = service.account) }
            if (first) fail(callId, e.message!!)
            Outcome.FAILED
        } catch (e: Exception) {
            // Podrobnosti výjimky by mohly obsahovat části hovoru, stačí její druh.
            fail(callId, tr("Shrnutí selhalo ({0})", e.javaClass.simpleName))
        }
    }

    override suspend fun giveUp(callId: Long) {
        val call = calls.getById(callId)
        // Systém mohl poslední pokus zastavit až po uložení výsledku.
        if (call != null && call.summaryStatus != StepStatus.DONE) fail(callId, call.summaryError ?: tr("Shrnutí se nepodařilo dokončit"))
        startNext()
    }

    /**
     * Kdo je neznámý člověk na druhé straně. Až po uložení shrnutí: hotové a zaplacené se nesmí ztratit, když tenhle
     * dotaz navíc nevyjde nebo ho systém zastaví.
     */
    private suspend fun suggestContact(callId: Long, request: SummaryRequest, settings: AzureSettings, result: CallSummary, first: Boolean) {
        val contacts = contacts ?: return
        try {
            // Hovor mezitím mohl zmizet nebo se stát soukromým.
            val call = calls.getById(callId) ?: return
            if (forbidden(call, settings) || !contacts.wanted(call, azure.current())) return
            val details = summarizer(settings).findContact(request, settings).supportedBy(request)
            if (contacts.save(call, details) && first) {
                runCatching { beforeNotify() }
                notifier.showSummaryReady(call, result.shownTitle, result.myTasks, details)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private val CallSummary.shownTitle get() = title.ifBlank { tr("Hovor") }
    private val CallSummary.myTasks get() = tasks.count { it.owner == TaskOwner.ME }

    /** Vrací false, když shrnutí mezitím přestalo platit. */
    private suspend fun save(call: CallEntity, phrases: List<PhraseEntity>, result: CallSummary, first: Boolean): Boolean {
        val corrections = result.corrections?.mapNotNull { c ->
            val phrase = phrases.getOrNull(c.index) ?: return@mapNotNull null
            when {
                c.uncertain -> PhraseCorrection(phrase.id, null, true)
                !isAcceptableCorrection(phrase.text, c.text) -> null
                else -> PhraseCorrection(phrase.id, c.text, false)
            }
        }
        val saved = summaries.replace(
            call.id, phrases,
            SummaryEntity(call.id, result.shownTitle, result.summary, result.keyPoints),
            result.tasks.map { TaskEntity(callId = call.id, text = it.text, owner = it.owner, due = it.due, time = it.time) },
            corrections,
        )
        forgetProgress(call.id)
        if (!saved) {
            // Mezitím se prohodili mluvčí nebo změnil přepis. Nové shrnutí si řeklo samo, jinak platí dosavadní.
            if (calls.getById(call.id)?.summaryStatus == StepStatus.RUNNING) {
                summaries.setStatus(call.id, if (first) StepStatus.NONE else StepStatus.DONE, null)
            }
            return false
        }
        backUp(call.id)
        if (!first) {
            notifier.clear(call.id)
        } else {
            runCatching { beforeNotify() }
            notifier.showSummaryReady(call, result.shownTitle, result.myTasks)
        }
        return true
    }

    private suspend fun fail(callId: Long, message: String): Outcome {
        if (summaries.setStatus(callId, StepStatus.FAILED, message) == 1) {
            runCatching { beforeNotify() }
            notifier.showSummaryFailed(callId, message)
            backUp(callId)
        }
        return Outcome.FAILED
    }

    companion object {
        const val MAX_ACTIVE = 3
        private const val MIN_SIMILARITY_LONG = 0.60
        private const val MIN_SIMILARITY_SHORT = 0.50
        private const val LONG_PHRASE_LEN = 16
        private const val MAX_LENGTH_GROWTH = 1.5
        private const val MAX_LENGTH_PADDING = 12
        private const val MIN_LENGTH_RATIO = 0.4
        private val DIACRITICS = Regex("""\p{Mn}+""")
        private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
        private val NUMBER = Regex("""[+-]?\d+(?:[ \u00a0\u202f]\d{3}(?!\d))*(?:[.,:/-]\d+)*""")
        private val GROUP_SPACE = Regex("""[ \u00a0\u202f]""")
        private fun numbers(text: String) = NUMBER.findAll(text).map { it.value.replace(GROUP_SPACE, "") }.toList()

        private val URL_EXTRACT = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        private val NEGATION_WORDS = setOf(
            "ne", "neni", "nejsou", "nebude", "nebudou", "nebyl", "nebyla", "nebylo", "nebyli",
            "nebudu", "nikdy", "nikdo", "nic", "nechci", "nemuzu", "nemohu", "nesmi", "nesmim",
            "nemam", "nema", "nemame", "nemaji", "neplati", "odmitam", "zrusit", "zrusim", "nezaplatim",
            // Anglicky („don’t“ se porovnává jako „don t“) a polsky. „No“ chybí, česky i polsky je to jen výplňové slovo.
            "not", "never", "nobody", "nothing", "none", "without", "cannot", "t",
            "nie", "nigdy", "nikt", "zaden", "zadna", "zadne",
        )

        /**
         * Ochrana proti prompt injection v opravách přepisu: odmítne změněná čísla/částky/telefonní čísla,
         * podvržené nebo změněné URL, obrácení záporu/smyslu, víceřádkové texty a texty s nízkou podobností.
         */
        internal fun isAcceptableCorrection(original: String, corrected: String): Boolean {
            if (corrected.isBlank() || corrected == original) return false
            if (corrected.any { it == '\n' || it == '\r' || it.code < 0x20 }) return false
            // URL v opravě musí existovat doslovně v původním textu (žádné přidané ani podvržené odkazy).
            val origUrls = extractUrls(original)
            val corrUrls = extractUrls(corrected)
            if (corrUrls != origUrls) return false
            // Čísla (částky, data, telefonní čísla) se nesmí změnit ani přibýt (povolujeme jen formátování mezer: 12 000 vs 12000).
            if (numbers(original) != numbers(corrected)) return false
            val maxAllowed = (original.length * MAX_LENGTH_GROWTH).toInt() + MAX_LENGTH_PADDING
            if (corrected.length > maxAllowed) return false
            if (original.length > 15 && corrected.length < (original.length * MIN_LENGTH_RATIO).toInt()) return false
            val a = normalizeForCompare(original)
            val b = normalizeForCompare(corrected)
            if (a.isEmpty() || b.isEmpty()) return false
            if (polarityFlipped(a, b)) return false
            val maxLen = max(a.length, b.length)
            val minSim = if (maxLen >= LONG_PHRASE_LEN) MIN_SIMILARITY_LONG else MIN_SIMILARITY_SHORT
            val distance = levenshtein(a, b)
            return 1.0 - distance.toDouble() / maxLen >= minSim
        }

        private fun extractUrls(text: String): List<String> =
            URL_EXTRACT.findAll(text).map { it.value.trimEnd('.', ',', ';', ')', ']', '"', '\'') }.toList()

        private fun polarityFlipped(a: String, b: String): Boolean {
            val wordsA = a.split(' ').filter(String::isNotEmpty)
            val wordsB = b.split(' ').filter(String::isNotEmpty)
            val negA = wordsA.count { it in NEGATION_WORDS }
            val negB = wordsB.count { it in NEGATION_WORDS }
            if (negA != negB) return true
            // Zachytí i přidanou/odebranou předponu „ne“ nebo polské „nie“ u libovolného slova (např. platí ↔ neplatí).
            val setA = wordsA.toSet()
            val setB = wordsB.toSet()
            val added = setB - setA
            val removed = setA - setB
            fun negated(words: Set<String>, plain: Set<String>) = words.any { word ->
                word.length >= 4 && listOf("ne", "nie").any { word.startsWith(it) && word.removePrefix(it) in plain }
            }
            return negated(added, removed) || negated(removed, added)
        }

        private fun normalizeForCompare(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(DIACRITICS, "")
                .lowercase()
                .replace(NON_WORD, " ")
                .trim()

        private fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            var prev = IntArray(b.length + 1) { it }
            var curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                val ca = a[i - 1]
                for (j in 1..b.length) {
                    val cost = if (ca == b[j - 1]) 0 else 1
                    curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                }
                val tmp = prev; prev = curr; curr = tmp
            }
            return prev[b.length]
        }
    }
}
