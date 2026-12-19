package cz.hnizdil.callrecorder.settings

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
private data class ImportedAzureSettings(val endpoint: String, val key: String, val deployment: String? = null)

private val IMPORT_JSON = Json { ignoreUnknownKeys = true }

/**
 * Převezme připojení k Azure, které do soukromé složky aplikace uložil `infra/pair-phone.ps1`.
 * Soubor s nešifrovaným klíčem vždy hned smaže. Vrací, jestli se převzetí povedlo; null = nic nečekalo.
 */
suspend fun importAzureSettings(file: File, store: AzureSettingsStore): Boolean? {
    if (!file.exists()) return null
    val text = try { file.readText().removePrefix("\uFEFF") } catch (e: IOException) { "" } finally { file.delete() }
    val imported = try {
        IMPORT_JSON.decodeFromString<ImportedAzureSettings>(text)
    } catch (e: SerializationException) {
        return false
    } catch (e: IllegalArgumentException) {
        return false
    }
    val endpoint = normalizeEndpoint(imported.endpoint) ?: return false
    val key = cleanKey(imported.key) ?: return false
    return try {
        store.update {
            it.copy(endpoint = endpoint, key = key, deployment = imported.deployment?.ifBlank { null } ?: it.deployment)
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false // klíč nešel zašifrovat nebo uložit
    }
}
