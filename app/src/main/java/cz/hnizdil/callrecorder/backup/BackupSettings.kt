package cz.hnizdil.callrecorder.backup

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
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import cz.hnizdil.callrecorder.i18n.tr
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class BackupSettings(
    val enabled: Boolean = false,
    /** E-mail Googlu nebo identifikátor osobního disku Microsoft; prázdný = nepřipojeno. */
    val account: String = "",
    /** Jméno složky, do které uživatel zálohu umístil; prázdné = přímo na Disku. */
    val folder: String = "",
    /** Jak se složka zálohy na Disku opravdu jmenuje; založila se v tehdejším jazyku aplikace. Prázdné = ještě se neví. */
    val ownFolder: String = "",
    val wifiOnly: Boolean = true,
    /** Vedle nahrávky uložit i textový soubor s přepisem a shrnutím. */
    val includeText: Boolean = true,
    /** Proč záloha nefunguje; null = bez problému. */
    val problem: String? = null,
    val needsSignIn: Boolean = false,
    val lastBackupAt: Long? = null,
    /** Data pro obnovu už mají i hovory zálohované starší verzí. */
    val dataSaved: Boolean = false,
    /** Probíhá obnova z Disku; null = ne. */
    val restore: RestoreStep? = null,
    /** Kolik hovorů ještě zbývá obnovit. */
    val restoreLeft: Int = 0,
    /** Proč se poslední obnova nedokončila. */
    val restoreProblem: String? = null,
    val oneDrive: Boolean = false,
    val encryptedRefresh: String = "",
) {
    val service get() = if (oneDrive) "OneDrive" else tr("Google Disk")
}

/** Nejdřív se vrátí hovory s přepisy, pak se k nim stahují nahrávky. */
enum class RestoreStep { CALLS, AUDIO }

interface BackupSettingsStore {
    val settings: Flow<BackupSettings>
    suspend fun current(): BackupSettings
    suspend fun update(transform: (BackupSettings) -> BackupSettings)
}

class DataStoreBackupSettingsStore(context: Context, name: String = "backup") : BackupSettingsStore {
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    ) { context.preferencesDataStoreFile(name) }

    override val settings: Flow<BackupSettings> = dataStore.data.map { it.toSettings() }
    override suspend fun current(): BackupSettings = settings.first()

    override suspend fun update(transform: (BackupSettings) -> BackupSettings) {
        dataStore.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[ENABLED] = next.enabled
            prefs[ACCOUNT] = next.account
            prefs[ONE_DRIVE] = next.oneDrive
            if (next.encryptedRefresh.isEmpty()) prefs.remove(REFRESH) else prefs[REFRESH] = next.encryptedRefresh
            prefs[FOLDER] = next.folder
            prefs[OWN_FOLDER] = next.ownFolder
            prefs[WIFI_ONLY] = next.wifiOnly
            prefs[INCLUDE_TEXT] = next.includeText
            prefs[NEEDS_SIGN_IN] = next.needsSignIn
            prefs[DATA_SAVED] = next.dataSaved
            prefs[RESTORE_LEFT] = next.restoreLeft
            next.restoreProblem.let { if (it == null) prefs.remove(RESTORE_PROBLEM) else prefs[RESTORE_PROBLEM] = it }
            next.restore.let { if (it == null) prefs.remove(RESTORE) else prefs[RESTORE] = it.name }
            next.problem.let { if (it == null) prefs.remove(PROBLEM) else prefs[PROBLEM] = it }
            next.lastBackupAt.let { if (it == null) prefs.remove(LAST_BACKUP) else prefs[LAST_BACKUP] = it }
        }
    }

    private fun Preferences.toSettings(): BackupSettings {
        val defaults = BackupSettings()
        return BackupSettings(
            enabled = this[ENABLED] ?: defaults.enabled,
            oneDrive = this[ONE_DRIVE] ?: false,
            encryptedRefresh = this[REFRESH].orEmpty(),
            account = this[ACCOUNT] ?: defaults.account,
            folder = this[FOLDER] ?: defaults.folder,
            ownFolder = this[OWN_FOLDER] ?: defaults.ownFolder,
            wifiOnly = this[WIFI_ONLY] ?: defaults.wifiOnly,
            includeText = this[INCLUDE_TEXT] ?: defaults.includeText,
            problem = this[PROBLEM],
            needsSignIn = this[NEEDS_SIGN_IN] ?: defaults.needsSignIn,
            lastBackupAt = this[LAST_BACKUP],
            dataSaved = this[DATA_SAVED] ?: defaults.dataSaved,
            restore = RestoreStep.entries.find { it.name == this[RESTORE] },
            restoreLeft = this[RESTORE_LEFT] ?: defaults.restoreLeft,
            restoreProblem = this[RESTORE_PROBLEM],
        )
    }

    private companion object {
        val ENABLED = booleanPreferencesKey("enabled")
        val ONE_DRIVE = booleanPreferencesKey("one_drive")
        val REFRESH = stringPreferencesKey("ms_refresh")
        val ACCOUNT = stringPreferencesKey("account")
        val FOLDER = stringPreferencesKey("folder")
        val OWN_FOLDER = stringPreferencesKey("own_folder")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val INCLUDE_TEXT = booleanPreferencesKey("include_text")
        val PROBLEM = stringPreferencesKey("problem")
        val NEEDS_SIGN_IN = booleanPreferencesKey("needs_sign_in")
        val LAST_BACKUP = longPreferencesKey("last_backup_at")
        val DATA_SAVED = booleanPreferencesKey("data_saved")
        val RESTORE = stringPreferencesKey("restore")
        val RESTORE_LEFT = intPreferencesKey("restore_left")
        val RESTORE_PROBLEM = stringPreferencesKey("restore_problem")
    }
}
