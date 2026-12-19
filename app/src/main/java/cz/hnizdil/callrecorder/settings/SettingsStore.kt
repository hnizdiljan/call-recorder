package cz.hnizdil.callrecorder.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

interface SettingsStore {
    val settings: Flow<RecordingSettings>
    suspend fun current(): RecordingSettings
    suspend fun update(transform: (RecordingSettings) -> RecordingSettings)
}

/** Nastavení v DataStore Preferences. Pro jeden soubor smí existovat jen jedna instance. */
class DataStoreSettingsStore(context: Context, name: String = "settings") : SettingsStore {
    internal val dataStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { context.preferencesDataStoreFile(name) }

    override val settings: Flow<RecordingSettings> = dataStore.data.map { it.toSettings() }

    override suspend fun current(): RecordingSettings = settings.first()

    override suspend fun update(transform: (RecordingSettings) -> RecordingSettings) {
        dataStore.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[ENABLED] = next.enabled
            prefs[SPEAKER_METHOD] = next.speakerMethod.name
            prefs[MAX_CALL_VOLUME] = next.maxCallVolume
        }
    }

    private fun Preferences.toSettings(): RecordingSettings {
        val defaults = RecordingSettings()
        return RecordingSettings(
            enabled = this[ENABLED] ?: defaults.enabled,
            speakerMethod = enumOrDefault(this[SPEAKER_METHOD], defaults.speakerMethod)
                .takeIf { it in SpeakerMethod.SELECTABLE } ?: defaults.speakerMethod,
            maxCallVolume = this[MAX_CALL_VOLUME] ?: defaults.maxCallVolume,
        )
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default

    private companion object {
        val ENABLED = booleanPreferencesKey("enabled")
        val MAX_CALL_VOLUME = booleanPreferencesKey("max_call_volume")
        val SPEAKER_METHOD = stringPreferencesKey("speaker_method")
    }
}
