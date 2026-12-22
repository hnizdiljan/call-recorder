package cz.hnizdil.callrecorder.recording

import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.transformLatest

/**
 * Telegram a některé další aplikace hovor telefonu nenahlásí. Pozná se podle tří věcí najednou: aplikace na něj ukazuje
 * upozornění ([announced]), telefon je v režimu hovoru ([communicating]) a někdo k hovoru používá mikrofon ([microphone]).
 * Mikrofon se zapne až po spojení a během hovoru může na chvíli vypadnout, proto rozhoduje jen o začátku.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun appCallRuns(announced: Flow<Boolean>, communicating: Flow<Boolean>, microphone: Flow<Boolean>): Flow<Boolean> =
    announced.distinctUntilChanged().flatMapLatest { shown ->
        // Mimo hovor se zvuk vůbec nesleduje.
        if (!shown) flowOf(false)
        else combine(communicating, microphone) { mode, mic -> mode to mic }.runningFold(false) { runs, (mode, mic) -> mode && (runs || mic) }
    }.distinctUntilChanged().transformLatest {
        // Aplikace, která hovor telefonu hlásí, to do té doby stihne.
        if (it) delay(REPORT_MS)
        emit(it)
    }.distinctUntilChanged()

private const val REPORT_MS = 1_000L

fun AudioManager.communicating(): Flow<Boolean> = callbackFlow {
    val listener = AudioManager.OnModeChangedListener { trySend(it == AudioManager.MODE_IN_COMMUNICATION) }
    addOnModeChangedListener(Runnable::run, listener)
    trySend(mode == AudioManager.MODE_IN_COMMUNICATION)
    awaitClose { removeOnModeChangedListener(listener) }
}.distinctUntilChanged()

/** Kdo nahrává, Android neprozradí, jen že k hovoru; vlastní nahrávání aplikace používá jiný zdroj zvuku. */
fun AudioManager.callMicrophone(): Flow<Boolean> = callbackFlow {
    fun inCall(all: List<AudioRecordingConfiguration>) = all.any { it.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION }
    val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            trySend(inCall(configs))
        }
    }
    registerAudioRecordingCallback(callback, Handler(Looper.getMainLooper()))
    trySend(inCall(activeRecordingConfigurations))
    awaitClose { unregisterAudioRecordingCallback(callback) }
}.distinctUntilChanged()

/** Spojí stav telefonu s hovory, které telefon nezná, do jedné řady stavů pro [CallSessionController]. */
class CallSwitch {
    private enum class Owner { NOBODY, PHONE, APP }
    private var owner = Owner.NOBODY
    private var phone = CallSessionController.STATE_IDLE
    /** Hovor aplikace, o kterém telefon ví; po jeho konci nesmí doznívající upozornění začít další nahrávku. */
    private var reported = false

    fun next(phoneState: Int, app: Boolean): List<Int> {
        val changed = phoneState != phone
        phone = phoneState
        val offHook = phoneState == CallSessionController.STATE_OFFHOOK
        reported = app && (reported || offHook)
        val next = if (offHook) Owner.PHONE else if (app && !reported) Owner.APP else Owner.NOBODY
        if (next == owner) return if (changed && owner == Owner.NOBODY) listOf(phoneState) else emptyList()
        // Každý hovor má vlastní nahrávku, i když na sebe navazují.
        return listOfNotNull(
            CallSessionController.STATE_IDLE.takeIf { owner != Owner.NOBODY },
            CallSessionController.STATE_OFFHOOK.takeIf { next != Owner.NOBODY },
        ).also { owner = next }
    }
}
