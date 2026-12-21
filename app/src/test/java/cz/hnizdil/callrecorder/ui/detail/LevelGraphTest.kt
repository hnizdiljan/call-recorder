package cz.hnizdil.callrecorder.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Test

class LevelGraphTest {
    @Test
    fun exactOneToOneWhenBucketsMatchSize() {
        val levels = listOf(-60, -40, -15, -80, -25)
        val peaks = List(levels.size) { bucketPeakDb(levels, it, levels.size) }
        assertEquals(levels, peaks)
    }

    @Test
    fun downsamplingPicksLoudestSampleInEachBucket() {
        val levels = List(3_600) { -70 }.toMutableList()
        levels[10] = -12
        levels[3_599] = -5
        val buckets = 180
        val peaks = List(buckets) { bucketPeakDb(levels, it, buckets) }
        assertEquals(-12, peaks.first())
        assertEquals(-5, peaks.last())
        assertEquals(-70, peaks[buckets / 2])
    }

    @Test
    fun unevenBucketDivisionCoversAllSamplesWithoutOutOfBounds() {
        val levels = listOf(-80, -50, -20, -60, -10)
        // 5 hodnot do 3 úseků: [0], [1, 2], [3, 4]
        assertEquals(listOf(-80, -20, -10), List(3) { bucketPeakDb(levels, it, 3) })
        assertEquals(-10, bucketPeakDb(levels, 0, 1))
        assertEquals(-42, bucketPeakDb(listOf(-42), 0, 1))
    }
}
