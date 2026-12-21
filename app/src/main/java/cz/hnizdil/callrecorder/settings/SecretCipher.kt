package cz.hnizdil.callrecorder.settings

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretCipher {
    fun encrypt(plain: String, aad: String = DEFAULT_AAD): String
    /** null, když text nejde dešifrovat (poškozený, nebo už klíč v telefonu není). */
    fun decrypt(stored: String, aad: String = DEFAULT_AAD): String?

    companion object {
        const val DEFAULT_AAD = "cz.hnizdil.callrecorder.secret.v1"
    }
}

/**
 * AES-GCM s autentizačními dodatečnými daty (AAD), aby šifrovaný text nešlo přesunout do jiného pole.
 * Uložená podoba je Base64 z inicializačního vektoru a šifrovaného textu; pro kompatibilitu při aktualizaci
 * umí dešifrovat i starší záznamy uložené bez AAD.
 */
open class AesGcmCipher(private val key: () -> SecretKey) : SecretCipher {
    override fun encrypt(plain: String, aad: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key())
            if (aad.isNotEmpty()) updateAAD(aad.toByteArray(Charsets.UTF_8))
        }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    override fun decrypt(stored: String, aad: String): String? = try {
        val bytes = Base64.getDecoder().decode(stored)
        if (bytes.size <= IV_SIZE) {
            null
        } else {
            decryptOnce(bytes, aad) ?: if (aad.isNotEmpty()) decryptOnce(bytes, "") else null
        }
    } catch (e: ProviderException) {
        null // tak hlásí potíže Android Keystore
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun decryptOnce(bytes: ByteArray, aad: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE), Charsets.UTF_8)
    } catch (e: GeneralSecurityException) {
        null
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

/** Šifrovací klíč žije v Android Keystore a nejde z telefonu vyčíst. */
class KeystoreSecretCipher : AesGcmCipher(::keystoreKey)

private const val KEYSTORE = "AndroidKeyStore"
private const val ALIAS = "azure-settings"

private fun keystoreKey(): SecretKey {
    val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
    }.generateKey()
}
