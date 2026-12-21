package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Každá stopa, verze modelu a jazyk mají vlastní průběh. Nedokončený zápis se nikdy nečte. */
internal class SpeechCheckpoints(root: File, model: Model, auto: Boolean, audio: File) {
    private val dir = File(root, MessageDigest.getInstance("SHA-256").digest(
        "v1|${model.sha}|$auto|${audio.absolutePath}|${audio.length()}|${audio.lastModified()}".toByteArray(),
    ).toHexString())

    fun read(at: Long, length: Long): List<TranscribedPhrase>? {
        val file = File(dir, "$at-$length")
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val count = input.readInt()
                if (count !in 0..1024) return null
                List(count) { TranscribedPhrase(null, input.readLong(), input.readLong(), input.readUTF()) }
            }
        } catch (_: IOException) {
            null
        }
    }

    fun save(at: Long, length: Long, phrases: List<TranscribedPhrase>) {
        val temp = File(dir, "$at-$length.tmp")
        try {
            dir.mkdirs()
            DataOutputStream(temp.outputStream().buffered()).use { out ->
                out.writeInt(phrases.size)
                for (phrase in phrases) {
                    out.writeLong(phrase.startMs)
                    out.writeLong(phrase.durationMs)
                    out.writeUTF(phrase.text)
                }
            }
            temp.renameTo(File(dir, "$at-$length"))
        } catch (_: IOException) {
            // Nedostatek prostoru pro průběžnou kopii nesmí zrušit hotový přepis.
        } finally {
            temp.delete()
        }
    }
}
