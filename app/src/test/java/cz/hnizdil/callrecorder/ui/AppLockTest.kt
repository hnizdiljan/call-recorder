package cz.hnizdil.callrecorder.ui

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
