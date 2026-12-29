package cz.hnizdil.callrecorder.recording

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.R
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.reminders.Overview
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        notifications.showDirectUnavailable(blocked = true)
        assertEquals("nahradí předchozí", 2, shown().size)
        assertTrue(shown().any { "Baterie bez omezení" in it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() })
        notifications.clearDirectUnavailable()
        assertEquals("Opište párovací kód", shown().single().extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(Notification.VISIBILITY_SECRET, notifications.monitor(DirectWatch.READY).visibility)
    }

    private fun call(id: Long, name: String?, number: String? = null) = CallEntity(
        id = id, startedAt = 0, contactName = name, phoneNumber = number, status = CallStatus.RECORDED,
        audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
    )

    private fun shown() = manager.activeNotifications.map { it.notification }

    /** Jméno a obsah hovoru nesmí číst nikdo, kdo vezme zamčený telefon do ruky. */
    @Test
    fun summaryStaysOffTheLockScreen() {
        notifications.showSummaryReady(call(5, "Jan Novák"), "Nabídka na servis", 2)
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

    private fun title() = shown().single().extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun tap(action: String) = DiscardReceiver().onReceive(context, Intent(action))

    /** Jedno klepnutí omylem nesmí nahrávku zahodit. */
    @Test
    fun discardAsksFirst() {
        notifications.showRecording(1)
        val id = manager.activeNotifications.single().id
        assertEquals(listOf("Zahodit"), shown().single().actions.map { it.title.toString() })

        tap(DiscardReceiver.ASK)
        assertEquals("Opravdu zahodit nahrávku?", title())
        assertEquals("stejné upozornění drží službu v popředí", id, manager.activeNotifications.single().id)
        val (discard, keep) = shown().single().actions
        assertEquals(listOf("Zahodit", "Nahrávat dál"), listOf(discard, keep).map { it.title.toString() })
        assertTrue(discard.isAuthenticationRequired)
        assertFalse(keep.isAuthenticationRequired)

        tap(DiscardReceiver.KEEP)
        assertEquals("Nahrávám hovor", title())
        notifications.hideRecording()
    }

    /** Podle bodu u sluchátka se ve stavové liště pozná, že se právě nahrává. */
    @Test
    fun onlyRecordingHasTheDot() {
        fun icon() = shown().single().smallIcon.resId
        notifications.showRecording(1)
        assertEquals(R.drawable.ic_stat_recording, icon())
        tap(DiscardReceiver.ASK)
        assertEquals("dotaz na zahození nahrávání nekončí", R.drawable.ic_stat_recording, icon())
        notifications.hideRecording()

        assertEquals(R.drawable.ic_stat_call, notifications.monitor(DirectWatch.READY).smallIcon.resId)
        notifications.showSummaryReady(call(5, "Jan Novák"), "Nabídka na servis", 2)
        assertEquals(R.drawable.ic_stat_call, icon())
    }

    /** Obecný trojúhelník Androidu by neprozradil, že se ozývá tato aplikace. */
    @Test
    fun problemHasTheIconOfTheApp() {
        fun icon() = shown().single().smallIcon.resId
        notifications.showDirectResult(ok = false, message = "x", offerWifi = false)
        assertEquals(R.drawable.ic_stat_problem, icon())
        notifications.showDirectResult(ok = true, message = "x", offerWifi = false)
        assertEquals(R.drawable.ic_stat_call, icon())
        notifications.clearDirect()
        notifications.showBackupProblem("x")
        assertEquals(R.drawable.ic_stat_problem, icon())
    }

    @Test
    fun questionDoesNotOutliveTheCall() {
        notifications.showRecording(1)
        notifications.hideRecording()
        tap(DiscardReceiver.ASK)
        assertTrue(shown().isEmpty())
    }

    /** Rada přepnout hovor do telefonu po hovoru nedává smysl. */
    @Test
    fun headsetAdviceEndsWithTheCall() {
        notifications.showHeadset()
        notifications.hideRecording()
        assertTrue(shown().isEmpty())
    }

    /** Při zapnutém zámku aplikace notifikace nesmí prozradit jméno, téma ani text úkolů. */
    @Test
    fun appLockRedactsSensitiveNotificationsAndSetsSecretVisibility() {
        val locked = RecordingNotifications(context, isAppLocked = { true })
        locked.showSummaryReady(call(7, null, "+420777123456"), "Citlivá smlouva", 2, ContactDetails(name = "Tajný Kontakt"))
        locked.showOverview(Overview("2 úkoly na dnešek", listOf("Jan: Poslat tajnou smlouvu")))
        locked.showRecording(7)
        locked.showFailure("chyba")
        val all = shown()
        assertEquals(4, all.size)
        assertTrue("všechna citlivá upozornění mají VISIBILITY_SECRET", all.all { it.visibility == Notification.VISIBILITY_SECRET })
        val texts = all.flatMap { n ->
            listOfNotNull(
                n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            )
        }.joinToString("\n")
        assertFalse(texts, "Tajný Kontakt" in texts)
        assertFalse(texts, "777123456" in texts)
        assertFalse(texts, "Citlivá smlouva" in texts)
        assertFalse(texts, "Poslat tajnou smlouvu" in texts)
    }

    @Test
    fun unknownCallerIsOfferedAsANewContact() {
        fun line(key: String) = shown().single().extras.getCharSequence(key).toString()
        notifications.showSummaryReady(call(5, null, "+420777123456"), "Oprava kotle", 0)
        assertFalse("nejspíš" in line(Notification.EXTRA_TITLE))
        notifications.showSummaryReady(call(5, null, "+420777123456"), "Oprava kotle", 0, ContactDetails(name = "Petr Malý"))
        assertEquals("Shrnutí hovoru: nejspíš Petr Malý", line(Notification.EXTRA_TITLE))
        assertEquals("Uložit do kontaktů? · Oprava kotle", line(Notification.EXTRA_TEXT))
    }
}
