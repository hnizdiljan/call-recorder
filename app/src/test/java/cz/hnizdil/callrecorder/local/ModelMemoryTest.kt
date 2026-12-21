package cz.hnizdil.callrecorder.local

import org.junit.Assert.*
import org.junit.Test

class ModelMemoryTest {
    private val memory = ModelMemory(6_000_000_000, 700_000_000, false)

    @Test fun stepsUseTheSameBudgetSequentially() {
        assertEquals(Model.WHISPER, memory.recommend(true) { true })
        assertEquals(Model.QWEN, memory.recommend(false) { true })
        assertEquals(Model.GEMMA, memory.copy(available = 11_000_000_000).recommend(false) { true })
    }

    @Test fun leavesSystemReserveWithoutOverridingManualSelection() {
        val tight = memory.copy(available = Model.QWEN.ramBytes)
        assertTrue(tight.canStart(Model.QWEN))
        assertEquals(Model.QWEN_SMALL, tight.recommend(false) { true })
        assertEquals(Model.QWEN_SMALL, memory.copy(threshold = 1_100_000_000).recommend(false) { true })
        assertNull(memory.copy(available = 900_000_000, threshold = 0).recommend(true) { true })
    }

    @Test fun avoidsUnusableModels() {
        assertEquals(Model.SMALL, memory.recommend(true) { it != Model.WHISPER })
        assertNull(memory.recommend(false) { false })
        val low = memory.copy(low = true)
        assertFalse(low.canStart(Model.BASE))
        assertNull(low.recommend(true) { true })
    }
}
