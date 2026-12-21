package cz.hnizdil.callrecorder.local

import org.junit.Assert.*
import org.junit.Test

class ModelMemoryTest {
    private val memory = ModelMemory(6_000_000_000, 700_000_000, false)

    @Test fun stepsUseTheSameBudgetSequentially() {
        assertEquals(Model.PARAKEET, memory.recommend(true) { true })
        assertEquals(Model.GEMMA, memory.recommend(false) { true })
        assertEquals(Model.GEMMA, memory.copy(available = 11_000_000_000).recommend(false) { true })
    }

    @Test fun leavesSystemReserveWithoutOverridingManualSelection() {
        val tight = memory.copy(available = Model.GEMMA.ramBytes)
        assertTrue(tight.canStart(Model.GEMMA))
        assertEquals(Model.GEMMA_E2B, tight.recommend(false) { true })
        assertEquals(Model.GEMMA_E2B, memory.copy(threshold = 2_100_000_000).recommend(false) { true })
        assertNull(memory.copy(available = 900_000_000, threshold = 0).recommend(true) { true })
    }

    @Test fun avoidsUnusableModels() {
        assertEquals(Model.CZECH, memory.recommend(true) { it != Model.PARAKEET })
        assertNull(memory.recommend(false) { false })
        val low = memory.copy(low = true)
        assertFalse(low.canStart(Model.BASE))
        assertNull(low.recommend(true) { true })
    }
}
