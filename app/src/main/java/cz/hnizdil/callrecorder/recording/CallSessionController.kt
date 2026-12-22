package cz.hnizdil.callrecorder.recording

import android.util.Log
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.alsoCalled
import cz.hnizdil.callrecorder.data.withAlsoCalled
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.safeErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface RecordingNotifier {
    /** V produkci startForeground(type MICROPHONE) – volá se PŘED spuštěním záznamu. */
    fun showRecording(callId: Long)
    fun hideRecording()
    /** [saved]: část hovoru se nahrála a je v seznamu. */
    fun showFailure(message: String, saved: Boolean = false)
    fun showSilent(callId: Long)
    fun showHeadset()
}

fun interface FinalizeScheduler {
    fun enqueue(callId: Long)
}

fun interface SpeakerphoneController {
    suspend fun apply(method: SpeakerMethod): Boolean
}

/** Stavový automat jednoho nahrávaného hovoru, řízený stavem telefonu. */
class CallSessionController(
    private val settings: SettingsStore,
    private val dao: CallDao,
    private val storage: CallStorage,
    private val capture: AudioCapture,
    private val speaker: SpeakerphoneController,
    private val notifier: RecordingNotifier,
    private val finalizer: FinalizeScheduler,
    private val inCallAudio: InCallAudio,
    private val scope: CoroutineScope,
    private val caller: CallerSource? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Nahrávání začalo nebo skončilo. */
    private val onRecording: (Boolean) -> Unit = {},
) {
    private val mutex = Mutex()

    /** Zapínání reproduktoru; trvá až několik sekund, proto běží mimo zámek. */
    private var speakerJob: Job? = null

    @Volatile private var headsetUsed = false
    /** Upozornění na hovor z aplikace, které přišlo dřív než hovor (při vyzvánění). */
    private var pendingApp: Pair<AppCall, Long>? = null

    /** Tenhle hovor se nahrávat nemá; čekající hovor ho nesmí znovu spustit. */
    private var declined = false

    @Volatile var currentCallId: Long? = null
        private set(value) {
            field = value
            onRecording(value != null)
        }

    /** Nikdy nehází: neočekávaná chyba se uklidí, nahlásí a audio se pošle k dokončení. */
    suspend fun onCallState(state: Int) = mutex.withLock {
        try {
            when (state) {
                STATE_OFFHOOK -> if (currentCallId == null && !declined) startRecording()
                STATE_IDLE -> {
                    declined = false
                    pendingApp = null
                    caller?.ended()
                    if (currentCallId != null) stopRecording()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recoverFromError(e)
        }
    }

    private fun recoverFromError(e: Exception) {
        val id = currentCallId
        speakerJob?.cancel()
        runCatching { capture.stop() }
        runCatching { inCallAudio.stop() }
        currentCallId = null
        notifier.hideRecording()
        // Řádek zůstal RECORDING/FINALIZING – finalizace zachrání, co se nahrálo.
        if (id != null) runCatching { finalizer.enqueue(id) }
        if (id != null) notifier.showFailure(tr("Nahrávání se přerušilo. Co se stihlo nahrát, najdete v seznamu hovorů."), saved = true)
        else notifier.showFailure(tr("Nahrávání se nepodařilo spustit ({0})", e.javaClass.simpleName))
    }

    /**
     * Upozornění aplikace na hovor (Teams, Messenger…). Přijde při vyzvánění, nebo až během hovoru;
     * běžný hovor s číslem nepřepíše. Platí poslední; všichni ostatní zůstanou v [CallEntity.alsoCalled].
     */
    suspend fun onAppCall(call: AppCall) = mutex.withLock {
        val id = currentCallId
        if (id == null) {
            pendingApp = call to clock()
            return@withLock
        }
        dao.getById(id)?.let { row -> withApp(row, call)?.let { dao.update(it) } }
    }

    private fun withApp(row: CallEntity, call: AppCall): CallEntity? {
        if (row.phoneNumber != null) {
            // Zvonění beze jména se běžného hovoru netýká; přijatý hovor beze jména znamená, že se mluvilo s někým neznámým.
            val who = call.name ?: "".takeIf { call.ongoing } ?: return null
            return row.withAlsoCalled(row.alsoCalled + who).takeIf { it != row }
        }
        // Jen upozornění na probíhající hovor hned po zvednutí dokazuje, čí nahrávka je. Jindy mohl někdo pouze
        // zazvonit do hovoru, který se neohlásil.
        val confirmed = call.ongoing && clock() - row.startedAt <= CONFIRM_MS
        val name = call.name ?: row.contactName.takeIf { row.app == call.app }
        // Upozornění beze jména nepotvrdí jméno, které je jen ze zvonění.
        val sure = confirmed && (call.name != null || row.contactName == null)
        val others = if (sure && row.app == call.app && row.alsoCalled == UNCONFIRMED) emptyList() else row.alsoCalled
        if (row.app == call.app && row.contactName == name) return row.withAlsoCalled(others).takeIf { it != row }
        val replaced = row.contactName.orEmpty().takeIf { row.app != null && (row.app != call.app || row.contactName != null) }
        return row.copy(app = call.app, contactName = name).withAlsoCalled(others + (replaced?.let(::listOf) ?: if (confirmed) emptyList() else UNCONFIRMED))
    }

    suspend fun discardCurrent() = mutex.withLock {
        val id = currentCallId ?: return@withLock
        declined = true
        speakerJob?.cancel()
        runCatching { capture.stop() }
        runCatching { inCallAudio.stop() }
        dao.getById(id)?.let { storage.deleteFiles(it); dao.delete(it) }
        currentCallId = null
        notifier.hideRecording()
    }

    suspend fun recoverOrphans() = mutex.withLock {
        runCatching { inCallAudio.restoreLeftoverVolume() }
        dao.findByStatus(CallStatus.RECORDING, CallStatus.FINALIZING)
            .filter { it.id != currentCallId }
            .forEach { finalizer.enqueue(it.id) }
    }

    private suspend fun optional(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CallRecorder", "Údaj k nahrávce se neuložil: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun startRecording() {
        val s = settings.current()
        if (!s.enabled) return
        // Nahrává se, i když se pravidlo nepodaří ověřit; po hovoru se ověřuje znovu.
        if (runCatching { caller?.mayRecord() }.getOrNull() == false) {
            declined = true
            return
        }
        val method = s.speakerMethod
        val startedAt = clock()
        val wav = storage.newWavFile(startedAt)
        val row = CallEntity(
            startedAt = startedAt, wavPath = wav.path, audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = method,
            status = CallStatus.RECORDING,
        )
        val id = dao.insert(row)
        // Hovor z aplikace ohlásila už při vyzvánění; starší upozornění patří jinému hovoru.
        // Než ho aplikace potvrdí, mohl i ten čerstvý odmítnutý hovor patřit někomu jinému.
        val app = pendingApp?.takeIf { (_, at) -> startedAt - at <= APP_CALL_MS }?.first
        // Doplňující údaje nesmí nahrávání zastavit; jméno aplikace se zapíše i s dalším upozorněním.
        if (app != null) optional { withApp(row.copy(id = id), app)?.let { dao.update(it.withAlsoCalled(UNCONFIRMED)) } }
        pendingApp = null
        notifier.showRecording(id)
        val usedMic = try {
            capture.start(wav)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = (e as? CaptureException)?.message ?: tr("Nahrávání se nepodařilo spustit ({0})", e.javaClass.simpleName)
            wav.delete()
            dao.update((dao.getById(id) ?: row.copy(id = id)).copy(wavPath = null, status = CallStatus.FAILED, errorMessage = message))
            notifier.hideRecording()
            notifier.showFailure(message)
            return
        }
        currentCallId = id
        // Přímý záznam vedle mikrofonu se potvrdí až po hovoru; kdyby aplikace spadla, zůstane nahrávka z mikrofonu.
        val inWav = if (usedMic == MicMode.DIRECT && !capture.directToWav) MicMode.STEREO else usedMic
        optional { dao.getById(id)?.let { dao.update(it.copy(micMode = inWav)) } }
        headsetUsed = false
        // Přímý záznam slyší druhou stranu všude stejně; hlasitost, sluchátka ani reproduktor nehrají roli.
        val direct = usedMic == MicMode.DIRECT
        // Hlasitost a upozornění na sluchátka jsou navíc; jejich chyba nesmí ukončit nahrávání.
        runCatching {
            inCallAudio.start(s.maxCallVolume && !direct) {
                headsetUsed = true
                if (!direct) notifier.showHeadset()
            }
        }
        scope.launch {
            val who = runCatching { caller?.identify() }.getOrNull()?.takeIf { it.number != null } ?: return@launch
            mutex.withLock {
                // Běžný hovor s číslem: upozornění jiné aplikace k němu nepatří.
                if (currentCallId == id) dao.getById(id)?.let {
                    val others = if (it.app == null) it.alsoCalled else it.alsoCalled - UNCONFIRMED.toSet() + listOfNotNull(it.contactName)
                    dao.update(it.copy(phoneNumber = who.number, contactName = who.name, app = null).withAlsoCalled(others))
                }
            }
        }
        if (method != SpeakerMethod.OFF && !direct) {
            speakerJob = scope.launch {
                val applied = runCatching { speaker.apply(method) }.getOrDefault(false)
                mutex.withLock {
                    if (currentCallId == id) dao.getById(id)?.let { dao.update(it.copy(speakerApplied = applied)) }
                }
            }
        }
    }

    private suspend fun stopRecording() {
        val id = currentCallId ?: return
        speakerJob?.cancel()
        val result = capture.stop()
        runCatching { inCallAudio.stop() }
        val endedAt = clock()
        val interruption = result.error?.let { tr("Nahrávání se přerušilo: {0}", it) }
        suspend fun save() = dao.getById(id)?.let {
            dao.update(
                it.copy(
                    endedAt = endedAt,
                    durationSec = ((endedAt - it.startedAt) / 1000).toInt(),
                    // Bez naměřené hlasitosti ji zpracování zjistí z nahrávky.
                    levelsCsv = result.levels.toLevelsCsv().ifEmpty { null },
                    status = CallStatus.FINALIZING,
                    errorMessage = interruption,
                    micDetail = result.micDetail,
                    micMode = if (result.direct) MicMode.DIRECT else result.micMode ?: it.micMode,
                    headsetWarning = headsetUsed && !result.direct,
                ),
            )
        }
        // Bez zápisu by se nevědělo, co v nahrávce je; záznam už skončil, chvilkovou chybu databáze jde počkat.
        try {
            save()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            delay(SAVE_RETRY_MS)
            save()
        }
        currentCallId = null
        notifier.hideRecording()
        interruption?.let { notifier.showFailure(it, saved = true) }
        finalizer.enqueue(id)
    }

    companion object {
        private const val SAVE_RETRY_MS = 500L
        const val STATE_IDLE = 0
        const val STATE_OFFHOOK = 2
        /** Vyzvánění trvá nejvýš minutu, s rezervou. */
        private const val APP_CALL_MS = 120_000L
        /** Do kdy po zvednutí ukáže aplikace upozornění na probíhající hovor. */
        private const val CONFIRM_MS = 15_000L
        /** Kromě známého jména mohl být v hovoru kdokoli. */
        private val UNCONFIRMED = listOf("")
    }
}
