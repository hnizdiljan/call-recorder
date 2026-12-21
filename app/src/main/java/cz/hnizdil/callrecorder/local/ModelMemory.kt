package cz.hnizdil.callrecorder.local

import android.app.ActivityManager
import android.content.Context

/** Rezerva pro systém je součástí doporučení. Ruční výběr může využít i ji. */
internal data class ModelMemory(val available: Long, val threshold: Long, val low: Boolean) {
    val reserve = maxOf(threshold, 512_000_000L)
    fun canStart(model: Model) = !low && available >= model.ramBytes

    fun recommend(transcript: Boolean, fitsDisk: (Model) -> Boolean): Model? {
        if (low) return null
        // Modely v každé skupině jsou seřazené od nejmenšího po nejvýkonnější.
        return Model.entries.lastOrNull {
            it.offered && it.isTranscript == transcript && it.ramBytes <= available - reserve && fitsDisk(it)
        }
    }
}

internal fun Context.modelMemory(): ModelMemory {
    val info = ActivityManager.MemoryInfo()
    getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return ModelMemory(info.availMem, info.threshold, info.lowMemory)
}
