package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.i18n.tr
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Kód z obrazovky telefonu nesouhlasí. */
class WrongPairingCode : IOException(tr("Kód nesouhlasí"))

/**
 * Párování adb: z kódu vznikne přes [Spake2] společný klíč a strany si jím zašifrované pošlou, kdo jsou.
 * Telefon si pak náš veřejný klíč zapamatuje. Běží uvnitř TLS spojení.
 */
object AdbPairing {
    private const val VERSION = 1
    private const val SPAKE2_MESSAGE = 0
    private const val PEER_INFO = 1
    private const val PEER_INFO_SIZE = 8192
    private const val RSA_PUBLIC_KEY: Byte = 0
    private const val GCM_TAG = 16
    private val CLIENT = "adb pair client\u0000".toByteArray()
    private val SERVER = "adb pair server\u0000".toByteArray()

    /** [secret]: kód a klíčový materiál TLS spojení za sebou. [publicKey]: klíč ve tvaru pro adb. */
    fun run(input: InputStream, output: OutputStream, secret: ByteArray, publicKey: ByteArray) =
        exchange(input, output, Spake2(Spake2.Role.CLIENT, CLIENT, SERVER, secret), publicKey)

    /** Protistrana, jakou je adb v telefonu; potřebují ji jen testy. */
    internal fun serve(input: InputStream, output: OutputStream, secret: ByteArray, publicKey: ByteArray) =
        exchange(input, output, Spake2(Spake2.Role.SERVER, SERVER, CLIENT, secret), publicKey)

    private fun exchange(input: InputStream, output: OutputStream, spake: Spake2, publicKey: ByteArray): ByteArray {
        val from = DataInputStream(input)
        val to = DataOutputStream(output)
        to.send(SPAKE2_MESSAGE, spake.message)
        val shared = spake.key(from.receive(SPAKE2_MESSAGE)) ?: throw IOException(tr("Telefon poslal nečitelnou odpověď"))
        val key = SecretKeySpec(hkdf(shared), "AES")
        val info = ByteArray(PEER_INFO_SIZE).also { it[0] = RSA_PUBLIC_KEY; publicKey.copyInto(it, 1) }
        to.send(PEER_INFO, gcm(Cipher.ENCRYPT_MODE, key, info))
        // Při špatném kódu adb spojení bez vysvětlení zavře.
        val answer = try { from.receive(PEER_INFO) } catch (e: IOException) { throw WrongPairingCode() }
        return try { gcm(Cipher.DECRYPT_MODE, key, answer) } catch (e: AEADBadTagException) { throw WrongPairingCode() }
    }

    private fun DataOutputStream.send(type: Int, payload: ByteArray) {
        writeByte(VERSION); writeByte(type); writeInt(payload.size); write(payload); flush()
    }

    private fun DataInputStream.receive(type: Int): ByteArray {
        if (readByte().toInt() != VERSION || readByte().toInt() != type) throw IOException(tr("Nečekaná odpověď při párování"))
        val size = readInt()
        if (size !in 1..PEER_INFO_SIZE + GCM_TAG) throw IOException(tr("Nečekaná odpověď při párování"))
        return ByteArray(size).also(::readFully)
    }

    /** Každý směr posílá jedinou zprávu, pořadové číslo v inicializačním vektoru je tedy vždy nula. */
    private fun gcm(mode: Int, key: SecretKeySpec, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(8 * GCM_TAG, ByteArray(12))) }.doFinal(data)

    private fun hkdf(secret: ByteArray): ByteArray {
        fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
        return hmac(hmac(ByteArray(32), secret), "adb pairing_auth aes-128-gcm key".toByteArray() + 1).copyOf(16)
    }
}
