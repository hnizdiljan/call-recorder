package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Paměť telefonu v bajtech: [free] ještě volná pro všechny, [own] obsazená touto aplikací. */
data class PhoneMemory(val free: Long, val own: Long) {
    /**
     * Projde, když se má práce s modelem začít; jinak se odloží na později. Ostatním aplikacím má zbýt [keepFree].
     * Parakeet ani Gemma místo na celý model předem nepotřebují: systém při načítání odkládá nepoužívané aplikace
     * stranou a [whileMemoryLasts] je včas zastaví. U Whisperu to vyzkoušené není a marně by se načítal pořád dokola.
     */
    fun requireFor(model: LocalModel, keepFree: Long): PhoneMemory {
        val needed = if (model.family == ModelFamily.PARAKEET || model.family == ModelFamily.GEMMA) keepFree else model.ramBytes + keepFree
        if (free < needed) throw ServiceException.Temporary(tr("Při posledním pokusu bylo volné paměti {0}, {1} začne od {2}", gigabytes(free), model.name, gigabytes(needed)))
        return this
    }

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

private const val WATCH_MS = 500L

/**
 * Běží, dokud v telefonu zbývá aspoň [keepFree] paměti. Když jí zbývá málo, systém ukončuje ostatní aplikace na pozadí,
 * včetně těch, na kterých uživateli záleží (budík, zdravotní a další). Práce s modelem proto skončí dřív.
 */
internal suspend fun <T> whileMemoryLasts(
    memory: () -> PhoneMemory, keepFree: Long, onMemory: (PhoneMemory) -> Unit = {}, onLow: (ServiceException) -> Unit = {}, block: suspend () -> T,
): T = coroutineScope {
    val watch = launch {
        while (true) {
            val now = memory()
            onMemory(now)
            if (now.free < keepFree) {
                throw ServiceException.Temporary(tr("V telefonu docházela paměť (zbývalo {0}), zpracování se zastavilo", gigabytes(now.free))).also(onLow)
            }
            delay(WATCH_MS)
        }
    }
    block().also { watch.cancel() }
}

/** Průběh přepisu v telefonu pro obrazovku hovoru. Krajní hodnoty platí od prvního přepisu téhož hovoru. */
@Serializable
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
