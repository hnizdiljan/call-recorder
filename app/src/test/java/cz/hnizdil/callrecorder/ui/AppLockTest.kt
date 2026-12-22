package cz.hnizdil.callrecorder.ui

import android.hardware.biometrics.BiometricManager.Authenticators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {
    private var now = 1_000L
    private val lock = AppLock { now }

    @Test
    fun shortVisitElsewhereKeepsItOpen() {
        assertFalse(lock.unlocked)
        lock.unlock()
        lock.left(); now += AppLock.GRACE_MS - 1; lock.returned()
        assertTrue(lock.unlocked)
        lock.left(); now += AppLock.GRACE_MS; lock.returned()
        assertFalse(lock.unlocked)
    }

    @Test
    fun choosingContactMayTakeLonger() {
        lock.unlock(); lock.expectReturn()
        lock.left(); now += AppLock.ERRAND_MS - 1; lock.returned()
        assertTrue(lock.unlocked)
        lock.left(); now += AppLock.GRACE_MS; lock.returned()
        assertFalse("jen jednou", lock.unlocked)
    }

    @Test
    fun allowedAuthenticatorsRequireStrongBiometricsOrDeviceCredential() {
        assertEquals(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL, ALLOWED_AUTHENTICATORS)
    }

    @Test
    fun newAuthCancelsPreviousSignalAndRunsCleanup() {
        val cancelled = mutableListOf<String>()
        val ended = mutableListOf<String>()
        val session = AuthSession<String> { cancelled += it }

        session.start("first") { ended += "first" }
        session.start("second") { ended += "second" }
        assertEquals(listOf("first"), cancelled)
        assertEquals(listOf("first"), ended)

        // Pozdní dokončení starého pokusu nesmí ovlivnit nový.
        session.finish("first")
        assertEquals(listOf("first"), ended)

        session.cancel()
        session.cancel()
        assertEquals(listOf("first", "second"), cancelled)
        assertEquals(listOf("first", "second"), ended)
    }

    @Test
    fun finishedAuthCleansUpWithoutCancelling() {
        val cancelled = mutableListOf<String>()
        var cleanedUp = 0
        val session = AuthSession<String> { cancelled += it }

        session.start("only") { cleanedUp++ }
        session.finish("only")
        session.cancel()

        assertTrue(cancelled.isEmpty())
        assertEquals(1, cleanedUp)
    }

    @Test
    fun lockNowImmediatelyLocksEvenWithinGraceOrErrand() {
        lock.unlock()
        lock.expectReturn()
        lock.left()
        now += 1_000L
        lock.lockNow()
        assertFalse(lock.unlocked)
        lock.returned()
        assertFalse(lock.unlocked)
    }
}
