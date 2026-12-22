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
import cz.hnizdil.callrecorder.local.Model
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Kdo přepisuje hovory. */
enum class StepMode { OFF, LOCAL, CLOUD }

enum class SummaryService(val label: String) { AZURE("Azure"), LUNA("OpenAI · GPT-6 Luna") }

enum class TranscriptService { AZURE, GEMINI }

/** Připojení ke službám, které hovory zpracovávají. */
data class AzureSettings(
    val endpoint: String = "",
    val key: String = "",
    val deployment: String = "gpt-6.2-sol",
    val autoTranscribe: Boolean = false,
    /** Jména a pojmy, které má přepis poznat. */
    val vocabulary: List<String> = emptyList(),
    /** Jméno uživatele, ať shrnutí ví, o kom se mluví. */
    val userName: String = "",
    val transcriptService: TranscriptService = TranscriptService.AZURE,
    val geminiKey: String = "",
    /** Přímý záznam přepsat po stranách: přesnější, ale za dvojnásobek. */
    val splitSides: Boolean = true,
    val transcriptMode: StepMode = if (key.isNotEmpty() || geminiKey.isNotEmpty()) StepMode.CLOUD else StepMode.OFF,
    val summaryMode: StepMode = if (key.isNotEmpty()) StepMode.CLOUD else StepMode.OFF,
    val whisperAutoLanguage: Boolean = false,
    val autoSummary: Boolean = false,
    val transcriptModel: Model = Model.PARAKEET,
    val summaryModel: Model = Model.GEMMA,
    val summaryService: SummaryService = SummaryService.AZURE,
    val openAiKey: String = "",
) {
    val transcribes get() = transcriptMode != StepMode.OFF
    val localTranscript get() = transcriptMode == StepMode.LOCAL
    val localSummary get() = summaryMode == StepMode.LOCAL
    val canTranscribe get() = localTranscript || (transcriptMode == StepMode.CLOUD &&
        if (transcriptService == TranscriptService.GEMINI) geminiKey.isNotEmpty() else isConfigured)
    val usesLuna get() = summaryService == SummaryService.LUNA
    val canSummarize get() = localSummary || (summaryMode == StepMode.CLOUD &&
        if (usesLuna) openAiKey.isNotBlank() else isConfigured)
    val isConfigured: Boolean get() = endpoint.isNotEmpty() && key.isNotEmpty()

    fun shouldAutoSummarize(localOnly: Boolean) = autoSummary && canSummarize && (!localOnly || localSummary)

    /** Klíč se nesmí dostat do logu ani chybové hlášky. */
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

    /** Klíče dešifruje Keystore, to na hlavní vlákno nepatří. */
    override val settings: Flow<AzureSettings> = dataStore.data.map { it.toSettings() }.flowOn(Dispatchers.Default)

    override suspend fun current(): AzureSettings = settings.first()

    override suspend fun update(transform: (AzureSettings) -> AzureSettings) {
        dataStore.edit { prefs ->
            val old = prefs.toSettings()
            val next = transform(old)
            prefs[ENDPOINT] = next.endpoint
            if (next.key != old.key || KEY !in prefs) prefs[KEY] = if (next.key.isEmpty()) "" else cipher.encrypt(next.key)
            if (next.geminiKey != old.geminiKey) prefs[GEMINI_KEY] = if (next.geminiKey.isEmpty()) "" else cipher.encrypt(next.geminiKey)
            if (next.openAiKey != old.openAiKey) prefs[OPENAI_KEY] = if (next.openAiKey.isEmpty()) "" else cipher.encrypt(next.openAiKey)
            prefs[SUMMARY_SERVICE] = next.summaryService.name
            prefs[SERVICE] = next.transcriptService.name
            prefs[DEPLOYMENT] = next.deployment
            prefs[MODE_T] = next.transcriptMode.name
            prefs[AUTO_LANGUAGE] = next.whisperAutoLanguage
            prefs[MODE_S] = next.summaryMode.name
            prefs[AUTO_TRANSCRIPT] = next.autoTranscribe
            prefs[AUTO_SUMMARY] = next.autoSummary
            prefs[TRANSCRIPT_MODEL] = next.transcriptModel.name
            prefs[SUMMARY_MODEL] = next.summaryModel.name
            prefs[SPLIT_SIDES] = next.splitSides
            prefs[VOCABULARY] = next.vocabulary.joinToString("\n")
            prefs[USER_NAME] = next.userName
        }
    }

    private fun Preferences.toSettings(): AzureSettings {
        val defaults = AzureSettings()
        fun mode(key: Preferences.Key<String>, local: Boolean?, cloud: Boolean) = when {
            key in this -> StepMode.entries.firstOrNull { it.name == this[key] } ?: StepMode.OFF
            key == MODE_T && this[SERVICE] == "NONE" -> StepMode.OFF
            key == MODE_T && this[SERVICE] == "LOCAL" -> StepMode.LOCAL
            local == true -> StepMode.LOCAL
            cloud -> StepMode.CLOUD
            else -> StepMode.OFF
        }
        val azure = !this[KEY].isNullOrEmpty() && !this[ENDPOINT].isNullOrEmpty()
        return AzureSettings(
            endpoint = this[ENDPOINT] ?: defaults.endpoint,
            key = this[KEY]?.takeIf { it.isNotEmpty() }?.let(cipher::decrypt) ?: defaults.key,
            summaryService = SummaryService.entries.firstOrNull { it.name == this[SUMMARY_SERVICE] } ?: defaults.summaryService,
            openAiKey = this[OPENAI_KEY]?.takeIf { it.isNotEmpty() }?.let(cipher::decrypt).orEmpty(),
            geminiKey = this[GEMINI_KEY]?.takeIf { it.isNotEmpty() }?.let(cipher::decrypt) ?: defaults.geminiKey,
            transcriptService = TranscriptService.entries.firstOrNull { it.name == this[SERVICE] } ?: defaults.transcriptService,
            deployment = this[DEPLOYMENT] ?: defaults.deployment,
            transcriptMode = mode(MODE_T, this[LOCAL_T], azure || !this[GEMINI_KEY].isNullOrEmpty()),
            whisperAutoLanguage = this[AUTO_LANGUAGE] ?: false,
            summaryMode = mode(MODE_S, this[LOCAL_S], azure),
            autoTranscribe = this[AUTO_TRANSCRIPT] ?: defaults.autoTranscribe,
            autoSummary = this[AUTO_SUMMARY] ?: defaults.autoSummary,
            transcriptModel = Model.entries.firstOrNull { it.isTranscript && it.name == this[TRANSCRIPT_MODEL] }
                ?: this[LOCAL_MODEL]?.let { id -> Model.entries.firstOrNull { it.onnx?.id == id } }
                ?: defaults.transcriptModel,
            summaryModel = Model.entries.firstOrNull { !it.isTranscript && it.name == this[SUMMARY_MODEL] } ?: defaults.summaryModel,
            splitSides = this[SPLIT_SIDES] ?: defaults.splitSides,
            userName = this[USER_NAME] ?: defaults.userName,
            vocabulary = this[VOCABULARY].orEmpty().lines().filter { it.isNotBlank() },
        )
    }

    private companion object {
        val ENDPOINT = stringPreferencesKey("endpoint")
        val KEY = stringPreferencesKey("key")
        val OPENAI_KEY = stringPreferencesKey("openai_key")
        val SUMMARY_SERVICE = stringPreferencesKey("summary_service")
        val GEMINI_KEY = stringPreferencesKey("gemini_key")
        val SERVICE = stringPreferencesKey("transcript_service")
        val DEPLOYMENT = stringPreferencesKey("deployment")
        val MODE_T = stringPreferencesKey("transcript_mode")
        val MODE_S = stringPreferencesKey("summary_mode")
        val AUTO_LANGUAGE = booleanPreferencesKey("whisper_auto_language")
        val LOCAL_T = booleanPreferencesKey("local_transcript")
        val LOCAL_S = booleanPreferencesKey("local_summary")
        // Starý auto_transcribe se ukládal jako true i při pouhém zadání klíče.
        // Oba nové kroky proto vyžadují výslovné zapnutí i po aktualizaci.
        val AUTO_TRANSCRIPT = booleanPreferencesKey("auto_transcript_after_call")
        val AUTO_SUMMARY = booleanPreferencesKey("auto_summary_after_transcript")
        val TRANSCRIPT_MODEL = stringPreferencesKey("transcript_model")
        val SUMMARY_MODEL = stringPreferencesKey("summary_model")
        val SPLIT_SIDES = booleanPreferencesKey("split_sides")
        val LOCAL_MODEL = stringPreferencesKey("local_model")
        val USER_NAME = stringPreferencesKey("user_name")
        val VOCABULARY = stringPreferencesKey("vocabulary")
    }
}
