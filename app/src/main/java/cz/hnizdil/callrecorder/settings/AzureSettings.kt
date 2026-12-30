package cz.hnizdil.callrecorder.settings

import cz.hnizdil.callrecorder.local.AUTO_LANGUAGE
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Kdo přepisuje hovory; [LOCAL] = stažený model přímo v telefonu, [NONE] = jen se nahrávají. */
enum class TranscriptService { AZURE, GEMINI, LOCAL, NONE }

/** Kdo hovory shrnuje; [LOCAL] = stažený model přímo v telefonu, [NONE] = jen přepis. */
enum class SummaryService { AZURE, LOCAL, NONE, OPENAI }

/** Účet, ke kterému má aplikace klíč. */
enum class Account { AZURE, GEMINI, OPENAI }

/** Čí klíč služba potřebuje; null = žádný. */
val TranscriptService.account: Account?
    get() = when (this) {
        TranscriptService.AZURE -> Account.AZURE
        TranscriptService.GEMINI -> Account.GEMINI
        TranscriptService.LOCAL, TranscriptService.NONE -> null
    }

/** Čí klíč služba potřebuje; null = text hovoru nikam neodchází. */
val SummaryService.account: Account?
    get() = when (this) {
        SummaryService.AZURE -> Account.AZURE
        SummaryService.OPENAI -> Account.OPENAI
        SummaryService.LOCAL, SummaryService.NONE -> null
    }

/** Hodnoty [AzureSettings.keepFreeMb] na výběr v nastavení. */
val KEEP_FREE_MB = listOf(500, 800, 1000, 1200, 1500)

/** Připojení ke službám, které hovory zpracovávají. */
data class AzureSettings(
    val endpoint: String = "",
    val key: String = "",
    val deployment: String = "gpt-6.2-sol",
    val autoTranscribe: Boolean = true,
    /** Jména a pojmy, které má přepis poznat. */
    val vocabulary: List<String> = emptyList(),
    /** Jméno uživatele, ať shrnutí ví, o kom se mluví. */
    val userName: String = "",
    val transcriptService: TranscriptService = TranscriptService.AZURE,
    val geminiKey: String = "",
    /** Přímý záznam přepsat po stranách: přesnější, ale za dvojnásobek. */
    val splitSides: Boolean = true,
    /** Model pro přepis v telefonu (id z LocalModels). */
    val localModel: String = "",
    /** Přepis v telefonu vytíží procesor na minuty; jen při nabíjení nebere baterii. */
    val inPhoneWhenCharging: Boolean = true,
    /** Kolik MB paměti má model v telefonu nechat volných ostatním aplikacím; jedna z [KEEP_FREE_MB]. */
    val keepFreeMb: Int = 1000,
    /** Whisper v telefonu pozná jazyk sám; jinak čeká češtinu. */
    /** Má Whisper poznávat jazyk hovoru sám? Null = uživatel nevolil, viz [detectsSpeech]. */
    val whisperAutoLanguage: Boolean? = null,
    val summaryService: SummaryService = SummaryService.AZURE,
    /** Model pro shrnutí v telefonu (id z LocalModels). */
    val summaryModel: String = "",
    /** Účet, jehož klíč služba naposledy odmítla; null = o žádném problému se neví. */
    val rejectedKey: Account? = null,
    /** Klíč k OpenAI, jen pro shrnutí. */
    val openAiKey: String = "",
    /** U neznámého čísla zjistit z přepisu, kdo volal, a navrhnout nový kontakt. */
    val suggestContacts: Boolean = true,
) {
    /** Bez Azure to nejde ani s Gemini: přepisuje dlouhé hovory. */
    val isConfigured: Boolean get() = endpoint.isNotEmpty() && key.isNotEmpty()

    /** Hovory se mají přepisovat, ať hned, nebo na požádání. */
    val transcribes: Boolean get() = transcriptService != TranscriptService.NONE

    /** Přepis běží v telefonu: nahrávka nikam neodchází. */
    val transcribesLocally: Boolean get() = transcriptService == TranscriptService.LOCAL

    val keepFreeBytes: Long get() = keepFreeMb * 1_000_000L

    /** Shrnutí vzniká v telefonu: text hovoru nikam neodchází. */
    val summarizesInPhone: Boolean get() = summaryService == SummaryService.LOCAL

    /** Má shrnutí z čeho vzniknout; [ready] = model je stažený. */
    fun canSummarize(ready: (String) -> Boolean): Boolean = when (summaryService) {
        SummaryService.LOCAL -> ready(summaryModel)
        else -> summarizesInCloud
    }

    /** Text hovorů odchází ke shrnutí do připojené služby. */
    val summarizesInCloud: Boolean
        get() = when (summaryService) {
            SummaryService.AZURE -> isConfigured
            SummaryService.OPENAI -> openAiKey.isNotEmpty()
            SummaryService.LOCAL, SummaryService.NONE -> false
        }

    /** Odešel by požadavek na [account] se stejným klíčem jako podle [other]? */
    fun hasSameKey(other: AzureSettings, account: Account?): Boolean = when (account) {
        Account.AZURE -> key == other.key && endpoint == other.endpoint
        Account.GEMINI -> geminiKey == other.geminiKey
        Account.OPENAI -> openAiKey == other.openAiKey
        null -> true
    }

    /** Služba klíč k účtu [account] naposledy odmítla. */
    fun isRejected(account: Account?): Boolean = account != null && rejectedKey == account

    /** Klíč se nesmí dostat do logu ani chybové hlášky. */
    /** Česky se s pevně daným jazykem přepisuje spolehlivěji. Kdo má aplikaci v jiném jazyku, může přesto telefonovat česky nebo polsky. */
    fun detectsSpeech(userLanguage: String): Boolean = whisperAutoLanguage ?: (userLanguage != "cs")

    fun speechLanguage(userLanguage: String): String = if (detectsSpeech(userLanguage)) AUTO_LANGUAGE else userLanguage

    override fun toString() = "AzureSettings($endpoint, klíč ${if (key.isEmpty()) "chybí" else "uložen"}, $deployment, $transcriptService)"
}

