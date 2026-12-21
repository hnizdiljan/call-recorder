package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.recording.ChannelLevels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class SideTranscriptsTest {
    private fun phrase(text: String, startMs: Long, durationMs: Long = 1_000) = TranscribedPhrase(5, startMs, durationMs, text)
    /** Sekunda po sekundě hlasitost uživatele a druhé strany. */
    private fun levels(vararg seconds: Pair<Int, Int>): ChannelLevels {
        val file = File.createTempFile("levels", ".lev")
        file.writeBytes(byteArrayOf(2) + seconds.flatMap { (me, other) -> List(10) { listOf(me.toByte(), other.toByte()) }.flatten() })
        return ChannelLevels.read(file)!!.also { file.delete() }
    }
    private fun merged(mine: List<TranscribedPhrase>, others: List<TranscribedPhrase>, levels: ChannelLevels? = null) =
        SideTranscripts.merge(mine, others, levels).map { it.speaker to it.text }

    @Test
    fun conversationIsOrderedByTimeEvenWhenBothTalk() = assertEquals(
        listOf(1 to "Dobrý den, volám kvůli nabídce.", 0 to "Jo.", 0 to "Poslouchám.", 1 to "Takže."),
        merged(listOf(phrase("Jo.", 1_500, 300), phrase("Poslouchám.", 4_000)), listOf(phrase("Dobrý den, volám kvůli nabídce.", 0, 3_000), phrase("Takže.", 5_000))),
    )

    @Test
    fun wordsMadeUpInSilenceAreDropped() = assertEquals(
        listOf(0 to "Haló?"),
        merged(listOf(phrase("Haló?", 0)), listOf(phrase("Titulky vytvořil někdo.", 0), phrase("Děkuji.", 1_000)), levels(-30 to -90, -88 to -90, -88 to -90)),
    )

    /** Ozvěna druhé strany v mikrofonu uživatele je slabší než jeho vlastní hlas. */
    @Test
    fun echoBelongsToWhoSaidIt() {
        val echo = listOf(phrase("Pošlu to zítra ráno.", 1_000))
        val recording = levels(-30 to -88, -45 to -14, -88 to -14)
        assertEquals(
            listOf(0 to "Kdy to pošlete?", 1 to "Pošlu to zítra ráno."),
            merged(listOf(phrase("Kdy to pošlete?", 0)) + echo, echo, recording),
        )
        assertEquals(
            "ozvěna slyšená o slovo jinak", listOf(1 to "Pošlu to zítra ráno."),
            merged(listOf(phrase("Pošlu to zítra rána.", 1_000)), echo, recording),
        )
        assertEquals("krátký souhlas mohou říct oba", 2, merged(listOf(phrase("Jo, jasně.", 0)), listOf(phrase("Jo, jasně.", 0))).size)
    }

    @Test
    fun wordWithoutLengthIsKept() = assertEquals(listOf(0 to "Jo."), merged(listOf(phrase("Jo.", 0, 0)), emptyList(), levels(-30 to -90, -88 to -90)))

    /**
     * Každá strana přepsaná zvlášť: služba vrátí celou stranu jako jednu dlouhou „větu“, protože pauzy,
     * kdy mluví druhý, v ní nepozná. Věty se rozloží podle toho, kdy kdo opravdu mluvil, a rozhovor se střídá.
     */
    @Test
    fun longSidesAreInterleavedBySpeech() {
        val quiet = -90 to -90
        val recording = levels(-20 to -90, -20 to -90, -90 to -20, -90 to -20, -20 to -90, -20 to -90, -90 to -20, -90 to -20, quiet, quiet, quiet, quiet, quiet, quiet)
        val out = SideTranscripts.merge(
            listOf(phrase("Ahoj, jak se máš? Já dobře, díky.", 0, 14_000)),
            listOf(phrase("Dobře, a ty? To jsem ráda.", 0, 14_000)),
            recording,
        )
        assertEquals(
            listOf(0 to "Ahoj, jak se máš?", 1 to "Dobře, a ty?", 0 to "Já dobře, díky.", 1 to "To jsem ráda."),
            out.map { it.speaker to it.text },
        )
        // Odhad podle délky textu: na desetiny sekundy přesně být nemusí, jen v úseku, kdy strana mluví.
        listOf(0L, 2_000L, 4_000L, 6_000L).zip(out) { expected, it -> assertEquals(it.text, expected.toDouble(), it.startMs.toDouble(), 300.0) }
    }

    @Test
    fun longPhraseWithoutSpeechStaysWhole() {
        val long = phrase("Jedna. Dvě.", 0, 20_000)
        assertEquals(listOf(long), LongPhrases.bySpeech(long, emptyList()))
        assertEquals(listOf(long), LongPhrases.bySpeech(long, listOf(0L..500L)))
    }

    @Test
    fun unsortedAndLongOverlappingPhrasesDeduplicateEchoesCorrectly() {
        val recording = levels(
            -88 to -88, // 0s: ticho kvůli p10
            -25 to -30, // 1s: uživatel mluví, na druhé straně ozvěna
            -25 to -30, // 2s: uživatel pokračuje
            -40 to -14, // 3s: mluví druhá strana, u uživatele ozvěna
            -25 to -14, // 4s: oba mluví rozdílné věci
            -25 to -14, // 5s
        )
        val mine = listOf(
            phrase("Potvrzuji zítřejší termín.", 3_000, 1_000), // ozvěna druhé strany
            phrase("Mám dotaz ohledně faktury.", 1_000, 1_500), // skutečná věta uživatele
            phrase("Rozumím.", 4_500, 500),
        )
        val others = listOf(
            phrase("Potvrzuji zítřejší termín.", 3_000, 1_000), // skutečná věta druhé strany
            phrase("Dlouhé vysvětlení k celé situaci.", 1_000, 4_000), // překrývá všechny věty uživatele
            phrase("Mám dotaz ohledně faktury.", 1_200, 1_000), // ozvěna uživatele
        )
        assertEquals(
            listOf(
                0 to "Mám dotaz ohledně faktury.",
                1 to "Dlouhé vysvětlení k celé situaci.",
                1 to "Potvrzuji zítřejší termín.",
                0 to "Rozumím.",
            ),
            merged(mine, others, recording),
        )
    }
}
