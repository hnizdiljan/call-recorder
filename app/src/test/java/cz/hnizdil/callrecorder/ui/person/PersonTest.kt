package cz.hnizdil.callrecorder.ui.person

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.ContactRule
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PersonTest {
    private fun call(id: Long, number: String?, name: String? = null, seconds: Int = 60) = CallEntity(
        id = id, startedAt = id * 1_000, durationSec = seconds, phoneNumber = number, contactName = name, status = CallStatus.RECORDED,
        audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
    )
    private fun task(callId: Long) = OpenTask(TaskEntity(callId, callId, "Úkol $callId", TaskOwner.ME, null), null, null, 0, null)
    private val calls = listOf(
        call(1, "+420777123456", "Jan"), call(2, "777123456"), call(3, "+420111", "Jan", 3_600), call(4, "+420999999999", "Petr"), call(5, null), call(6, null),
    )
    private fun person(anchor: Long, rules: List<ContactRule> = emptyList()) = person(
        calls.single { it.id == anchor }, calls, listOf(SummaryEntity(1, "Nabídka", "Shrnutí.", emptyList()), SummaryEntity(4, "Jiné", "", emptyList())),
        listOf(task(1), task(4)), rules, LocalDate.of(2026, 12, 19), ZoneId.of("UTC"),
    )

    /** Spojí se stejné číslo s předvolbou i bez ní a další číslo téhož kontaktu. */
    @Test
    fun callsOfOnePersonAreTogether() = with(person(1)!!) {
        assertEquals("Jan", who)
        assertEquals("3 hovory, celkem 1 h 2 min", totals)
        assertEquals(listOf(3L, 2L, 1L), sections.flatMap { it.items }.map { it.id })
        assertEquals(listOf("Hovor bez shrnutí", "Hovor bez shrnutí", "Nabídka"), sections.flatMap { it.items }.map { it.title })
        assertEquals("Nabídka", last!!.second.title)
        assertEquals(listOf("Úkol 1"), tasks.map { it.task.text })
        assertNull(rule)
    }

    /** Skrytá čísla nejsou jeden člověk. */
    @Test
    fun hiddenNumbersAreNotOnePerson() = with(person(5)!!) {
        assertEquals("1 hovor, celkem 1 min", totals)
        assertFalse(canHaveRule)
    }

    @Test
    fun ruleOfThePersonIsShown() {
        assertEquals(PrivacyRule.LOCAL_ONLY, person(1, listOf(ContactRule(name = "Doma", numbers = listOf("777 123 456"), rule = PrivacyRule.LOCAL_ONLY)))!!.rule)
        assertEquals("Doma", person(1, listOf(ContactRule(name = "Doma", numbers = listOf("777 123 456"), rule = PrivacyRule.LOCAL_ONLY))).ruleOf)
        assertNull("vlastní pravidlo", person(1, listOf(ContactRule(name = "Jan", numbers = emptyList(), rule = PrivacyRule.LOCAL_ONLY))).ruleOf)
    }
}
