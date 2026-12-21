package cz.hnizdil.callrecorder.ui.detail

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.processing.SpeakerSides
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.settings.MicMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** Průběh hlasitosti k zobrazení: sloupce 0–1 po [barMs]. Dvě stopy = uživatel a druhá strana, jedna = kdo mluví, se neví. */
class Tracks(val barMs: Int, val lanes: List<FloatArray>)

private const val BAR_BLOCKS = 3
/** O kolik dB pod hlasitou řečí je už prázdno. */
private const val RANGE_DB = 30f
/** Stopa bez řeči se nesmí roztáhnout přes celou výšku. */
private const val MIN_LOUD_DB = -50
private const val MAX_PAUSE_MS = 500L
private const val MIN_SPEECH_MS = 300L

/** Jemná hlasitost [levels] chybí u starších a obnovených hovorů, tam stačí [seconds]. Null = není z čeho kreslit. */
fun tracks(levels: ChannelLevels?, seconds: List<Int>, direct: Boolean): Tracks? {
    if (levels == null) return if (seconds.isEmpty()) null else Tracks(1_000, listOf(bars(seconds)))
    val lanes = List(levels.channels) { levels.loudest(it, BAR_BLOCKS) }
    if (lanes[0].isEmpty()) return null
    // Dva mikrofony telefonu slyší totéž, stačí z nich ten hlasitější.
    val shown = if (direct) lanes else listOf(lanes[0].indices.map { i -> lanes.maxOf { it[i] } })
    return Tracks(BAR_BLOCKS * ChannelLevels.BLOCK_MS, shown.map(::bars))
}

/** Každá stopa má vlastní měřítko: druhá strana bývá o hodně hlasitější. */
private fun bars(db: List<Int>): FloatArray {
    val loud = db.sorted()[((db.size - 1) * 0.95).toInt()].coerceAtLeast(MIN_LOUD_DB)
    return FloatArray(db.size) { ((db[it] - loud + RANGE_DB) / RANGE_DB).coerceIn(0f, 1f) }
}

/** Kdo kdy mluví podle hlasitosti stran přímého záznamu; z mikrofonu se to nepozná. */
fun speakingTimes(levels: ChannelLevels): List<SpeechSegment> {
    if (levels.channels != 2) return emptyList()
    return (0..1).flatMap { side ->
        val threshold = SpeakerSides.speechThreshold(levels, side)
        val spoken = mutableListOf<LongRange>()
        levels.loudest(side, 1).forEachIndexed { i, db ->
            if (db <= threshold) return@forEachIndexed
            val start = i * ChannelLevels.BLOCK_MS.toLong()
            val end = start + ChannelLevels.BLOCK_MS
            val last = spoken.lastOrNull()
            if (last != null && start - last.last <= MAX_PAUSE_MS) spoken[spoken.lastIndex] = last.first..end else spoken += start..end
        }
        spoken.filter { it.last - it.first >= MIN_SPEECH_MS }.map { SpeechSegment(it.first, it.last - it.first, isMe = side == 0) }
    }.sortedBy { it.startMs }
}

/**
 * Kdo kdy mluvil, pro proužek hovoru. U přímého záznamu podle hlasitosti stran: každá strana se přepisuje
 * zvlášť a její věty bývají dlouhé přes celé pasáže, kdy mluví druhá – proužek by ukázal, že oba mluví pořád.
 * Jinak (a když hlasitost chybí) podle vět přepisu.
 *
 * Přímý záznam se po nahrání nemění, jeho proužek se proto z hlasitosti počítá jen jednou, ne pokaždé, když se
 * řádek při rolování znovu objeví. Pamatuje si posledních [KEPT] hovorů.
 */
class SpeechStrips(
    private val call: suspend (Long) -> CallEntity?,
    private val levels: (String) -> ChannelLevels?,
    private val phrases: (Long) -> Flow<List<SpeechSegment>>,
) {
    private val direct = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<Long, List<SpeechSegment>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<SpeechSegment>>) = size > KEPT
        },
    )

    fun of(callId: Long): Flow<List<SpeechSegment>> = flow {
        direct[callId]?.let { return@flow emit(it) }
        val strip = call(callId)?.takeIf { it.micMode == MicMode.DIRECT }?.audioPath?.let(levels)?.let(::speakingTimes).orEmpty()
        if (strip.isEmpty()) return@flow emitAll(phrases(callId))
        direct[callId] = strip
        emit(strip)
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val KEPT = 200
    }
}
