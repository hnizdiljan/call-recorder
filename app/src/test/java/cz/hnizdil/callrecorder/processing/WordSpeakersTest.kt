package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.recording.ChannelLevels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordSpeakersTest {
    private val quiet = -80
    private val me = -20 to quiet
    private val other = quiet to -20
    private val both = -20 to -20

    /** Jedno slovo za půl sekundy; dvojice je hlasitost uživatele a druhé strany při něm. */
    private fun split(vararg words: Pair<String, Pair<Int, Int>>, voices: (ChannelLevels) -> Voices? = Voices::byTracks): List<Pair<Int?, String>> {
        val levels = levels(words.map { it.second })
        val spoken = words.mapIndexed { i, (text, _) -> SpokenWord(i * 500L, i * 500L + 400, text) }.filter { it.text.isNotEmpty() }
        return WordSpeakers.split(spoken, voices(levels)!!).map { it.speaker to it.text }
    }

    private fun levels(halfSeconds: List<Pair<Int, Int>>): ChannelLevels {
        val file = File.createTempFile("levels", ".lev")
        file.writeBytes(byteArrayOf(2) + halfSeconds.flatMap { (first, second) -> List(5) { listOf(first.toByte(), second.toByte()) }.flatten() })
        return ChannelLevels.read(file)!!.also { file.delete() }
    }

    /** U ucha slyší dolní mikrofon hlavně uživatele, horní sluchátko s druhou stranou (naměřeno na Samsungu S24). */
    @Test
    fun microphonesTellSpeakersApart() {
        val mine = -45 to -50
        val theirs = -64 to -51
        val silence = -82 to -80
        assertEquals(
            listOf(0 to "Jak se máš?", 1 to "Docela dobře, díky za optání.", 0 to "To rád slyším."),
            split(
                "Jak" to mine, "se" to mine, "máš?" to mine, "Docela" to theirs, "dobře," to theirs, "díky" to theirs, "za" to theirs, "optání." to theirs,
                "To" to mine, "rád" to mine, "slyším." to mine,
                "" to silence, "" to silence, "" to silence, voices = Voices::byMicrophones,
            ),
        )
    }

    /** Hlasitý odposlech slyší oba mikrofony skoro stejně; mluvčí se pak nemají hádat. */
    @Test
    fun similarMicrophonesDoNotGuessSpeakers() {
        val speech = List(60) { i -> (-45 - i % 3) to (-46 - i % 5) }
        assertNull(Voices.byMicrophones(levels(speech + List(20) { -82 to -80 })))
        assertNull("ticho", Voices.byMicrophones(levels(List(4) { -45 to -50 })))
    }

    @Test
    fun speakersAlternateBySentence() = assertEquals(
        listOf(0 to "Jak se máš?", 1 to "Dobře.", 0 to "To rád slyším."),
        split("Jak" to me, "se" to me, "máš?" to me, "Dobře." to other, "To" to me, "rád" to me, "slyším." to me),
    )

    /** Druhá strana přitaká do posledního slova; věta se kvůli tomu nesmí rozdělit. */
    @Test
    fun shortReplyDoesNotTakeEndOfSentence() = assertEquals(
        listOf(0 to "Jsem na posledním kroku.", 0 to "Funguje to."),
        split("Jsem" to me, "na" to me, "posledním" to me, "kroku." to other, "Funguje" to me, "to." to me),
    )

    /** Model někdy tečku mezi mluvčími vynechá; delší řeč druhé strany se pozná i tak. */
    @Test
    fun longerReplyIsRecognizedInsideSentence() = assertEquals(
        listOf(0 to "Podle značky", 1 to "ale určitě by mělo jít."),
        split("Podle" to me, "značky" to me, "ale" to other, "určitě" to other, "by" to other, "mělo" to other, "jít." to other),
    )

    @Test
    fun whenBothTalkSentenceStaysWithWhoStartedIt() = assertEquals(
        listOf(1 to "Pošlu to zítra."),
        split("Pošlu" to other, "to" to both, "zítra." to both),
    )

    @Test
    fun noWordsGiveNoPhrases() = assertEquals(emptyList<Pair<Int?, String>>(), split())
}
