package cz.hnizdil.callrecorder.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.ui.settings.verifyOpenAiKey
import cz.hnizdil.callrecorder.local.Model
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AzureSettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmCipher { aesKey }
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun newStore(cipher: SecretCipher = this.cipher) = DataStoreAzureSettingsStore(context, cipher, "azure-" + UUID.randomUUID())
    private val endpoint = "https://aif-test.cognitiveservices.azure.com"

    @Test fun lunaKeepsWorkingKeyWhenVerificationFails() = runTest {
        val store = newStore()
        store.update { it.copy(openAiKey = "old") }
        assertEquals("invalid", store.verifyOpenAiKey("bad") { "invalid" })
        assertEquals("old", store.current().openAiKey)
        assertNull(store.verifyOpenAiKey(" new ") { assertEquals("new", it.openAiKey); null })
        assertEquals("new", store.current().openAiKey)
    }

    @Test
    fun endpointIsReducedToHost() {
        assertEquals(endpoint, normalizeEndpoint(" https://AIF-test.cognitiveservices.azure.com/speechtotext?x=1 "))
        assertEquals(endpoint, normalizeEndpoint("aif-test.cognitiveservices.azure.com"))
        assertEquals("https://a.services.ai.azure.com", normalizeEndpoint("https://a.services.ai.azure.com/api/projects/p"))
        assertEquals("https://a.openai.azure.com", normalizeEndpoint("https://a.openai.azure.com/"))
    }

    /** Nahrávky nesmí odejít jinam než do Azure. */
    @Test
    fun foreignEndpointIsRejected() {
        listOf(
            "", "http://a.cognitiveservices.azure.com", "https://evil.com/.cognitiveservices.azure.com",
            "https://evil.com#.cognitiveservices.azure.com", "https://a.cognitiveservices.azure.com@evil.com",
            "https://a.cognitiveservices.azure.com.evil.com", "https://cognitiveservices.azure.com",
            "https://a.cognitiveservices.azure.com:8443", "nesmysl s mezerou", "ftp://a.cognitiveservices.azure.com",
        ).forEach { assertNull(it, normalizeEndpoint(it)) }
    }

    @Test fun lunaUsesAnIndependentEncryptedKey() = runTest {
        val store = newStore()
        store.update { it.copy(summaryService = SummaryService.LUNA, summaryMode = StepMode.CLOUD, openAiKey = "sk-private", autoSummary = true) }
        val s = store.current()
        assertTrue(s.shouldAutoSummarize(false))
        assertFalse(s.shouldAutoSummarize(true))
        assertFalse(s.canTranscribe)
        assertFalse(s.isConfigured)
        assertFalse(s.toString().contains("sk-private"))
        assertFalse(store.dataStore.data.first().toString().contains("sk-private"))
        assertEquals("sk-private", s.openAiKey)
        store.update { it.copy(openAiKey = "", endpoint = endpoint, key = "azure") }
        assertFalse(store.current().canSummarize)
    }

    @Test
    fun savedSettingsAreReadBack() = runTest {
        val store = newStore()
        assertEquals(AzureSettings(), store.current())
        assertFalse(store.current().isConfigured)
        val expected = AzureSettings(
            endpoint, "tajny-klic", "model", vocabulary = listOf("Contoso", "Dallmayr"), userName = "Jan",
            transcriptMode = StepMode.LOCAL, summaryMode = StepMode.LOCAL, autoSummary = true,
            transcriptModel = Model.SMALL, summaryModel = Model.GEMMA_E2B,
        )
        store.update { expected }
        assertEquals(expected, store.current())
        assertEquals(expected, store.settings.first())
        assertTrue(store.current().isConfigured)
    }

    @Test
    fun upgradeRequiresExplicitAutomationAndRejectsMismatchedModels() = runTest {
        val store = newStore()
        store.dataStore.edit {
            it[booleanPreferencesKey("auto_transcribe")] = true
            it[stringPreferencesKey("transcript_model")] = Model.GEMMA.name
            it[stringPreferencesKey("summary_model")] = Model.WHISPER.name
        }
        val settings = store.current()
        assertFalse(settings.autoTranscribe)
        assertFalse(settings.autoSummary)
        assertEquals(Model.PARAKEET, settings.transcriptModel)
        assertEquals(Model.GEMMA, settings.summaryModel)
        store.update { it.copy(autoTranscribe = true) }
        assertTrue(store.current().autoTranscribe)
        assertFalse(store.current().autoSummary)
    }

    @Test
    fun keyIsNotStoredInPlainText() = runTest {
        val store = newStore()
        store.update { it.copy(endpoint = endpoint, key = "tajny-klic") }
        val raw = store.dataStore.data.first().asMap().values.joinToString()
        assertTrue(raw.contains(endpoint))
        assertFalse(raw.contains("tajny-klic"))
    }

    @Test
    fun unreadableKeyMeansNotConfigured() = runTest {
        val store = newStore()
        store.update { it.copy(endpoint = endpoint, key = "tajny-klic") }
        store.dataStore.edit { it[stringPreferencesKey("key")] = "poškozeno" }
        assertEquals("", store.current().key)
        assertFalse(store.current().isConfigured)
    }

    @Test
    fun sameKeyEncryptsDifferentlyEachTime() {
        val a = cipher.encrypt("x"); val b = cipher.encrypt("x")
        assertFalse(a == b)
        assertEquals("x", cipher.decrypt(a))
    }

    @Test
    fun textFormHidesKey() = assertFalse(AzureSettings(endpoint, "tajny-klic").toString().contains("tajny-klic"))

    @Test
    fun importSavesSettingsAndDeletesFile() = runTest {
        val store = newStore()
        store.update { it.copy(vocabulary = listOf("pojem")) }
        val file = tmp.newFile("azure.json")
        file.writeText("""{"endpoint":"$endpoint/","key":"tajny-klic","deployment":"gpt-6.2-sol"}""")
        assertEquals(true, importAzureSettings(file, store))
        assertEquals(AzureSettings(endpoint, "tajny-klic", vocabulary = listOf("pojem"), transcriptMode = StepMode.OFF, summaryMode = StepMode.OFF), store.current())
        assertFalse(file.exists())
    }

    /** PowerShell posílá na začátku neviditelnou značku UTF-8 (BOM). */
    @Test
    fun importAcceptsByteOrderMark() = runTest {
        val store = newStore()
        val file = tmp.newFile("bom.json")
        file.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + """{"endpoint":"$endpoint","key":"k"}""".toByteArray() + "\r\n".toByteArray())
        assertEquals(true, importAzureSettings(file, store))
        assertEquals("k", store.current().key)
    }

    @Test
    fun brokenOrForeignImportIsDeletedAndIgnored() = runTest {
        val store = newStore()
        listOf("{", """{"endpoint":"https://evil.com","key":"k"}""", """{"endpoint":"$endpoint","key":""}""").forEach {
            val file = tmp.newFile().apply { writeText(it) }
            assertEquals(false, importAzureSettings(file, store))
            assertFalse(file.exists())
        }
        assertEquals(AzureSettings(), store.current())
        assertNull(importAzureSettings(java.io.File(tmp.root, "neni.json"), store))
    }

    @Test
    fun keyMustBePlainAscii() {
        assertEquals("abc123", cleanKey("  abc123\n"))
        assertEquals(null, cleanKey("abc\u200B123"))
        assertEquals(null, cleanKey("klíč"))
        assertEquals(null, cleanKey("a b"))
        assertEquals(null, cleanKey(" "))
    }

    @Test
    fun brokenKeystoreMeansNoKeyInsteadOfCrash() = runTest {
        val broken = AesGcmCipher { throw java.security.ProviderException("keystore") }
        assertNull(broken.decrypt(cipher.encrypt("x")))
        val file = tmp.newFile("k.json").apply { writeText("""{"endpoint":"$endpoint","key":"k"}""") }
        assertEquals(false, importAzureSettings(file, newStore(broken)))
        assertFalse(file.exists())
    }

    @Test
    fun geminiChoiceIsSavedWithEncryptedKey() = runTest {
        val store = newStore()
        assertEquals(TranscriptService.AZURE, store.current().transcriptService)
        store.update { it.copy(geminiKey = "tajny-gemini", transcriptService = TranscriptService.GEMINI) }
        assertEquals("tajny-gemini" to TranscriptService.GEMINI, store.current().let { it.geminiKey to it.transcriptService })
        assertFalse(store.dataStore.data.first().asMap().values.any { "tajny-gemini" in it.toString() })
        assertFalse(AzureSettings(geminiKey = "tajny-gemini").toString().contains("tajny-gemini"))
    }

    @Test fun upgradedLocalAndDisabledTranscriptionNeverDefaultToSavedCloud() = runTest {
        val store = newStore()
        store.dataStore.edit {
            it[stringPreferencesKey("endpoint")] = endpoint
            it[stringPreferencesKey("key")] = cipher.encrypt("key")
            it[stringPreferencesKey("transcript_service")] = "LOCAL"
            it[stringPreferencesKey("local_model")] = "orukeet"
        }
        assertEquals(StepMode.LOCAL, store.current().transcriptMode)
        assertEquals(Model.ORUKEET, store.current().transcriptModel)
        store.dataStore.edit { it[stringPreferencesKey("transcript_service")] = "NONE" }
        assertEquals(StepMode.OFF, store.current().transcriptMode)
        store.update { it.copy(transcriptMode = StepMode.OFF, summaryMode = StepMode.OFF) }
        assertTrue(store.current().isConfigured)
        assertFalse(store.current().canTranscribe || store.current().canSummarize)
    }
}
