package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.i18n.tr
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Domluva aplikace s pomocníkem přes místní loopback spojení (127.0.0.1).
 * Na Androidu 14+ SELinux nepovoluje běžné aplikaci připojit se k Unix socketu uživatele shell,
 * proto obě strany přes 127.0.0.1 nejdřív vzájemně prokážou (v konstantním čase), že znají tajný
 * klíč předaný přes stdin; samotný klíč se po spojení neposílá.
 */
object DirectProtocol {
    const val SAMPLE_RATE = 16_000
    /** Zvyšuje se, když se změní domluva; aplikace pak starého pomocníka nahradí. */
    private const val VERSION = 1
    private const val NONCE = 16
    private const val MAC = 32

    /** Nové příkazy jen na konec; starší pomocník na neznámý neodpoví a zavře spojení. */
    enum class Command { PING, RECORD, QUIT, ALLOW_DEBUGGING, REVOKE_DEBUGGING }

    /** Strana aplikace: ověří pomocníka a předá mu příkaz. */
    fun request(input: DataInputStream, output: DataOutputStream, key: ByteArray, command: Command) {
        val mine = nonce()
        output.writeByte(VERSION); output.write(mine); output.flush()
        val theirs = ByteArray(NONCE).also(input::readFully)
        val proof = ByteArray(MAC).also(input::readFully)
        if (!MessageDigest.isEqual(proof, mac(key, "pomocnik", mine, theirs, 0))) throw IOException(tr("Na portu pomocníka odpovídá něco jiného"))
        output.write(mac(key, "aplikace", mine, theirs, command.ordinal)); output.writeByte(command.ordinal); output.flush()
        if (input.readByte().toInt() != 0) throw IOException(input.readUTF())
    }

    /** Strana pomocníka: vrátí příkaz, nebo null, když se druhá strana neprokázala. Odpovídá se [accept] nebo [refuse]. */
    fun receive(input: DataInputStream, output: DataOutputStream, key: ByteArray): Command? {
        if (input.readByte().toInt() != VERSION) return null
        val theirs = ByteArray(NONCE).also(input::readFully)
        val mine = nonce()
        output.write(mine); output.write(mac(key, "pomocnik", theirs, mine, 0)); output.flush()
        val proof = ByteArray(MAC).also(input::readFully)
        val command = input.readByte().toInt()
        if (!MessageDigest.isEqual(proof, mac(key, "aplikace", theirs, mine, command))) return null
        return Command.entries.getOrNull(command)
    }

    fun accept(output: DataOutputStream) { output.writeByte(0); output.flush() }

    fun refuse(output: DataOutputStream, reason: String) { output.writeByte(1); output.writeUTF(reason); output.flush() }

    private fun nonce() = ByteArray(NONCE).also(SecureRandom()::nextBytes)

    private fun mac(key: ByteArray, who: String, app: ByteArray, helper: ByteArray, command: Int): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            update(who.toByteArray()); update(app); update(helper); update(command.toByte())
            doFinal()
        }
}
