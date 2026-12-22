package cz.hnizdil.callrecorder.recording

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notifications = RecordingNotifications(context)

    @Test
    fun monitoringAlertDoesNotReplacePairingOrExposeTheMonitor() {
        notifications.askForCode()
        notifications.showDirectUnavailable()
        assertEquals(2, shown().size)
        notifications.clearDirectUnavailable()
        assertEquals("Opište párovací kód", shown().single().extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(Notification.VISIBILITY_SECRET, notifications.monitor().visibility)
    }

    private fun shown() = manager.activeNotifications.map { it.notification }

    /** Jméno a obsah hovoru nesmí číst nikdo, kdo vezme zamčený telefon do ruky. */
    @Test
    fun summaryStaysOffTheLockScreen() {
        notifications.showSummaryReady(5, "Jan Novák", "Nabídka na servis", 2)
        val n = shown().single()
        assertEquals(Notification.VISIBILITY_SECRET, n.visibility)
        assertEquals("2 úkoly pro vás · Nabídka na servis", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun finishedProcessingClearsOnlyItsOwnNotification() {
        notifications.showSilent(5)
        notifications.showSummaryFailed(5, "x")
        notifications.showSummaryFailed(6, "x")
        notifications.clear(5)
        assertEquals(2, shown().size)
        notifications.clearAll(5)
        assertEquals(1, shown().size)
        notifications.clearAll(6)
        assertTrue(shown().isEmpty())
    }

    @Test
    fun backupProblemIsReplacedAndCleared() {
        notifications.showBackupProblem("Přihlaste se znovu ke Google Disku")
        notifications.showBackupProblem("Na Google Disku není volné místo")
        assertEquals("Na Google Disku není volné místo", shown().single().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        notifications.showBackupProblem(null)
        assertTrue(shown().isEmpty())
    }

    /** Rada přepnout hovor do telefonu po hovoru nedává smysl. */
    @Test
    fun headsetAdviceEndsWithTheCall() {
        notifications.showHeadset()
        notifications.hideRecording()
        assertTrue(shown().isEmpty())
    }
}
