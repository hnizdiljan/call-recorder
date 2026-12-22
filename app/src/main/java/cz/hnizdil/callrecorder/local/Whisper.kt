package cz.hnizdil.callrecorder.local

import androidx.annotation.Keep
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.SpokenWord
import java.io.File

/**
 * Whisper přes whisper.cpp (`src/main/cpp/bridge.cpp`). [czech] = CzechSpeech: učil se bez časů, celý úsek je jedna věta.
 * Ostatní modely vracejí časy vět.
 */
@Keep
class Whisper(model: File, private val autoLanguage: Boolean, private val czech: Boolean) : SpeechEngine {
    private external fun open(path: String): Long
    private external fun close(handle: Long): Long
    private external fun decode(handle: Long, pcm: FloatArray, samples: Int, autoLanguage: Boolean, czech: Boolean): Long

    private val heard = mutableListOf<SpokenWord>()
    private val handle: Long

    init {
        System.loadLibrary("callai")
        handle = open(model.path)
        if (handle == 0L) throw ServiceException.Rejected("Model se nepodařilo načíst. Smažte ho a stáhněte znovu.")
    }

    /** Volá nativní kód pro každou rozpoznanou větu; časy v ms od začátku úseku. */
    fun segment(start: Long, end: Long, bytes: ByteArray) {
        val text = bytes.decodeToString().trim()
        if (text.isNotEmpty()) heard += SpokenWord(start, maxOf(end, start + 1), text)
    }

    override fun transcribe(audio: FloatArray): Spoken {
        heard.clear()
        if (decode(handle, audio, audio.size, autoLanguage, czech) != 0L) throw ServiceException.Rejected("Model přepis nedokončil. Zkuste jiný model.")
        val text = heard.joinToString(" ") { it.text }
        return Spoken(text, sentences = if (czech) emptyList() else heard.toList())
    }

    override fun close() {
        close(handle)
    }
}
