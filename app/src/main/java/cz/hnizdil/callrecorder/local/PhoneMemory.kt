package cz.hnizdil.callrecorder.local

import java.io.File

/** Paměť telefonu v bajtech: [free] ještě volná pro všechny, [own] obsazená touto aplikací. */
data class PhoneMemory(val free: Long, val own: Long) {
    companion object {
        fun read() = PhoneMemory(
            free = kilobytes(File("/proc/meminfo").readLines(), "MemAvailable:"),
            own = kilobytes(File("/proc/self/status").readLines(), "VmRSS:"),
        )

        /** Hodnota řádku `Jméno:   1234 kB` v bajtech. */
        internal fun kilobytes(lines: List<String>, name: String): Long =
            lines.first { it.startsWith(name) }.filter(Char::isDigit).toLong() * 1024
    }
}

/** Průběh přepisu v telefonu pro obrazovku hovoru. Krajní hodnoty platí od prvního přepisu téhož hovoru. */
data class LocalRun(
    /** Nahrávka, která se přepisuje, bez přípony a strany hovoru. */
    val recording: String,
    val side: String?,
    /** Kolikátý úsek se přepisuje; 0 = model se teprve načítá. */
    val chunk: Int,
    val chunks: Int,
    val running: Boolean,
    val free: Long,
    val lowestFree: Long,
    /** O kolik paměti si aplikace řekla kvůli přepisu. */
    val used: Long,
    val mostUsed: Long,
)
