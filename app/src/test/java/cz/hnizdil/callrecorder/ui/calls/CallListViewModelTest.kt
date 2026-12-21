package cz.hnizdil.callrecorder.ui.calls

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.settings.Problem
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.ui.who
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallListViewModelTest {
    private val zone = ZoneId.of("Europe/Prague")
    private val today = LocalDate.of(2026, 12, 17)
    private fun at(day: LocalDate, hour: Int) = day.atTime(hour, 5).atZone(zone).toInstant().toEpochMilli()

    private fun call(
        startedAt: Long, name: String? = null, number: String? = null, duration: Int? = 65,
        status: CallStatus = CallStatus.RECORDED, silent: Boolean = false, error: String? = null,
    ) = CallEntity(
        startedAt = startedAt, contactName = name, phoneNumber = number, durationSec = duration,
        audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = status,
        silentWarning = silent, errorMessage = error,
    )

    @Test
    fun directTipWaitsForPhoneSetup() {
        val settings = AppSettings()
        assertTrue(showsDirectTip(settings, directUsed = false, problem = null, hasCalls = true))
        assertFalse("už ho používá", showsDirectTip(settings, directUsed = true, problem = null, hasCalls = true))
        assertFalse("nejdřív nastavit telefon", showsDirectTip(settings, false, Problem("x", SettingsPage.PHONE), hasCalls = true))
        assertTrue("přepis s tím nesouvisí", showsDirectTip(settings, false, Problem("x", SettingsPage.AZURE), hasCalls = true))
        assertFalse("ještě nevolal", showsDirectTip(settings, false, null, hasCalls = false))
        assertFalse("nechce ho vidět", showsDirectTip(settings.copy(directTip = false), false, null, hasCalls = true))
    }

    @Test
    fun filtersRespectSearchAndCountCallsWithOpenTasks() {
        val base = call(at(today, 9))
        val calls = listOf(base.copy(id = 1, favorite = true), base.copy(id = 2), base.copy(id = 3, favorite = true))
        fun select(filter: CallFilter) = buildCallList(calls, emptyMap(), mapOf(2L to 3, 3L to 1), setOf(1L, 2L), filter)
        assertEquals(1, select(CallFilter.ALL).taskCalls)
        assertEquals(2L, select(CallFilter.TASKS).sections.single().items.single().id)
        assertEquals(2, buildCallList(calls, emptyMap(), emptyMap(), setOf(1L, 2L), CallFilter.TASKS, false).sections.single().items.size)
        val favorite = select(CallFilter.FAVORITES)
        assertEquals(1L, favorite.sections.single().items.single().id)
        assertEquals(1, favorite.taskCalls)
    }

    @Test
    fun groupsByDay() {
        val sections = groupCalls(
            listOf(call(at(today, 14), "A"), call(at(today, 9), "B"), call(at(today.minusDays(1), 16), "C")),
            today, zone,
        )
        assertEquals(listOf("Dnes", "Včera"), sections.map { it.dayLabel })
        assertEquals(listOf(2, 1), sections.map { it.items.size })
        assertEquals("14:05", sections[0].items[0].time)
    }

    /** Přímý záznam ukáže, kdo kdy mluvil, i bez přepisu; nahrávka z mikrofonu jen s přepisem. */
    @Test
    fun directRecordingHasStripWithoutTranscript() {
        val recorded = call(at(today, 10), "A").copy(audioPath = "/a.m4a")
        fun strip(call: CallEntity) = groupCalls(listOf(call), today, zone).single().items.single().hasStrip
        assertTrue(strip(recorded.copy(micMode = MicMode.DIRECT)))
        assertFalse(strip(recorded))
        assertTrue(strip(recorded.copy(transcriptStatus = StepStatus.DONE)))
        assertFalse("bez nahrávky", strip(recorded.copy(micMode = MicMode.DIRECT, audioPath = null)))
    }

    @Test
    fun olderDayUsesDate() {
        val sections = groupCalls(listOf(call(at(LocalDate.of(2026, 3, 5), 10), "A")), today, zone)
        assertEquals("5. 3. 2026", sections.single().dayLabel)
    }

    @Test
    fun titleFallbacks() {
        val items = groupCalls(
            listOf(call(at(today, 10), "Jan"), call(at(today, 9), number = "+420777"), call(at(today, 8))),
            today, zone,
        ).single().items
        assertEquals(listOf("Jan", "+420777", "Skryté číslo"), items.map { it.title })
    }

    @Test
    fun durationFormats() {
        val items = groupCalls(
            listOf(call(at(today, 10), duration = 3725), call(at(today, 9), duration = 65), call(at(today, 8), duration = null)),
            today, zone,
        ).single().items
        assertEquals(listOf("1:02:05", "1:05", ""), items.map { it.duration })
    }

    @Test
    fun recordedWithErrorShowsWarning() {
        val item = groupCalls(listOf(call(at(today, 10), error = "Nahrávání se přerušilo: x")), today, zone).single().items.single()
        assertNull(item.statusLabel)
        assertEquals("Nahrávání se přerušilo: x", item.warning)
    }

    @Test
    fun statusAndWarnings() {
        val items = groupCalls(
            listOf(
                call(at(today, 10), status = CallStatus.FAILED, error = "Mikrofon se nepodařilo spustit"),
                call(at(today, 9), silent = true),
                call(at(today, 8), status = CallStatus.RECORDING),
                call(at(today, 7), status = CallStatus.FINALIZING),
                call(at(today, 6)),
            ),
            today, zone,
        ).single().items
        assertNull("co se stalo, říká varování", items[0].statusLabel)
        assertEquals("Mikrofon se nepodařilo spustit", items[0].warning)
        assertEquals("V nahrávce není zvuk", items[1].warning)
        assertEquals("Nahrává se", items[2].statusLabel)
        assertEquals("Zpracovává se", items[3].statusLabel)
        assertNull(items[4].statusLabel)
        assertNull(items[4].warning)
    }

    /** Opakování by soukromý hovor odeslalo; to se potvrzuje až v detailu. V telefonu se přepsat může hned. */
    @Test
    fun privateCallCannotBeRetriedFromTheList() {
        val failed = call(at(today, 10)).copy(localOnly = true, transcriptStatus = StepStatus.FAILED)
        val noSummary = failed.copy(transcriptStatus = StepStatus.DONE, summaryStatus = StepStatus.FAILED)
        fun canRetry(call: CallEntity, inPhone: Boolean) = groupCalls(listOf(call), today, zone, inPhone = inPhone).single().items.single().canRetry
        assertEquals(listOf(false, true), listOf(false, true).map { canRetry(failed, it) })
        assertEquals("shrnutí jde vždy do Azure", listOf(false, false), listOf(false, true).map { canRetry(noSummary, it) })
        assertEquals("souhlas s textem není souhlas se zvukem", false, canRetry(failed.copy(sendApproved = true), false))
        assertEquals(true, canRetry(noSummary.copy(sendApproved = true), false))
    }

    /** Hovor z první verze: příznak ticha má, ale zvuk v něm je. */
    @Test
    fun outdatedSilentFlagIsIgnored() {
        val old = call(at(today, 10), silent = true).copy(levelsCsv = "-68,-64,-72,-55,-70,-69")
        assertNull(groupCalls(listOf(old), today, zone).single().items.single().warning)
    }

    @Test
    fun recordingOnlyModeHidesTranscriptTrouble() {
        val failed = call(at(today, 10)).copy(transcriptStatus = StepStatus.FAILED)
        val broken = call(at(today, 9), status = CallStatus.FAILED)
        val items = groupCalls(listOf(failed, broken), today, zone, transcribes = false).single().items
        assertEquals(listOf(null, "Chyba"), items.map { it.statusLabel })
        assertEquals(listOf(false, true), items.map { it.failed })
    }

    @Test
    fun headsetCallShowsWarning() {
        val item = groupCalls(listOf(call(at(today, 10)).copy(headsetWarning = true)), today, zone).single().items.single()
        assertEquals("Hovor přes sluchátka, druhá strana v nahrávce nejspíš chybí", item.warning)
        val named = call(at(today, 10)).copy(headsetWarning = true, contactName = "Eva Malá")
        assertEquals("Hovor přes sluchátka, Eva Malá v nahrávce nejspíš chybí", groupCalls(listOf(named), today, zone).single().items.single().warning)
    }

    @Test
    fun transcriptStatusIsShown() {
        val labels = StepStatus.entries.associateWith { status ->
            groupCalls(listOf(call(at(today, 10)).copy(transcriptStatus = status)), today, zone).single().items.single().statusLabel
        }
        assertEquals(
            mapOf(
                StepStatus.NONE to null, StepStatus.QUEUED to "Čeká na přepis", StepStatus.RUNNING to "Přepisuje se",
                StepStatus.DONE to "Přepsáno", StepStatus.FAILED to "Přepis se nepodařil",
            ),
            labels,
        )
    }

    @Test
    fun summaryStatusAndTitleFollowTranscript() {
        val done = call(at(today, 10)).copy(id = 7, transcriptStatus = StepStatus.DONE)
        fun item(status: StepStatus, titles: Map<Long, String> = emptyMap()) =
            groupCalls(listOf(done.copy(summaryStatus = status)), today, zone, titles).single().items.single()
        assertEquals("Čeká na shrnutí", item(StepStatus.QUEUED).statusLabel)
        assertEquals("Shrnuje se", item(StepStatus.RUNNING).statusLabel)
        assertEquals("Shrnutí se nepodařilo", item(StepStatus.FAILED).statusLabel)
        assertEquals("nový přepis teprve běží", false, groupCalls(listOf(done.copy(transcriptStatus = StepStatus.RUNNING, summaryStatus = StepStatus.FAILED)), today, zone).single().items.single().failed)
        val finished = item(StepStatus.DONE, mapOf(7L to "Nabídka na servis"))
        assertNull(finished.statusLabel)
        assertEquals(listOf(true, false), listOf(item(StepStatus.FAILED).failed, finished.failed))
        assertEquals("Nabídka na servis", finished.summaryTitle)
    }

    @Test
    fun openTasksBelongToTheirCall() {
        val items = groupCalls(
            listOf(call(at(today, 10)).copy(id = 1), call(at(today, 9)).copy(id = 2)), today, zone, openTasks = mapOf(2L to 3),
        ).single().items
        assertEquals(listOf(0, 3), items.map { it.openTasks })
    }

    @Test
    fun retryIsOfferedOnlyWhenThereIsSomethingToRetry() {
        fun item(call: CallEntity) = groupCalls(listOf(call), today, zone).single().items.single()
        val failed = call(at(today, 10), status = CallStatus.FAILED)
        assertEquals(false, item(failed.copy(wavPath = null)).canRetry)
        assertEquals(true, item(failed.copy(wavPath = "a.wav")).canRetry)
        assertEquals(true, item(call(at(today, 10)).copy(transcriptStatus = StepStatus.FAILED)).canRetry)
        assertEquals(false, item(call(at(today, 10))).canRetry)
    }

    /** Skryté číslo je až to, které telefon po hovoru opravdu nezná. */
    @Test
    fun callInProgressIsNotHiddenNumber() {
        val base = call(at(today, 10))
        assertEquals("Probíhající hovor", base.copy(status = CallStatus.RECORDING).who)
        assertEquals("Právě ukončený hovor", base.copy(status = CallStatus.FINALIZING).who)
        assertEquals("Jan", base.copy(status = CallStatus.FINALIZING, contactName = "Jan").who)
        assertEquals("Skryté číslo", base.copy(status = CallStatus.FINALIZING, direction = CallDirection.INCOMING).who)
    }
}
