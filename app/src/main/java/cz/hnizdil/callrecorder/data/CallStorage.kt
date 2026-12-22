package cz.hnizdil.callrecorder.data

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Soubory nahrávek v soukromém úložišti aplikace. */
class CallStorage(
    private val root: File,
    /** Rozpracované přepisy a shrnutí v telefonu, složka podle hovoru. */
    private val progress: File? = null,
) {
    fun newWavFile(startedAt: Long): File {
        root.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(startedAt))
        var file = File(root, "call_$stamp.wav")
        var n = 1
        while (file.exists()) file = File(root, "call_${stamp}_${n++}.wav")
        return file
    }

    /** Nahrávka stažená ze zálohy; jméno je vždy stejné, aby opakovaná obnova nenechávala kopie. */
    fun restoredFile(startedAt: Long, extension: String): File {
        root.mkdirs()
        return File(root, "restored_$startedAt.$extension")
    }

    fun freeSpace(): Long {
        root.mkdirs()
        return root.usableSpace
    }

    fun m4aFor(wav: File): File = File(wav.parentFile, wav.nameWithoutExtension + ".m4a")

    fun flacFor(wav: File): File = File(wav.parentFile, wav.nameWithoutExtension + ".flac")

    /** Hlasitost mikrofonů vedle nahrávky. */
    fun levelsFor(audio: File): File = File(audio.parentFile, audio.nameWithoutExtension + ".lev")

    /** Strany přímého záznamu pro samostatný přepis: uživatel a druhá strana. */
    fun sidesFor(audio: File): List<File> = listOf("me", "other").map { File(audio.parentFile, "${audio.nameWithoutExtension}.$it.m4a") }

    /** Rozpracovaný přímý záznam vedle nahrávky z mikrofonu. */
    fun directFor(wav: File): File = File(wav.parentFile, wav.nameWithoutExtension + ".direct")

    fun wavFor(derived: File): File = File(derived.parentFile, derived.nameWithoutExtension + ".wav")

    /** Rozpracovaný text hovoru; po uložení výsledku by byl jen druhou čitelnou kopií. */
    fun forgetProgress(callId: Long, step: String? = null) {
        val dir = progress?.resolve("$callId") ?: return
        (if (step == null) dir else File(dir, step)).deleteRecursively()
        if (dir.list()?.isEmpty() == true) dir.delete()
    }

    /** Hovory, které mají rozpracovaný text. */
    fun callsInProgress(): List<Long> = progress?.list().orEmpty().mapNotNull(String::toLongOrNull)

    fun deleteFiles(call: CallEntity) {
        forgetProgress(call.id)
        val wav = call.wavPath?.let(::File)
        // Během zpracování zná řádek jen WAV, odvozené soubory ale už mohou existovat.
        val outputs = wav?.let { listOf(m4aFor(it), flacFor(it), directFor(it)) }.orEmpty()
        val files = (listOfNotNull(call.wavPath, call.audioPath, call.originalPath).map(::File) + outputs).distinctBy { it.path }
        (files + files.map(::levelsFor) + files.flatMap(::sidesFor)).distinctBy { it.path }.forEach { it.delete() }
    }
}

/** Typ zvukového souboru pro služby a sdílení. */
fun audioMimeType(file: File): String = when (file.extension) {
    "wav" -> "audio/wav"
    "flac" -> "audio/flac"
    else -> "audio/mp4"
}
