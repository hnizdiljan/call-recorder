package cz.hnizdil.callrecorder.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataStoreSettingsStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun newStore() = DataStoreSettingsStore(context, "test-" + UUID.randomUUID())

    @Test
    fun defaults() = runTest {
        assertEquals(RecordingSettings(), newStore().current())
    }

    @Test
    fun updatePersists() = runTest {
        val store = newStore()
        store.update { it.copy(speakerMethod = SpeakerMethod.DIALER_CLICK, maxCallVolume = false) }
        val expected = RecordingSettings(speakerMethod = SpeakerMethod.DIALER_CLICK, maxCallVolume = false)
        assertEquals(expected, store.current())
        assertEquals(expected, store.settings.first())
    }

    @Test
    fun unknownEnumNameFallsBackToDefault() = runTest {
        val store = newStore()
        store.dataStore.edit { it[stringPreferencesKey("speaker_method")] = "NEEXISTUJE" }
        assertEquals(SpeakerMethod.OFF, store.current().speakerMethod)
    }

    @Test
    fun removedSystemSpeakerMethodFallsBackToOff() = runTest {
        val store = newStore()
        store.dataStore.edit { it[stringPreferencesKey("speaker_method")] = "AUDIO_MANAGER" }
        assertEquals(SpeakerMethod.OFF, store.current().speakerMethod)
    }

    /** Poškozený soubor nesmí navždy vypnout nahrávání. */
    @Test
    fun corruptedFileFallsBackToDefaults() = runTest {
        val name = "test-" + UUID.randomUUID()
        context.preferencesDataStoreFile(name).apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(0x0A, 0x7F, 1)) }
        assertEquals(RecordingSettings(), DataStoreSettingsStore(context, name).current())
    }
}
