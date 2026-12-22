package cz.hnizdil.callrecorder.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class FakeAppSettingsStore(initial: AppSettings = AppSettings()) : AppSettingsStore {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state
    override suspend fun update(transform: (AppSettings) -> AppSettings) { state.value = transform(state.value) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSettingsTest {
    private val store = DataStoreAppSettingsStore(ApplicationProvider.getApplicationContext<Context>(), "test-" + UUID.randomUUID())

    @Test
    fun everythingIsStored() = runTest {
        assertEquals(AppSettings(), store.current())
        val changed = AppSettings(false, 390, false, true, true, 90, 20_000, false)
        store.update { changed }
        assertEquals(changed, store.current())
        store.update { it.copy(keepAudioDays = null) }
        assertEquals(null, store.current().keepAudioDays)
    }

    /** Nesmyslná doba nesmí smazat nahrávky hned po hovoru. */
    @Test
    fun invalidRetentionMeansNever() = runTest {
        store.update { it.copy(keepAudioDays = -5) }
        assertEquals(null, store.current().keepAudioDays)
    }

    /** H3: Při studeném startu před prvním načtením DataStore musí zámek selhat bezpečně (fail-closed = redigovat). */
    @Test
    fun coldStartDefaultsFailClosedUntilSettingsAreLoaded() = runTest {
        val fresh = DataStoreAppSettingsStore(ApplicationProvider.getApplicationContext<Context>(), "cold-" + UUID.randomUUID())
        assertTrue("před načtením z DataStore musí být fail-closed", fresh.isLockedFailClosed)
        assertFalse(fresh.current().locked)
        assertFalse("po načtení výchozího locked=false se redakce vypne", fresh.isLockedFailClosed)
        fresh.update { it.copy(locked = true) }
        assertTrue(fresh.isLockedFailClosed)
    }
}
