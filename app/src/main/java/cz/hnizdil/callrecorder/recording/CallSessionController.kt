package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface RecordingNotifier {
    /** V produkci startForeground(type MICROPHONE) – volá se PŘED spuštěním záznamu. */
    fun showRecording(callId: Long)
    fun hideRecording()
    fun showFailure(message: String)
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
        private set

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
        notifier.showFailure("Nahrávání se přerušilo. Co se stihlo nahrát, najdete v seznamu hovorů.")
    }

    /**
     * Upozornění aplikace na hovor (Teams, Messenger…). Přijde při vyzvánění, nebo až během hovoru;
     * běžný hovor s číslem nepřepíše.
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
        if (row.phoneNumber != null) return null
        val name = call.name ?: row.contactName.takeIf { row.app == call.app }
        if (row.app == call.app && row.contactName == name) return null
        return row.copy(app = call.app, contactName = name)
    }

    suspend fun discardCurrent() = mutex.withLock {
        val id = currentCallId ?: return@withLock
        declined = true
        speakerJob?.cancel()
        capture.stop()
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
        pendingApp?.takeIf { (_, at) -> startedAt - at <= APP_CALL_MS }?.let { (call, _) -> withApp(row.copy(id = id), call)?.let { dao.update(it) } }
        pendingApp = null
        notifier.showRecording(id)
        val usedMic = try {
            capture.start(wav)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = (e as? CaptureException)?.message ?: "Nahrávání se nepodařilo spustit (${e.javaClass.simpleName})"
            wav.delete()
            dao.update((dao.getById(id) ?: row.copy(id = id)).copy(wavPath = null, status = CallStatus.FAILED, errorMessage = message))
            notifier.hideRecording()
            notifier.showFailure(message)
            return
        }
        currentCallId = id
        // Přímý záznam se potvrdí až po hovoru; kdyby aplikace spadla, zůstane nahrávka z mikrofonu.
        dao.getById(id)?.let { dao.update(it.copy(micMode = usedMic.takeUnless { mic -> mic == MicMode.DIRECT } ?: MicMode.STEREO)) }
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
                if (currentCallId == id) dao.getById(id)?.let { dao.update(it.copy(phoneNumber = who.number, contactName = who.name, app = null)) }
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
        val interruption = result.error?.let { "Nahrávání se přerušilo: $it" }
        dao.getById(id)?.let {
            dao.update(
                it.copy(
                    endedAt = endedAt,
                    durationSec = ((endedAt - it.startedAt) / 1000).toInt(),
                    levelsCsv = result.levels.toLevelsCsv(),
                    status = CallStatus.FINALIZING,
                    errorMessage = interruption,
                    micDetail = result.micDetail,
                    micMode = if (result.direct) MicMode.DIRECT else result.micMode ?: it.micMode,
                    headsetWarning = headsetUsed && !result.direct,
                ),
            )
        }
        currentCallId = null
        notifier.hideRecording()
        interruption?.let(notifier::showFailure)
        finalizer.enqueue(id)
    }

    companion object {
        const val STATE_IDLE = 0
        const val STATE_OFFHOOK = 2
        /** Vyzvánění trvá nejvýš minutu, s rezervou. */
        private const val APP_CALL_MS = 120_000L
    }
}
