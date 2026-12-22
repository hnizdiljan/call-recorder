package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.CallContact
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallPerson
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.RecordingUpdate
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

class FakeCallDao : CallDao {
    val rows = linkedMapOf<Long, CallEntity>()
    var failUpdates = false
    private var nextId = 1L
    private val flow = MutableStateFlow(0)

    override suspend fun toggleFavorite(id: Long) { rows[id]?.let { rows[id] = it.copy(favorite = !it.favorite); flow.value++ } }
    override suspend fun insert(call: CallEntity): Long {
        val id = nextId++; rows[id] = call.copy(id = id); flow.value++; return id
    }
    override suspend fun updateRecording(recording: RecordingUpdate): Int = with(recording) {
        if (failUpdates) throw IllegalStateException("disk full")
        val previous = rows[id] ?: return@with 0
        rows[id] = previous.copy(
            endedAt = endedAt, durationSec = durationSec, phoneNumber = phoneNumber, contactName = contactName,
            direction = direction, wavPath = wavPath, audioPath = audioPath, originalPath = originalPath,
            speakerApplied = speakerApplied, status = status, errorMessage = errorMessage, silentWarning = silentWarning,
            levelsCsv = levelsCsv, micMode = micMode, micDetail = micDetail, headsetWarning = headsetWarning, app = app, otherCallers = otherCallers,
        )
        flow.value++
        1
    }
    override suspend fun delete(call: CallEntity) { rows.remove(call.id); flow.value++ }
    override suspend fun getById(id: Long) = rows[id]
    override suspend fun findByStatus(vararg status: CallStatus) = rows.values.filter { it.status in status }
    override fun observeAll(): Flow<List<CallEntity>> = flow.map { rows.values.sortedByDescending { it.startedAt } }
    override suspend fun people() = rows.values.sortedByDescending { it.startedAt }
        .map { CallPerson(it.id, it.startedAt, it.phoneNumber, it.contactName, it.localOnly) }
    override suspend fun unnamedNumbers() = rows.values.filter { it.contactName == null && it.app == null }.mapNotNull { it.phoneNumber }.distinct()
    override suspend fun setContactName(number: String, name: String) = Unit
    override fun observeForPerson(anchorId: Long, contactName: String?, hasPhone: Boolean): Flow<List<CallEntity>> = flow.map {
        rows.values.filter { it.id == anchorId || contactName != null && it.contactName == contactName || hasPhone && it.phoneNumber != null }
            .sortedByDescending { it.startedAt }
    }
    override suspend fun findTranscribedPublic() =
        rows.values.filter { it.transcriptStatus == StepStatus.DONE && !it.localOnly }.sortedByDescending { it.startedAt }
    override suspend fun keepInPhone(id: Long) { rows[id]?.let { rows[id] = it.copy(localOnly = true); flow.value++ } }
    override suspend fun retryRecording(id: Long): Int {
        val failed = rows[id]?.takeIf { it.status == CallStatus.FAILED } ?: return 0
        rows[id] = failed.copy(status = CallStatus.FINALIZING, errorMessage = null); flow.value++
        return 1
    }
    override suspend fun contacts() = rows.values.map { CallContact(it.id, it.phoneNumber, it.contactName, it.otherCallers) }
    /** Kolikrát se někdo začal dívat na hovor; každé sledování je v aplikaci jeden dotaz do databáze. */
    var observers = 0
    override fun observeById(id: Long): Flow<CallEntity?> = flow.onStart { observers++ }.map { rows[id] }
}

class FakeSettingsStore(initial: RecordingSettings = RecordingSettings()) : SettingsStore {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<RecordingSettings> = state
    override suspend fun current() = state.value
    override suspend fun update(transform: (RecordingSettings) -> RecordingSettings) { state.value = transform(state.value) }
}

class FakeCapture(private val events: MutableList<String>) : AudioCapture {
    var failWith: Exception? = null
    var levels = listOf(-40, -35)
    var error: String? = null
    var startCount = 0
    var usedMode = MicMode.STEREO
    var direct = false
    /** Jak nahrával mikrofon, když přímý záznam nevyšel. */
    var fallbackMode: MicMode? = null
    var isActive = false

    override fun start(wav: File): MicMode {
        events += "capture.start"
        failWith?.let { throw it }
        startCount++; isActive = true
        wav.writeBytes(ByteArray(10))
        return usedMode
    }
    override fun stop(): CaptureResult {
        events += "capture.stop"; isActive = false; return CaptureResult(levels, error, "vstup bottom", direct, fallbackMode)
    }
}

class FakeSpeaker(var result: Boolean = true) : SpeakerphoneController {
    val applied = mutableListOf<SpeakerMethod>()
    var onApply: suspend () -> Unit = {}
    override suspend fun apply(method: SpeakerMethod): Boolean { applied += method; onApply(); return result }
}

class FakeInCallAudio : InCallAudio {
    var raise: Boolean? = null
    var stopCount = 0
    var onHeadset: () -> Unit = {}
    var failWith: Exception? = null
    override fun start(raiseVolume: Boolean, onHeadset: () -> Unit) { failWith?.let { throw it }; raise = raiseVolume; this.onHeadset = onHeadset }
    override fun stop() { stopCount++ }
    var restoreCount = 0
    override fun restoreLeftoverVolume() { restoreCount++ }
}

class FakeNotifier(private val events: MutableList<String> = mutableListOf()) : RecordingNotifier {
    val failures = mutableListOf<String>()
    val silent = mutableListOf<Long>()
    var hideCount = 0
    override fun showRecording(callId: Long) { events += "notifier.showRecording" }
    override fun hideRecording() { hideCount++ }
    override fun showFailure(message: String, saved: Boolean) { failures += message }
    override fun showSilent(callId: Long) { silent += callId }
    var headsetCount = 0
    override fun showHeadset() { headsetCount++ }
}

class FakeFinalizer : FinalizeScheduler {
    val enqueued = mutableListOf<Long>()
    override fun enqueue(callId: Long) { enqueued += callId }
}
