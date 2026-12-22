package cz.hnizdil.callrecorder.settings

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretCipher {
    /** [aad] = pole, ke kterému text patří; přesunutý jinam se nedešifruje. */
    fun encrypt(plain: String, aad: String = DEFAULT_AAD): String
    /** null, když text nejde dešifrovat (poškozený, z jiného pole, nebo už klíč v telefonu není). */
    fun decrypt(stored: String, aad: String = DEFAULT_AAD): String?

    companion object {
        const val DEFAULT_AAD = "cz.hnizdil.callrecorder.secret.v1"
    }
}

/**
 * AES-GCM; uložená podoba je Base64 z inicializačního vektoru a šifrovaného textu. Texty ze starších verzí nejsou
 * svázané s polem a přečtou se taky; starší verze ale nové texty nepřečte.
 */
open class AesGcmCipher(private val key: () -> SecretKey) : SecretCipher {
    override fun encrypt(plain: String, aad: String): String = encryptWith(key(), plain, aad)

    override fun decrypt(stored: String, aad: String): String? = try {
        decryptWith(key(), stored, aad)
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: ProviderException) {
        null // tak hlásí potíže Android Keystore
    } catch (e: IllegalArgumentException) {
        null
    }

    protected fun encryptWith(secretKey: SecretKey, plain: String, aad: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey) }
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()))
    }

    protected fun decryptWith(secretKey: SecretKey, stored: String, aad: String): String {
        val bytes = Base64.getDecoder().decode(stored)
        require(bytes.size > IV_SIZE)
        return try {
            open(secretKey, bytes, aad)
        } catch (e: AEADBadTagException) {
            if (aad.isEmpty()) throw e
            open(secretKey, bytes, "")
        }
    }

    private fun open(secretKey: SecretKey, bytes: ByteArray, aad: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, bytes, 0, IV_SIZE))
        if (aad.isNotEmpty()) cipher.updateAAD(aad.toByteArray())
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

    override fun encrypt(plain: String, aad: String): String {
        val current = getKey()
        return try {
            encryptWith(current, plain, aad)
        } catch (e: GeneralSecurityException) {
            invalidate(current)
            encryptWith(getKey(), plain, aad)
        } catch (e: ProviderException) {
            invalidate(current)
            encryptWith(getKey(), plain, aad)
        }
    }

    override fun decrypt(stored: String, aad: String): String? {
        val current = try {
            getKey()
        } catch (e: GeneralSecurityException) {
            return null
        } catch (e: ProviderException) {
            return null
        }
        return try {
            decryptWith(current, stored, aad)
        } catch (e: GeneralSecurityException) {
            retryDecrypt(current, stored, aad)
        } catch (e: ProviderException) {
            retryDecrypt(current, stored, aad)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun retryDecrypt(failed: SecretKey, stored: String, aad: String): String? {
        invalidate(failed)
        return try {
            decryptWith(getKey(), stored, aad)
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
