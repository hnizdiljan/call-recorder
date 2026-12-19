package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.recording.ChannelLevels
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeakerSidesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun phrase(speaker: Int?, startMs: Long, durationMs: Long = 1_000) = TranscribedPhrase(speaker, startMs, durationMs, "x")

    /** Hlasitosti po sekundách; každá položka je dB pro jednotlivé kanály. */
    private fun levels(vararg seconds: List<Int>): ChannelLevels {
        val channels = seconds.first().size
        val bytes = byteArrayOf(channels.toByte()) +
            seconds.flatMap { s -> List(10) { s }.flatten() }.map { it.toByte() }.toByteArray()
        return ChannelLevels.read(tmp.newFile().apply { writeBytes(bytes) })!!
    }

    private fun mine(phrases: List<TranscribedPhrase>, levels: ChannelLevels?, direction: CallDirection = CallDirection.OUTGOING) =
        SpeakerSides.mySpeakers(phrases, levels, direction)

    /** Hodnoty naměřené na Pixelu: uživatel +4, druhá strana −2 dB. */
    @Test
    fun stereo_userIsStrongerInFirstChannel() {
        val levels = levels(listOf(-40, -38), listOf(-36, -40))
        assertEquals(setOf(1), mine(listOf(phrase(0, 0), phrase(1, 1_000)), levels))
        assertEquals(setOf(0), mine(listOf(phrase(1, 0), phrase(0, 1_000)), levels, CallDirection.INCOMING))
    }

    /** U dlouhých hovorů Azure občas přidá třetího mluvčího; nesmí prohodit ty hlavní. */
    @Test
    fun extraSpeakerDoesNotShiftTheBoundary() {
        val levels = levels(listOf(-40, -38), listOf(-36, -40), listOf(-60, -45), listOf(-36, -41))
        val phrases = listOf(phrase(0, 0), phrase(1, 1_000), phrase(2, 2_000, 200), phrase(3, 3_000, 300))
        assertEquals(setOf(1, 3), mine(phrases, levels))
    }

    @Test
    fun stereo_singleSpeakerIsJudgedByHimself() {
        assertEquals(setOf(0), mine(listOf(phrase(0, 0)), levels(listOf(-36, -40))))
        assertEquals(emptySet<Int?>(), mine(listOf(phrase(0, 0)), levels(listOf(-40, -38)), CallDirection.INCOMING))
    }

    @Test
    fun mono_userIsLouder() {
        val levels = levels(listOf(-59), listOf(-50))
        assertEquals(setOf(1), mine(listOf(phrase(0, 0), phrase(1, 1_000)), levels))
    }

    /** Bez jasného rozdílu: kdo hovor přijal, promluví první. */
    @Test
    fun unclearLevelsFallBackToDirection() {
        val phrases = listOf(phrase(5, 1_000), phrase(3, 0))
        for (levels in listOf(null, levels(listOf(-40, -40), listOf(-40, -40)), levels(listOf(-50), listOf(-51)))) {
            assertEquals(setOf(5), mine(phrases, levels, CallDirection.OUTGOING))
            assertEquals(setOf(3), mine(phrases, levels, CallDirection.INCOMING))
            assertEquals(setOf(5), mine(phrases, levels, CallDirection.UNKNOWN))
        }
    }

    @Test
    fun missingSpeakerNumberIsHandledAsSpeaker() =
        assertEquals(setOf(null), mine(listOf(phrase(null, 0)), levels(listOf(-36, -40))))

    @Test
    fun noPhrases() = assertEquals(emptySet<Int?>(), mine(emptyList(), null))

    /** Ve sluchátkách nebo autě je v nahrávce jen uživatel, ať říkají hlasitosti a směr cokoli. */
    @Test
    fun headset_onlyVoiceIsTheUser() {
        val one = listOf(phrase(0, 0))
        assertEquals(setOf(0), SpeakerSides.mySpeakers(one, levels(listOf(-40, -40)), CallDirection.OUTGOING, headset = true))
        val two = listOf(phrase(0, 0), phrase(1, 1_000))
        assertEquals(setOf(1), SpeakerSides.mySpeakers(two, null, CallDirection.OUTGOING, headset = true))
        assertEquals(setOf(null), SpeakerSides.mySpeakers(listOf(phrase(null, 0)), null, CallDirection.OUTGOING, headset = true))
    }

    /** U přímého záznamu rozhoduje kanál každé věty, i kdyby rozpoznávání mluvčí spletlo. */
    @Test
    fun directRecordingDecidesByChannel() {
        val stereo = levels(listOf(-20, -60), listOf(-60, -20))
        assertEquals(true, SpeakerSides.isMineByChannel(phrase(0, 0), stereo))
        assertEquals(false, SpeakerSides.isMineByChannel(phrase(0, 1_000), stereo))
        assertEquals(null, SpeakerSides.isMineByChannel(phrase(0, 0), null))
    }
}
