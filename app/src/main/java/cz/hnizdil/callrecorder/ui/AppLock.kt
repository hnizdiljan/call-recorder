package cz.hnizdil.callrecorder.ui

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.AppIcons
import java.util.WeakHashMap

/** Je aplikace odemčená? Krátké odskočení jinam ji nezamkne. */
class AppLock(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    var unlocked by mutableStateOf(false)
        private set
    private var leftAt: Long? = null
    private var graceMs = GRACE_MS

    fun unlock() { unlocked = true }

    /** Okamžitě zamkne (např. při zhasnutí obrazovky ACTION_SCREEN_OFF). */
    fun lockNow() {
        unlocked = false
        leftAt = null
        graceMs = GRACE_MS
    }

    /** Uživatel odchází vybrat něco jinam a výběr chce přinést zpátky. */
    fun expectReturn() { graceMs = ERRAND_MS }

    fun left() { leftAt = clock() }

    fun returned() {
        if (leftAt?.let { clock() - it >= graceMs } == true) unlocked = false
        leftAt = null
        graceMs = GRACE_MS
    }

    companion object {
        const val GRACE_MS = 60_000L
        const val ERRAND_MS = 5 * 60_000L
    }
}

internal const val ALLOWED_AUTHENTICATORS = Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL

/** Hlídá právě běžící ověření, aby se starý signál při novém pokusu nebo zničení aktivity zrušil. */
internal class AuthSession<T : Any>(private val onCancel: (T) -> Unit) {
    private var current: T? = null
    private var cleanup: (() -> Unit)? = null

    fun start(signal: T, onEnd: () -> Unit = {}): T {
        cancel()
        current = signal
        cleanup = onEnd
        return signal
    }

    fun finish(signal: T) {
        if (current !== signal) return
        current = null
        cleanup?.invoke()
        cleanup = null
    }

    fun cancel() {
        val signal = current ?: return
        current = null
        cleanup?.invoke()
        cleanup = null
        onCancel(signal)
    }
}

private val activeAuth = WeakHashMap<Activity, AuthSession<CancellationSignal>>()

/** Má telefon vůbec nějaký zámek? Dočasně nedostupný otisk se nepočítá jako „nemá“, aplikace by se pak otevřela bez ověření. */
val Activity.hasScreenLock: Boolean get() = getSystemService(KeyguardManager::class.java).isDeviceSecure

/** Ověří uživatele otiskem, obličejem nebo zámkem telefonu. */
fun Activity.confirmOwner(title: String, onConfirmed: () -> Unit) {
    val lifecycle = (this as? LifecycleOwner)?.lifecycle
    if (isFinishing || isDestroyed || lifecycle?.currentState == Lifecycle.State.DESTROYED) return
    val session = activeAuth.getOrPut(this) { AuthSession(CancellationSignal::cancel) }
    var observer: LifecycleEventObserver? = null
    val signal = session.start(CancellationSignal()) {
        observer?.let { lifecycle?.removeObserver(it) }
    }
    if (lifecycle != null) {
        observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY || (event == Lifecycle.Event.ON_STOP && isFinishing)) {
                session.cancel()
            }
        }
        lifecycle.addObserver(observer)
    }
    BiometricPrompt.Builder(this).setTitle(title)
        .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS).build()
        .authenticate(
            signal, mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    session.finish(signal)
                    onConfirmed()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    session.finish(signal)
                }
            },
        )
}

/** Zamčená aplikace; o ověření si řekne sama, tlačítko je pro další pokus. */
@Composable
fun LockScreen(onUnlock: () -> Unit) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onUnlock() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(AppIcons.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(tr("Aplikace je zamčená"), style = MaterialTheme.typography.titleMedium)
            Button(onUnlock) { Text(tr("Odemknout")) }
        }
    }
}

/** Nastavení se nepodařilo načíst, takže se neví, jestli je aplikace zamčená. Obsah se proto neukáže. */
@Composable
fun LockUnknown(onRetry: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Text(tr("Nastavení aplikace se nepodařilo načíst"), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Button(onRetry) { Text(tr("Zkusit znovu")) }
        }
    }
}
