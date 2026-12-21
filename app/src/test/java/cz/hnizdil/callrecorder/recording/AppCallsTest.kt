package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.backup.CallBackup
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.callerName
import cz.hnizdil.callrecorder.ui.who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppCallsTest {
    @Test
    fun callNotificationGivesAppAndName() {
        assertEquals(AppCall("com.facebook.orca", "Eva Malá"), AppCalls.from("com.facebook.orca", true, "Eva Malá", "Probíhající hovor"))
        assertEquals("bez osoby nadpis", AppCall("com.microsoft.teams", "Porada týmu"), AppCalls.from("com.microsoft.teams", true, null, "  Porada \n týmu "))
        assertEquals("nadpis jen s názvem aplikace jméno není", AppCall("com.microsoft.teams", null), AppCalls.from("com.microsoft.teams", true, null, "Teams"))
        assertEquals(80, AppCalls.from("com.whatsapp", true, "x".repeat(200), null)!!.name!!.length)
    }

    /** Zprávy a upozornění jiných aplikací se zahodí. */
    @Test
    fun otherNotificationsAreIgnored() {
        assertNull(AppCalls.from("com.facebook.orca", false, null, "Nová zpráva od Evy"))
        assertNull(AppCalls.from("com.example.bank", true, "Banka", null))
    }

    @Test
    fun callWithoutNameSaysWhichApp() {
        assertEquals("Hovor přes Teams", callerName(null, null, "com.microsoft.teams"))
        assertEquals("Eva", callerName("Eva", null, "com.facebook.orca"))
        assertEquals("Skryté číslo", callerName(null, null))
        val call = CallEntity(
            startedAt = 0, app = "com.facebook.orca", status = CallStatus.RECORDED,
            audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
        )
        assertEquals("Hovor přes Messenger", call.who)
    }

    @Test
    fun backupKeepsApp() {
        val call = CallEntity(
            startedAt = 5, contactName = "Porada", app = "com.microsoft.teams", status = CallStatus.RECORDED,
            audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
        )
        val restored = CallBackup.parse(CallBackup.of(call, emptyList(), null, emptyList()).toText())!!.call(localOnly = false)
        assertEquals("com.microsoft.teams", restored.app)
        assertNull("starší záloha bez aplikace", CallBackup.parse("""{"startedAt":1}""")!!.app)
    }
}
