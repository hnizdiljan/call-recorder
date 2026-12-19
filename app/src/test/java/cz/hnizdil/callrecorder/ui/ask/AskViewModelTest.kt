package cz.hnizdil.callrecorder.ui.ask

import cz.hnizdil.callrecorder.processing.ArchiveAnswer
import cz.hnizdil.callrecorder.processing.ServiceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AskViewModelTest {
    private val sent = mutableListOf<Pair<String, List<Pair<String, String>>>>()
    private var answer: suspend () -> ArchiveAnswer = { ArchiveAnswer("Ano.", emptyList()) }
    private val vm = AskViewModel { question, previous -> sent += question to previous; answer() }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun nextQuestionKnowsThePreviousAnswer() {
        assertTrue(vm.ask(" Volal Jan? "))
        vm.ask("A kdy?")
        assertEquals(listOf("Volal Jan?" to emptyList(), "A kdy?" to listOf("Volal Jan?" to "Ano.")), sent)
    }

    @Test
    fun waitsForTheAnswer() {
        val later = CompletableDeferred<ArchiveAnswer>()
        answer = { later.await() }
        vm.ask("První")
        assertFalse(vm.ask("Druhá"))
        assertFalse(vm.ask("  "))
        later.complete(ArchiveAnswer("Hotovo.", emptyList()))
        assertEquals("Hotovo.", vm.exchanges.value.single().answer!!.text)
    }

    @Test
    fun failedQuestionCanBeRepeated() {
        answer = { throw ServiceException.Temporary("Azure teď neodpovídá (503)") }
        vm.ask("Kdy?")
        assertEquals("Azure teď neodpovídá (503)", vm.exchanges.value.single().error)
        answer = { error("obsah hovoru") }
        vm.ask("Kdy?")
        assertEquals("Odpověď se nepodařila (IllegalStateException)", vm.exchanges.value.single().error)
        answer = { ArchiveAnswer("Zítra.", emptyList()) }
        vm.ask("Kdy?")
        assertEquals("Zítra.", vm.exchanges.value.single().answer!!.text)
        assertTrue("chyby nejsou součást rozhovoru", sent.all { it.second.isEmpty() })
    }
}
