package cz.hnizdil.callrecorder.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.ui.settings.verifyOpenAiKey
import cz.hnizdil.callrecorder.ui.settings.withoutOpenAi
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.spec.SecretKeySpec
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

    @Test
    fun savedSettingsAreReadBack() = runTest {
        val store = newStore()
        assertEquals(AzureSettings(), store.current())
        assertFalse(store.current().isConfigured)
        val expected = AzureSettings(endpoint, "tajny-klic", "model", autoTranscribe = false, vocabulary = listOf("Contoso", "Dallmayr"), userName = "Jan", keepFreeMb = 800)
        store.update { expected }
        assertEquals(expected, store.current())
        assertEquals(expected, store.settings.first())
        assertTrue(store.current().isConfigured)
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
        assertEquals(AzureSettings(endpoint, "tajny-klic", vocabulary = listOf("pojem")), store.current())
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

    @Test
    fun openAiKeyIsSavedOnlyWhenItWorks() = runTest {
        val store = newStore()
        store.update { it.copy(openAiKey = "stary", rejectedKey = Account.OPENAI) }
        assertEquals("nový klíč odmítnutí maže, toto je první uložení", null, store.current().rejectedKey)
        store.update { it.copy(rejectedKey = Account.OPENAI) }
        assertEquals("nejde", store.verifyOpenAiKey("spatny") { "nejde" })
        assertEquals("stary" to Account.OPENAI, store.current().let { it.openAiKey to it.rejectedKey })
        assertNull(store.verifyOpenAiKey(" tajny-openai ") { assertEquals("tajny-openai", it.openAiKey); null })
        assertEquals("tajny-openai" to null, store.current().let { it.openAiKey to it.rejectedKey })
        assertFalse(store.dataStore.data.first().asMap().values.any { "tajny-openai" in it.toString() })
        assertFalse(store.current().toString().contains("tajny-openai"))
        assertNull(store.verifyOpenAiKey("dalsi") { store.update { it.withoutOpenAi() }; null })
        assertEquals("odebrání během ověřování má přednost", "", store.current().openAiKey)
    }

    @Test
    fun unchangedKeysAreNotDecryptedRepeatedly() = runTest {
        var decrypts = 0
        val counting = object : SecretCipher {
            override fun encrypt(plain: String, aad: String) = cipher.encrypt(plain, aad)
            override fun decrypt(stored: String, aad: String): String? {
                decrypts++
                return cipher.decrypt(stored, aad)
            }
        }
        val store = newStore(counting)
        store.update { it.copy(endpoint = endpoint, key = "klic-1", geminiKey = "gemini-1") }
        assertEquals("klic-1", store.current().key)
        assertEquals("gemini-1", store.current().geminiKey)
        assertEquals("klic-1", store.settings.first().key)
        assertEquals(2, decrypts)

        store.update { it.copy(userName = "Jan", autoTranscribe = false) }
        assertEquals("Jan", store.current().userName)
        assertEquals("klic-1", store.settings.first().key)
        assertEquals("gemini-1", store.settings.first().geminiKey)
        assertEquals(2, decrypts)

        store.update { it.copy(key = "klic-2") }
        assertEquals("klic-2", store.current().key)
        assertEquals("gemini-1", store.current().geminiKey)
        assertEquals(3, decrypts)

        store.update { it.copy(key = "") }
        assertEquals("", store.current().key)
        assertEquals(3, decrypts)
    }

    @Test
    fun keystoreCipherCachesKeyAndRetriesAfterInvalidation() {
        var loads = 0
        val cached = KeystoreSecretCipher { loads++; aesKey }
        val encrypted = cached.encrypt("tajemstvi")
        assertEquals("tajemstvi", cached.decrypt(encrypted))
        assertEquals("tajemstvi", cached.decrypt(encrypted))
        assertNull(cached.decrypt("poškozeno"))
        assertEquals(1, loads)

        val invalidKey = SecretKeySpec(ByteArray(3), "AES")
        var encryptLoads = 0
        val retryEncrypt = KeystoreSecretCipher { if (encryptLoads++ == 0) invalidKey else aesKey }
        val retried = retryEncrypt.encrypt("tajemstvi")
        assertEquals("tajemstvi", retryEncrypt.decrypt(retried))
        assertEquals(2, encryptLoads)

        var decryptLoads = 0
        val retryDecrypt = KeystoreSecretCipher { if (decryptLoads++ == 0) invalidKey else aesKey }
        assertEquals("tajemstvi", retryDecrypt.decrypt(encrypted))
        assertEquals("tajemstvi", retryDecrypt.decrypt(encrypted))
        assertEquals(2, decryptLoads)
    }

    /** AAD brání přenosu šifrovaného klíče mezi poli, ale starší klíče bez AAD se při aktualizaci stále dešifrují. */
    @Test
    fun cipherBindsAadAndDecryptsLegacyCiphertextWithoutAad() {
        val encrypted = cipher.encrypt("tajny-klic", "azure:key")
        assertEquals("tajny-klic", cipher.decrypt(encrypted, "azure:key"))
        assertNull("přesun do jiného pole nesmí projít", cipher.decrypt(encrypted, "azure:gemini_key"))

        val legacy = cipher.encrypt("stary-klic", aad = "")
        assertEquals("stary-klic", cipher.decrypt(legacy, "azure:key"))
    }
}
