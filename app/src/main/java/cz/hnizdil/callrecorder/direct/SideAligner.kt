package cz.hnizdil.callrecorder.direct

import kotlin.math.min

/**
 * Spojí dva samostatné proudy hovoru (moje strana, druhá strana) do jednoho dvoukanálového tak, aby na sebe
 * časově seděly. Telefon každý z nich pouští až ve chvíli, kdy má co, třeba při vyzvánění nic; chybějící zvuk se doplní tichem.
 */
class SideAligner(private val rate: Int) {
    private class Queue(capacity: Int) {
        private val data = ShortArray(capacity)
        private var head = 0
        var size = 0
            private set
        /** Došel zvuk; další vzorky se musí zařadit podle času, ne hned za poslední. */
        var starved = true

        fun add(samples: ShortArray, count: Int) {
            for (i in 0 until count) {
                if (size == data.size) drop(1)
                data[(head + size++) % data.size] = samples[i]
            }
        }
        fun take(): Short {
            if (size == 0) { starved = true; return 0 }
            return data[head].also { drop(1) }
        }
        fun drop(count: Int) { head = (head + count) % data.size; size -= count }
    }

    private val delay = rate * DELAY_MS / 1000
    private val sides = Array(2) { Queue(2 * rate) }
    private var written = 0L

    /** Přidá vzorky, které telefon dodal v čase [elapsedFrames] od začátku. */
    fun add(side: Int, samples: ShortArray, count: Int, elapsedFrames: Long) {
        val queue = sides[side]
        if (queue.starved) {
            val silence = (elapsedFrames - count - written - queue.size).coerceIn(0, rate.toLong()).toInt()
            queue.add(ShortArray(silence), silence)
            queue.starved = false
        }
        queue.add(samples, count)
    }

    /** Zapíše do [out] prokládané dvojice, které měly být hotové do [elapsedFrames] od začátku; vrací jejich počet. */
    fun take(elapsedFrames: Long, out: ShortArray): Int {
        val frames = min(elapsedFrames - delay - written, out.size / 2L).coerceAtLeast(0).toInt()
        for (f in 0 until frames) for (side in 0..1) out[2 * f + side] = sides[side].take()
        written += frames
        // Když se jeden proud opozdil a pak dohnal, přebytek by ho natrvalo posunul.
        for (queue in sides) if (queue.size > MAX_AHEAD * delay) queue.drop(queue.size - delay)
        return frames
    }

    private companion object {
        /** Zásoba proti nepravidelnému dodávání zvuku. */
        const val DELAY_MS = 300
        const val MAX_AHEAD = 3
    }
}
