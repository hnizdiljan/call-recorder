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
    fun encrypt(plain: String): String
    /** null, když text nejde dešifrovat (poškozený, nebo už klíč v telefonu není). */
    fun decrypt(stored: String): String?
}

/** AES-GCM; uložená podoba je Base64 z inicializačního vektoru a šifrovaného textu. */
open class AesGcmCipher(private val key: () -> SecretKey) : SecretCipher {
    override fun encrypt(plain: String): String = encryptWith(key(), plain)

    override fun decrypt(stored: String): String? = try {
        decryptWith(key(), stored)
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: ProviderException) {
        null // tak hlásí potíže Android Keystore
    } catch (e: IllegalArgumentException) {
        null
    }

    protected fun encryptWith(secretKey: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()))
    }

    protected fun decryptWith(secretKey: SecretKey, stored: String): String {
        val bytes = Base64.getDecoder().decode(stored)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, bytes, 0, IV_SIZE))
        return String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

/** Šifrovací klíč žije v Android Keystore a nejde z telefonu vyčíst. Handle klíče se drží v paměti. */
class KeystoreSecretCipher internal constructor(
    private val loadKey: () -> SecretKey,
) : AesGcmCipher(loadKey) {
    constructor() : this(::keystoreKey)

    private val keyLock = Any()
    @Volatile private var cachedKey: SecretKey? = null

    private fun getKey(): SecretKey = cachedKey ?: synchronized(keyLock) {
        cachedKey ?: loadKey().also { cachedKey = it }
    }

    private fun invalidate(failed: SecretKey) {
        synchronized(keyLock) {
            if (cachedKey === failed) cachedKey = null
        }
    }

    override fun encrypt(plain: String): String {
        val current = getKey()
        return try {
            encryptWith(current, plain)
        } catch (e: GeneralSecurityException) {
            invalidate(current)
            encryptWith(getKey(), plain)
        } catch (e: ProviderException) {
            invalidate(current)
            encryptWith(getKey(), plain)
        }
    }

    override fun decrypt(stored: String): String? {
        val current = try {
            getKey()
        } catch (e: GeneralSecurityException) {
            return null
        } catch (e: ProviderException) {
            return null
        }
        return try {
            decryptWith(current, stored)
        } catch (e: GeneralSecurityException) {
            retryDecrypt(current, stored)
        } catch (e: ProviderException) {
            retryDecrypt(current, stored)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun retryDecrypt(failed: SecretKey, stored: String): String? {
        invalidate(failed)
        return try {
            decryptWith(getKey(), stored)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: ProviderException) {
            null // tak hlásí potíže Android Keystore
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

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
