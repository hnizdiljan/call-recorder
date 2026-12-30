package cz.hnizdil.callrecorder.direct

import android.annotation.SuppressLint
import android.net.ssl.SSLSockets
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import cz.hnizdil.callrecorder.i18n.tr
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** Klíč, kterým se aplikace hlásí ladění v telefonu. Žije v Android Keystore a nejde z telefonu vyčíst. */
object AdbKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "adb-direct"
    private const val CONNECT_TIMEOUT_MS = 3_000
    private const val READ_TIMEOUT_MS = 15_000
    /** Začátek zápisu DigestInfo pro SHA-1 podle PKCS #1. */
    private val SHA1_HEADER = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

    private fun entry(): KeyStore.PrivateKeyEntry {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            // Podpis pro TLS připravuje Conscrypt sám a od klíče chce jen holou operaci RSA.
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEYSTORE).apply { initialize(spec) }.generateKeyPair()
        }
        return store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
    }

    /** Veřejný klíč, jak si ho ladění ukládá; jméno se ukáže v seznamu spárovaných zařízení. */
    fun publicKey(): ByteArray = encode(entry().certificate.publicKey as RSAPublicKey, "Call Recorder")

    fun connect(port: Int) = Socket().apply {
        soTimeout = READ_TIMEOUT_MS
        connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), CONNECT_TIMEOUT_MS)
    }

    fun tls(socket: Socket): SSLSocket {
        val entry = entry()
        val context = SSLContext.getInstance("TLSv1.3")
        context.init(arrayOf(OurKey(entry.privateKey, entry.certificate as X509Certificate)), arrayOf(AnyServer), null)
        return (context.socketFactory.createSocket(socket, "localhost", socket.port, true) as SSLSocket).apply { startHandshake() }
    }

    /** Podpis výzvy, kterou se ladění na pevném portu ptá na klíč. */
    fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(entry().privateKey)
        update(digestInfo(token))
        sign()
    }

    /** Ladění výzvu považuje za hotový otisk SHA-1; podpis bez otisku si jeho hlavičku sám nedoplní. */
    internal fun digestInfo(token: ByteArray): ByteArray = SHA1_HEADER + token

    /** Otisk TLS spojení; párování jím ověří, že mezi stranami nikdo není. */
    fun channelSecret(socket: SSLSocket): ByteArray =
        SSLSockets.exportKeyingMaterial(socket, "adb-label\u0000", null, 64) ?: throw IOException(tr("Spojení nejde ověřit"))

    /** Formát adb: délka a předpočítané hodnoty pro násobení, čísla od nejnižšího bajtu. */
    internal fun encode(key: RSAPublicKey, name: String): ByteArray {
        val size = 256
        val word = BigInteger.ONE.shiftLeft(32)
        fun ByteBuffer.putNumber(n: BigInteger) { for (i in 0 until size) put(n.shiftRight(8 * i).toByte()) }
        val data = ByteBuffer.allocate(size * 2 + 12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(size / 4).putInt((word - key.modulus.modInverse(word)).toInt())
        data.putNumber(key.modulus)
        data.putNumber(BigInteger.ONE.shiftLeft(size * 16).mod(key.modulus))
        data.putInt(key.publicExponent.toInt())
        return Base64.getEncoder().encode(data.array()) + " $name\u0000".toByteArray()
    }

    private class OurKey(private val key: PrivateKey, private val certificate: X509Certificate) : X509ExtendedKeyManager() {
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = null
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
    }

    /**
     * Ladění se hlásí pokaždé novým certifikátem, který nejde ověřit. Spojení nikdy neopouští telefon a párování
     * ověří druhou stranu kódem; pomocník navíc dostává při každém spuštění nový klíč.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AnyServer : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}
