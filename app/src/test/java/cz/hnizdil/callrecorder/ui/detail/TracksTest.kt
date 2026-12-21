package cz.hnizdil.callrecorder.ui.detail

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import cz.hnizdil.callrecorder.recording.ChannelLevels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TracksTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Hlasitost kanálů po 100 ms tak, jak je uložená vedle nahrávky. */
    private fun levels(vararg channels: List<Int>): ChannelLevels {
        val file = File(tmp.root, "a.lev")
        file.writeBytes(byteArrayOf(channels.size.toByte()) + channels[0].indices.flatMap { i -> channels.map { it[i].toByte() } })
        return ChannelLevels.read(file)!!
    }

    private fun speech(blocks: Int) = List(blocks) { -20 }
    private fun silence(blocks: Int) = List(blocks) { -70 }

    /** První sekundu mluvím já, druhou druhá strana. */
    private val direct get() = levels(speech(10) + silence(10), silence(10) + speech(10))

    @Test
    fun directRecordingHasTrackForEachSide() {
        val tracks = tracks(direct, emptyList(), direct = true)!!
        assertEquals(300, tracks.barMs)
        val (me, other) = tracks.lanes
        assertEquals(7, me.size)
        assertTrue("mluvím", me[0] > 0.8f && other[0] == 0f)
        assertTrue("mluví druhá strana", other[6] > 0.8f && me[6] == 0f)
    }

    /** Tichý hlas má být ve své stopě stejně dobře vidět jako hlasitý. */
    @Test
    fun quietSideIsDrawnByItsOwnLoudness() {
        val tracks = tracks(levels(speech(20), List(10) { -45 } + silence(10)), emptyList(), direct = true)!!
        assertEquals(tracks.lanes[0][0], tracks.lanes[1][0], 0.01f)
    }

    /** Dva mikrofony telefonu nejsou dva lidé. */
    @Test
    fun microphonesShareOneTrack() {
        val tracks = tracks(direct, emptyList(), direct = false)!!
        assertEquals(1, tracks.lanes.size)
        assertTrue(tracks.lanes[0][0] > 0.8f && tracks.lanes[0][6] > 0.8f)
    }

    @Test
    fun olderRecordingUsesLoudnessBySeconds() {
        val tracks = tracks(null, listOf(-20, -80, -20), direct = true)!!
        assertEquals(1_000, tracks.barMs)
        assertEquals(listOf(true, false, true), tracks.lanes.single().map { it > 0.8f })
        assertNull("není z čeho kreslit", tracks(null, emptyList(), direct = true))
    }

    @Test
    fun speakingTimesComeFromLoudness() {
        assertEquals(listOf(SpeechSegment(0, 1_000, true), SpeechSegment(1_000, 1_000, false)), speakingTimes(direct))
        assertEquals("mikrofony neříkají, kdo mluví", emptyList<SpeechSegment>(), speakingTimes(levels(speech(20))))
    }

    /** Krátká pauza větu nerozdělí, ojedinělé lupnutí není řeč. */
    @Test
    fun speakingTimesSkipClicksAndShortPauses() {
        val me = speech(8) + silence(3) + speech(8) + silence(20) + speech(1) + silence(20)
        assertEquals(listOf(SpeechSegment(0, 1_900, true)), speakingTimes(levels(me, silence(me.size))))
    }

    /**
     * Přímý záznam: věty přepisu každé strany bývají dlouhé přes celé pasáže, kdy mluví druhá, a proužek by
     * ukázal dvě souvislé čáry. Kdo kdy mluví, ukáže hlasitost stran; věty jen tam, kde hlasitost chybí.
     */
    @Test
    fun directCallLinesComeFromLoudnessNotPhrases() = runBlocking {
        val wholeCall = listOf(SpeechSegment(0, 2_000, true), SpeechSegment(0, 2_000, false))
        fun call(mode: MicMode) = CallEntity(
            id = 1, startedAt = 0, audioPath = "/a.m4a", micMode = mode, status = CallStatus.RECORDED,
            audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
        )
        fun lines(mode: MicMode, levels: ChannelLevels?) =
            runBlocking { SpeechStrips({ call(mode) }, { levels }, { flowOf(wholeCall) }).of(1).first() }
        assertEquals(
            listOf(SpeechSegment(0, 1_000, isMe = true), SpeechSegment(1_000, 1_000, isMe = false)),
            lines(MicMode.DIRECT, direct),
        )
        assertEquals("hlasitost chybí", wholeCall, lines(MicMode.DIRECT, null))
        assertEquals("z mikrofonu se strany nepoznají", wholeCall, lines(MicMode.DEFAULT, direct))
    }

    /** Proužek přímého záznamu se po nahrání nemění: při rolování seznamem se hlasitost nečte znovu. */
    @Test
    fun directStripIsComputedOnce() = runBlocking {
        var reads = 0
        val call = CallEntity(
            id = 1, startedAt = 0, audioPath = "/a.m4a", micMode = MicMode.DIRECT, status = CallStatus.RECORDED,
            audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
        )
        val strips = SpeechStrips({ call }, { reads++; direct }, { flowOf(emptyList<SpeechSegment>()) })
        val first = strips.of(1).first()
        assertEquals(first, strips.of(1).first())
        assertEquals(1, reads)
    }
}
