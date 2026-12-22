package cz.hnizdil.callrecorder.data

import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CallStorageTest {
    /** Rozpracovaný text je druhá čitelná kopie hovoru; po uložení a po smazání hovoru nesmí zůstat. */
    @Test fun progressIsForgotten() {
        val progress = tmp.newFolder("ai-progress")
        val storage = CallStorage(tmp.root, progress)
        File(progress, "7/transcript/x").apply { parentFile!!.mkdirs(); writeText("text") }
        File(progress, "7/summary/y").apply { parentFile!!.mkdirs(); writeText("text") }
        assertEquals(listOf(7L), storage.callsInProgress())
        storage.forgetProgress(7, "transcript")
        assertEquals(listOf("summary"), File(progress, "7").list()!!.toList())
        storage.forgetProgress(7, "summary")
        assertEquals(emptyList<Long>(), storage.callsInProgress())
    }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun newWavFileInRoot() {
        val root = File(tmp.root, "recordings")
        val file = CallStorage(root).newWavFile(0L)
        assertTrue(file.name.endsWith(".wav"))
        assertTrue(file.name.startsWith("call_"))
        assertEquals(root, file.parentFile)
        assertTrue(root.isDirectory)
    }

    @Test
    fun m4aForKeepsName() {
        assertEquals("call_a.m4a", CallStorage(tmp.root).m4aFor(File("x/call_a.wav")).name)
    }

    /** Během zpracování zná řádek jen WAV, odvozené soubory ale už mohou existovat. */
    @Test
    fun deleteFilesRemovesOutputsOfUnfinishedCall() {
        val wav = tmp.newFile("b.wav"); tmp.newFile("b.m4a"); tmp.newFile("b.flac"); tmp.newFile("b.lev"); tmp.newFile("c.m4a")
        CallStorage(tmp.root).deleteFiles(
            CallEntity(
                startedAt = 0, wavPath = wav.path,
                audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.FINALIZING,
            ),
        )
        assertEquals(listOf("c.m4a"), tmp.root.list()!!.toList())
    }

    @Test
    fun deleteFilesRemovesBothAndToleratesMissing() {
        val wav = tmp.newFile("a.wav"); val m4a = tmp.newFile("a.m4a"); val flac = tmp.newFile("a.flac")
        val lev = tmp.newFile("a.lev")
        val call = CallEntity(
            startedAt = 0, wavPath = wav.path, audioPath = m4a.path, originalPath = flac.path,
            audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
        )
        val storage = CallStorage(tmp.root)
        storage.deleteFiles(call)
        assertFalse(wav.exists()); assertFalse(m4a.exists()); assertFalse(flac.exists()); assertFalse(lev.exists())
        storage.deleteFiles(call)
    }

    @Test
    fun deleteFilesRemovesDirectAndSideOutputsWithOverlappingPaths() {
        val wav = tmp.newFile("d.wav"); val m4a = tmp.newFile("d.m4a"); val flac = tmp.newFile("d.flac")
        val direct = tmp.newFile("d.direct"); val me = tmp.newFile("d.me.m4a"); val other = tmp.newFile("d.other.m4a")
        val lev = tmp.newFile("d.lev")
        CallStorage(tmp.root).deleteFiles(
            CallEntity(
                startedAt = 0, wavPath = wav.path, audioPath = m4a.path, originalPath = flac.path,
                audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
            ),
        )
        listOf(wav, m4a, flac, direct, me, other, lev).forEach { assertFalse(it.name, it.exists()) }
    }
}