private val AZURE_HOST = Regex("""[a-z0-9-]+\.(cognitiveservices\.azure\.com|services\.ai\.azure\.com|openai\.azure\.com)""")

/** Adresa zkrácená na `https://server`; null, když nejde o Azure – nahrávka nesmí odejít jinam. */
fun normalizeEndpoint(input: String): String? {
    val text = input.trim()
    val uri = try { URI(if ("://" in text) text else "https://$text") } catch (e: URISyntaxException) { return null }
    val host = uri.host?.lowercase() ?: return null
    if (uri.scheme != "https" || uri.userInfo != null || uri.port !in listOf(-1, 443) || !AZURE_HOST.matches(host)) return null
    return "https://$host"
}

/** Klíč bez okolních mezer; null, když obsahuje znaky, které v klíči být nemohou (třeba z nepovedeného kopírování). */
fun cleanKey(input: String): String? = input.trim().takeIf { key -> key.isNotEmpty() && key.all { it in '!'..'~' } }

interface AzureSettingsStore {
    val settings: Flow<AzureSettings>
    suspend fun current(): AzureSettings
    suspend fun update(transform: (AzureSettings) -> AzureSettings)
}

class DataStoreAzureSettingsStore(
    context: Context,
    private val cipher: SecretCipher,
    name: String = "azure",
) : AzureSettingsStore {
    internal val dataStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        ) { context.preferencesDataStoreFile(name) }

    private val keyCache = SecretCache()
    private val geminiKeyCache = SecretCache()
    private val openAiKeyCache = SecretCache()

    /** Klíče dešifruje Keystore, to na hlavní vlákno nepatří. */
    override val settings: Flow<AzureSettings> = dataStore.data.map { it.toSettings() }.flowOn(Dispatchers.IO)

    override suspend fun current(): AzureSettings = settings.first()

    override suspend fun update(transform: (AzureSettings) -> AzureSettings) {
        dataStore.edit { prefs ->
            val old = prefs.toSettings()
            val next = transform(old)
            prefs[ENDPOINT] = next.endpoint
            // Nový klíč ještě nikdo neodmítl.
            prefs[REJECTED_KEY] = next.rejectedKey?.takeIf { next.hasSameKey(old, it) }?.name.orEmpty()
            if (next.key != old.key || KEY !in prefs) prefs[KEY] = if (next.key.isEmpty()) "" else cipher.encrypt(next.key, AAD_KEY)
            if (next.geminiKey != old.geminiKey) prefs[GEMINI_KEY] = if (next.geminiKey.isEmpty()) "" else cipher.encrypt(next.geminiKey, AAD_GEMINI_KEY)
            if (next.openAiKey != old.openAiKey) prefs[OPENAI_KEY] = if (next.openAiKey.isEmpty()) "" else cipher.encrypt(next.openAiKey, AAD_OPENAI_KEY)
            prefs[SERVICE] = next.transcriptService.name
            prefs[DEPLOYMENT] = next.deployment
            prefs[AUTO] = next.autoTranscribe
            prefs[SPLIT_SIDES] = next.splitSides
            prefs[LOCAL_MODEL] = next.localModel
            prefs[IN_PHONE_WHEN_CHARGING] = next.inPhoneWhenCharging
            prefs[KEEP_FREE] = next.keepFreeMb
            next.whisperAutoLanguage?.let { prefs[DETECT_LANGUAGE] = it }
            prefs[SUMMARY_SERVICE] = next.summaryService.name
            prefs[SUMMARY_MODEL] = next.summaryModel
            prefs[VOCABULARY] = next.vocabulary.joinToString("\n")
            prefs[USER_NAME] = next.userName
            prefs[SUGGEST_CONTACTS] = next.suggestContacts
        }
    }

    private fun Preferences.toSettings(): AzureSettings {
        val defaults = AzureSettings()
        return AzureSettings(
            endpoint = this[ENDPOINT] ?: defaults.endpoint,
            key = keyCache.decrypt(this[KEY], cipher, AAD_KEY).ifEmpty { defaults.key },
            geminiKey = geminiKeyCache.decrypt(this[GEMINI_KEY], cipher, AAD_GEMINI_KEY).ifEmpty { defaults.geminiKey },
            transcriptService = TranscriptService.entries.firstOrNull { it.name == this[SERVICE] } ?: defaults.transcriptService,
            deployment = this[DEPLOYMENT] ?: defaults.deployment,
            autoTranscribe = this[AUTO] ?: defaults.autoTranscribe,
            splitSides = this[SPLIT_SIDES] ?: defaults.splitSides,
            localModel = this[LOCAL_MODEL] ?: defaults.localModel,
            inPhoneWhenCharging = this[IN_PHONE_WHEN_CHARGING] ?: defaults.inPhoneWhenCharging,
            keepFreeMb = this[KEEP_FREE] ?: defaults.keepFreeMb,
            // Starší verze ukládaly vypnuto i tomu, kdo nic nevolil.
            whisperAutoLanguage = this[DETECT_LANGUAGE] ?: this[WHISPER_AUTO_LANGUAGE]?.takeIf { it },
            summaryService = SummaryService.entries.firstOrNull { it.name == this[SUMMARY_SERVICE] } ?: defaults.summaryService,
            summaryModel = this[SUMMARY_MODEL] ?: defaults.summaryModel,
            rejectedKey = Account.entries.firstOrNull { it.name == this[REJECTED_KEY] },
            openAiKey = openAiKeyCache.decrypt(this[OPENAI_KEY], cipher, AAD_OPENAI_KEY),
            userName = this[USER_NAME] ?: defaults.userName,
            suggestContacts = this[SUGGEST_CONTACTS] ?: defaults.suggestContacts,
            vocabulary = this[VOCABULARY].orEmpty().lines().filter { it.isNotBlank() },
        )
    }

    /** Drží poslední dešifrovaný text pro nezměněnou šifru, ať se Keystore nevolá při každém čtení nebo úpravě jiného pole. */
    private class SecretCache {
        @Volatile private var entry: Pair<String, String>? = null

        fun decrypt(stored: String?, cipher: SecretCipher, aad: String): String {
            if (stored.isNullOrEmpty()) {
                if (entry != null) entry = null
                return ""
            }
            entry?.let { (ciphertext, plain) -> if (ciphertext == stored) return plain }
            return synchronized(this) {
                entry?.let { (ciphertext, plain) -> if (ciphertext == stored) return plain }
                val plain = cipher.decrypt(stored, aad) ?: run {
                    entry = null
                    return ""
                }
                entry = stored to plain
                plain
            }
        }
    }

    private companion object {
        val ENDPOINT = stringPreferencesKey("endpoint")
        val KEY = stringPreferencesKey("key")
        val GEMINI_KEY = stringPreferencesKey("gemini_key")
        val OPENAI_KEY = stringPreferencesKey("openai_key")
        val SERVICE = stringPreferencesKey("transcript_service")
        val DEPLOYMENT = stringPreferencesKey("deployment")
        val AUTO = booleanPreferencesKey("auto_transcribe")
        val SPLIT_SIDES = booleanPreferencesKey("split_sides")
        val LOCAL_MODEL = stringPreferencesKey("local_model")
        val WHISPER_AUTO_LANGUAGE = booleanPreferencesKey("whisper_auto_language")
        val DETECT_LANGUAGE = booleanPreferencesKey("whisper_detect_language")
        val SUMMARY_SERVICE = stringPreferencesKey("summary_service")
        val SUMMARY_MODEL = stringPreferencesKey("summary_model")
        val REJECTED_KEY = stringPreferencesKey("rejected_key")
        val IN_PHONE_WHEN_CHARGING = booleanPreferencesKey("in_phone_when_charging")
        val KEEP_FREE = intPreferencesKey("keep_free_mb")
        val USER_NAME = stringPreferencesKey("user_name")
        val SUGGEST_CONTACTS = booleanPreferencesKey("suggest_contacts")
        val VOCABULARY = stringPreferencesKey("vocabulary")
        const val AAD_KEY = "azure:key"
        const val AAD_GEMINI_KEY = "azure:gemini_key"
        const val AAD_OPENAI_KEY = "azure:openai_key"
    }
}
