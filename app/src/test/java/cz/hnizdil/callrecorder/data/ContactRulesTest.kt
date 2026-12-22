package cz.hnizdil.callrecorder.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContactRulesTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val calls = db.callDao()
    private val rules = ContactRules(db.contactRuleDao(), calls)

    @After fun close() = db.close()

    private suspend fun call(number: String?, name: String? = null, transcript: StepStatus = StepStatus.NONE, backup: StepStatus = StepStatus.NONE) = calls.insert(
        CallEntity(
            startedAt = 1, phoneNumber = number, contactName = name, audioPath = "/a.m4a", status = CallStatus.RECORDED, transcriptStatus = transcript,
            backupStatus = backup, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
        ),
    )

    @Test
    fun numberMatchesWithAndWithoutPrefix() = runTest {
        rules.set("Lékař", listOf("777 123 456"), PrivacyRule.NO_RECORD)
        assertEquals(PrivacyRule.NO_RECORD, rules.ruleFor("+420777123456", null))
        assertEquals(PrivacyRule.NO_RECORD, rules.ruleFor("00420 777 123 456", null))
        assertEquals("nové číslo stejného kontaktu", PrivacyRule.NO_RECORD, rules.ruleFor("+420111", "Lékař"))
        assertNull(rules.ruleFor("+420777123457", "Někdo"))
        assertNull("skryté číslo", rules.ruleFor(null, null))
        assertFalse("krátké číslo není koncovka dlouhého", sameNumber("456", "777123456"))
        assertTrue(rules.anyoneUnrecorded())
    }

    @Test
    fun stricterRuleWins() = runTest {
        rules.set("Máma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        db.contactRuleDao().insert(ContactRule(name = "Doma", numbers = listOf("777111222"), rule = PrivacyRule.NO_RECORD))
        assertEquals(PrivacyRule.NO_RECORD, rules.ruleFor("777111222", "Máma"))
    }

    @Test
    fun changingRuleReplacesThePreviousOne() = runTest {
        rules.set("Máma", listOf("777111222"), PrivacyRule.NO_RECORD)
        rules.set("Máma", listOf("777333444"), PrivacyRule.LOCAL_ONLY)
        val only = rules.all.first().single()
        assertEquals(PrivacyRule.LOCAL_ONLY, only.rule)
        assertEquals(setOf("777111222", "777333444"), only.numbers.toSet())
        rules.set("Máma", emptyList(), null)
        assertTrue(rules.all.first().isEmpty())
    }

    /** Uložené hovory čekající na odeslání se po označení kontaktu odeslat nesmějí. */
    @Test
    fun storedCallsFollowTheRule() = runTest {
        val waiting = call("+420777111222", transcript = StepStatus.QUEUED, backup = StepStatus.QUEUED)
        val done = call(null, "Máma", transcript = StepStatus.DONE, backup = StepStatus.DONE)
        val other = call("+420777999888", transcript = StepStatus.QUEUED)
        rules.set("Máma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        with(calls.getById(waiting)!!) {
            assertTrue(localOnly); assertEquals(StepStatus.NONE, transcriptStatus); assertEquals(StepStatus.NONE, backupStatus)
        }
        with(calls.getById(done)!!) {
            assertTrue(localOnly); assertEquals(StepStatus.DONE, transcriptStatus); assertEquals(StepStatus.DONE, backupStatus)
        }
        assertFalse(calls.getById(other)!!.localOnly)
        rules.set("Máma", listOf("777111222"), null)
        assertFalse(calls.getById(waiting)!!.localOnly)
    }

    /** Přepis v telefonu soukromý hovor nikam neposílá, čekání na něj se neruší. */
    @Test
    fun workInPhoneKeepsWaiting() = runTest {
        val id = call("777111222", transcript = StepStatus.QUEUED)
        ContactRules(db.contactRuleDao(), calls, inPhone = { ContactRules.InPhone(transcripts = true) }).set("Máma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        assertEquals(StepStatus.QUEUED, calls.getById(id)!!.transcriptStatus)
    }

    /** V záloze je verze z doby před soukromím, po jeho zrušení se doplní. */
    @Test
    fun releasedCallIsBackedUpAgain() = runTest {
        val id = call("777111222", backup = StepStatus.DONE)
        rules.set("Máma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        assertEquals(StepStatus.DONE, calls.getById(id)!!.backupStatus)
        rules.set("Máma", listOf("777111222"), null)
        assertEquals(StepStatus.QUEUED, calls.getById(id)!!.backupStatus)
    }

    @Test
    fun releaseCoversRuleOfAnotherContactWithTheSameNumber() = runTest {
        val id = call("777111222", "Máma")
        rules.set("Doma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        rules.set("Lékař", listOf("777999888"), PrivacyRule.LOCAL_ONLY)
        rules.release("Máma", listOf("777111222"))
        assertEquals(listOf("Lékař"), rules.all.first().map { it.name })
        assertFalse(calls.getById(id)!!.localOnly)
    }

    @Test
    fun privateCallIsLeftOutOfEverythingAutomatic() = runTest {
        val id = call("777111222")
        rules.set("Máma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        assertEquals(0, db.transcriptDao().claimForAuto(id))
        assertEquals(emptyList<Long>(), db.transcriptDao().findMissing())
        assertEquals(0, db.summaryDao().observeMissingCount().first())
        assertEquals(0, db.backupDao().queue(id))
        assertEquals(0, db.backupDao().queueAll(StepStatus.NONE))
        assertEquals(0, db.backupDao().observeCounts().first().total)
    }

    /** Rodiče mají společnou pevnou linku; pravidlo jednoho nesmí zrušit pravidlo druhého. */
    @Test
    fun sharedNumberKeepsBothRules() = runTest {
        val id = call("222333444")
        rules.set("Máma", listOf("222333444", "777111222"), PrivacyRule.NO_RECORD)
        rules.set("Táta", listOf("222333444"), PrivacyRule.LOCAL_ONLY)
        assertEquals(PrivacyRule.NO_RECORD, rules.ruleFor("222333444", "Táta"))
        rules.set("Táta", listOf("222333444"), null)
        assertEquals(PrivacyRule.NO_RECORD, rules.ruleFor("222333444", null))
        assertTrue(calls.getById(id)!!.localOnly)
    }

    /** Do hovoru s Kolegou se ohlásila Maminka: pravidlo se na něj vztahuje, i když je vedený pod jiným jménem. */
    @Test
    fun ruleCoversCallsWhereThePersonOnlyJoined() = runTest {
        val id = call(null, "Kolega", transcript = StepStatus.QUEUED)
        calls.update(calls.getById(id)!!.copy(otherCallers = "Maminka"))
        rules.set("Maminka", listOf("777"), PrivacyRule.LOCAL_ONLY)
        assertTrue(calls.getById(id)!!.localOnly)
        rules.set("Kolega", listOf("888"), PrivacyRule.LOCAL_ONLY)
        rules.set("Kolega", listOf("888"), null)
        assertTrue("Maminka má pravidlo dál", calls.getById(id)!!.localOnly)
        rules.set("Maminka", listOf("777"), null)
        assertFalse(calls.getById(id)!!.localOnly)
        calls.update(calls.getById(id)!!.copy(otherCallers = "+420777111222"))
        rules.set("Máma", listOf("777 111 222"), PrivacyRule.LOCAL_ONLY)
        assertTrue("číslo bez jména", calls.getById(id)!!.localOnly)
        rules.set("Máma", emptyList(), null)
        // Kdo se ohlásil, se neví: dokud nějaké pravidlo je, hovor zůstává v telefonu.
        calls.update(calls.getById(id)!!.copy(otherCallers = "", localOnly = true))
        rules.set("Eva", listOf("999"), PrivacyRule.LOCAL_ONLY)
        rules.set("Kolega", listOf("888"), null)
        assertTrue(calls.getById(id)!!.localOnly)
    }

    /** Jméno souboru v záloze neobsahuje znaky, které vadí ve Windows. */
    @Test
    fun nameFromBackupFileIsRecognized() = runTest {
        rules.set("Novák / práce", listOf("777"), PrivacyRule.LOCAL_ONLY)
        assertEquals(PrivacyRule.LOCAL_ONLY, rules.ruleFor(null, "Novák - práce"))
    }

    @Test
    fun existsQueriesAndBatchedUpdatesHandleManyCalls() = runTest {
        assertFalse(rules.any())
        assertFalse(rules.anyoneUnrecorded())
        val ids = List(550) { call("+420777111222", "Máma", transcript = StepStatus.QUEUED) }
        rules.set("Máma", listOf("777111222"), PrivacyRule.LOCAL_ONLY)
        assertTrue(rules.any())
        assertFalse(rules.anyoneUnrecorded())
        assertTrue(calls.getById(ids.first())!!.localOnly)
        assertTrue(calls.getById(ids.last())!!.localOnly)
        rules.set("Máma", listOf("777111222"), PrivacyRule.NO_RECORD)
        assertTrue(rules.anyoneUnrecorded())
        rules.set("Máma", listOf("777111222"), null)
        assertFalse(rules.any())
        assertFalse(calls.getById(ids.first())!!.localOnly)
        assertFalse(calls.getById(ids.last())!!.localOnly)
    }
}
