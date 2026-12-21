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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import cz.hnizdil.callrecorder.ui.components.AppIcons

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

/** Má telefon vůbec nějaký zámek? */
val Activity.hasScreenLock: Boolean get() = getSystemService(KeyguardManager::class.java).isDeviceSecure

/** Ověří uživatele otiskem, obličejem nebo zámkem telefonu. */
fun Activity.confirmOwner(title: String, onConfirmed: () -> Unit) {
    BiometricPrompt.Builder(this).setTitle(title)
        .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).build()
        .authenticate(
            CancellationSignal(), mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onConfirmed()
            },
        )
}

/** Zamčená aplikace; o ověření si řekne sama, tlačítko je pro další pokus. */
@Composable
fun LockScreen(onUnlock: () -> Unit) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onUnlock() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(AppIcons.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text("Aplikace je zamčená", style = MaterialTheme.typography.titleMedium)
            Button(onUnlock) { Text("Odemknout") }
        }
    }
}
