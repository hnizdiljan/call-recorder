package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Hotové úseky přepisu, aby přerušený přepis navázal. Každá nahrávka, model, jazyk a slovníček (když ho model využije) mají vlastní průběh. */
class SpeechCheckpoints(root: File, model: LocalModel, speech: String, vocabulary: List<String>, audio: File) {
    private val dir = File(
        root,
        MessageDigest.getInstance("SHA-256").digest(
            "v4|${model.files.first().sha256}|$speech|${if (model.family == ModelFamily.PARAKEET) vocabulary else emptyList()}|${audio.absolutePath}|${audio.length()}|${audio.lastModified()}".toByteArray(),
        ).toHexString(),
    )

    private fun file(chunk: Chunk) = File(dir, "${chunk.start}-${chunk.end}")

    fun read(chunk: Chunk): List<TranscribedPhrase>? = try {
        file(chunk).takeIf { it.isFile }?.let { Json.decodeFromString<List<TranscribedPhrase>>(it.readText()) }
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

    /** Nedostatek místa pro průběžnou kopii nesmí zrušit hotový přepis. */
    fun save(chunk: Chunk, phrases: List<TranscribedPhrase>) {
        val temp = File(dir, "${chunk.start}-${chunk.end}.tmp")
        try {
            dir.mkdirs()
            temp.writeText(Json.encodeToString(phrases))
            temp.renameTo(file(chunk))
        } catch (_: IOException) {
            temp.delete()
        }
    }
}
