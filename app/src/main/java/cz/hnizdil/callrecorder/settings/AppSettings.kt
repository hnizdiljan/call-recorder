package cz.hnizdil.callrecorder.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Upozornění a soukromí; nahrávání má vlastní [RecordingSettings]. */
data class AppSettings(
    /** Ranní přehled úkolů. */
    val reminders: Boolean = true,
    /** Kdy přehled přijde, v minutách od půlnoci. */
    val reminderMinute: Int = 8 * 60,
    /** Při příchozím hovoru ukázat, o čem byla řeč naposledy. */
    val callerCard: Boolean = true,
    val callerCardWhenLocked: Boolean = false,
    /** Otevřít aplikaci jen otiskem, obličejem nebo zámkem telefonu. */
    val locked: Boolean = false,
    /** Po kolika dnech smazat přepsané nahrávky; null = nikdy. */
    val keepAudioDays: Int? = null,
    /** Den (od roku 1970), kdy přehled přišel naposledy; null = ještě nikdy. */
    val overviewDay: Long? = null,
    /** Nabízet v seznamu hovorů přímý záznam, dokud ho uživatel nezprovozní. */
    val directTip: Boolean = true,
)

interface AppSettingsStore {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings = settings.first()
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

class DataStoreAppSettingsStore(context: Context, name: String = "app") : AppSettingsStore {
    private val dataStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { context.preferencesDataStoreFile(name) }

    /**
     * Poslední známý stav zámku aplikace pro synchronní notifikace; null = ještě nenačteno z DataStore.
     * [isLockedFailClosed] při studeném startu raději skryje obsah, dokud není skutečný stav načtený.
     */
    @Volatile private var lockedState: Boolean? = null
    val isLockedFailClosed: Boolean get() = lockedState ?: true

    override val settings: Flow<AppSettings> = dataStore.data.map { it.toSettings() }

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        var savedLocked: Boolean? = null
        dataStore.edit { prefs ->
            val next = transform(prefs.toSettings())
            savedLocked = next.locked
            prefs[REMINDERS] = next.reminders
            prefs[REMINDER_MINUTE] = next.reminderMinute
            prefs[CALLER_CARD] = next.callerCard
            prefs[CALLER_CARD_LOCKED] = next.callerCardWhenLocked
            prefs[LOCKED] = next.locked
            prefs[KEEP_AUDIO] = next.keepAudioDays ?: 0
            next.overviewDay?.let { prefs[OVERVIEW_DAY] = it }
            prefs[DIRECT_TIP] = next.directTip
        }
        // Mezipaměť aktualizujeme až po úspěšném zápisu do DataStore.
        savedLocked?.let { lockedState = it }
    }

    private fun Preferences.toSettings(): AppSettings {
        val defaults = AppSettings()
        val locked = this[LOCKED] ?: defaults.locked
        lockedState = locked
        return AppSettings(
            reminders = this[REMINDERS] ?: defaults.reminders,
            reminderMinute = this[REMINDER_MINUTE]?.takeIf { it in 0 until 24 * 60 } ?: defaults.reminderMinute,
            callerCard = this[CALLER_CARD] ?: defaults.callerCard,
            callerCardWhenLocked = this[CALLER_CARD_LOCKED] ?: defaults.callerCardWhenLocked,
            locked = locked,
            // Nula ani nesmyslná hodnota nesmí smazat čerstvé nahrávky.
            keepAudioDays = this[KEEP_AUDIO]?.takeIf { it > 0 },
            overviewDay = this[OVERVIEW_DAY],
            directTip = this[DIRECT_TIP] ?: defaults.directTip,
        )
    }

    private companion object {
        val REMINDERS = booleanPreferencesKey("reminders")
        val REMINDER_MINUTE = intPreferencesKey("reminder_minute")
        val CALLER_CARD = booleanPreferencesKey("caller_card")
        val CALLER_CARD_LOCKED = booleanPreferencesKey("caller_card_locked")
        val LOCKED = booleanPreferencesKey("locked")
        val KEEP_AUDIO = intPreferencesKey("keep_audio_days")
        val OVERVIEW_DAY = longPreferencesKey("overview_day")
        val DIRECT_TIP = booleanPreferencesKey("direct_tip")
    }
}
