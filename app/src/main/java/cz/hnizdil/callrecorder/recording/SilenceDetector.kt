package cz.hnizdil.callrecorder.recording

object SilenceDetector {
    /** Šum mikrofonu má na Pixelu asi −72 dBFS; pod −80 je jen zvuk, který systém do nahrávky nepustil. */
    const val SILENT_DBFS = -80
    const val SILENT_RATIO = 0.8

    /** Prázdný záznam je tichý; jinak tichý, pokud aspoň 80 % sekund je pod −80 dBFS. */
    fun isMostlySilent(levels: List<Int>): Boolean {
        if (levels.isEmpty()) return true
        val silent = levels.count { it < SILENT_DBFS }
        return silent.toDouble() / levels.size >= SILENT_RATIO
    }
}
