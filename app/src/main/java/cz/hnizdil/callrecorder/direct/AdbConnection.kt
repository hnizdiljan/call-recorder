package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.i18n.tr
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Telefon náš klíč nezná (nebo už zapomněl), je potřeba nové párování. */
class NotPaired : IOException(tr("Telefon aplikaci nezná, spárujte ji znovu"))

/** Nejmenší klient adb: po přihlášení spustí v telefonu jeden příkaz a vrátí jeho výstup. */
class AdbConnection private constructor(private var input: InputStream, private var output: OutputStream) : Closeable {
    private class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    /**
     * Spustí příkaz a čeká, než skončí nebo než jeho výstup splní [until]. [input] dostane příkaz na standardní
     * vstup: na rozdíl od textu příkazu ho adbd nezapisuje do systémového logu, hodí se proto pro tajemství.
     */
    fun shell(command: String, input: ByteArray? = null, until: (String) -> Boolean = { false }): String = run("shell:$command", input, until)

    /** Služba, kterou ladění provede samo, bez příkazové řádky. */
    fun service(name: String): String = run(name, null) { false }

    private fun run(service: String, input: ByteArray?, until: (String) -> Boolean): String {
        send(OPEN, LOCAL_ID, 0, "$service\u0000".toByteArray())
        val out = ByteArrayOutputStream()
        var pending = input
        while (true) {
            val message = receive()
            when (message.command) {
                WRITE -> {
                    out.write(message.data)
                    send(OKAY, LOCAL_ID, message.arg0)
                    if (until(out.toString())) { send(CLOSE, LOCAL_ID, message.arg0); return out.toString() }
                }
                CLOSE -> return out.toString()
                // První OKAY potvrzuje otevření a nese číslo proudu v telefonu; teprve pak jde psát.
                OKAY -> pending?.let { send(WRITE, LOCAL_ID, message.arg0, it); pending = null }
                else -> throw IOException(tr("Nečekaná odpověď ladění"))
            }
        }
    }

    override fun close() { input.close(); output.close() }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv())
        output.write(header.array() + data)
        output.flush()
    }

    private fun receive(): Message {
        val from = DataInputStream(input)
        val header = ByteBuffer.wrap(ByteArray(HEADER).also(from::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val (command, arg0, arg1, size) = List(4) { header.getInt() }
        header.getInt()
        if (header.getInt() != command.inv() || size !in 0..MAX_DATA) throw IOException(tr("Nečitelná odpověď ladění"))
        return Message(command, arg0, arg1, ByteArray(size).also(from::readFully))
    }

    companion object {
        private const val CONNECT = 0x4e584e43
        private const val START_TLS = 0x534c5453
        private const val AUTH = 0x48545541
        private const val TOKEN = 1
        private const val SIGNATURE = 2
        /** Délka výzvy, kterou ladění posílá; nic jiného se nepodepíše. */
        private const val TOKEN_BYTES = 20
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val WRITE = 0x45545257
        private const val CLOSE = 0x45534c43
        private const val VERSION = 0x01000001
        private const val TLS_VERSION = 0x01000000
        private const val MAX_DATA = 1 shl 20
        private const val HEADER = 24
        private const val LOCAL_ID = 1

        /**
         * Bezdrátové ladění chce TLS: [startTls] do něj spojení zabalí s naším klíčem a vrátí nové proudy.
         * Pevný port TLS nenabízí a pošle místo něj výzvu, kterou podepíše [sign]. Null = podpis tu nikdo chtít nemá:
         * kdo o něj na bezdrátovém portu žádá, není ladění telefonu.
         */
        fun open(
            input: InputStream, output: OutputStream, sign: ((ByteArray) -> ByteArray)?, startTls: () -> Pair<InputStream, OutputStream>,
        ): AdbConnection {
            val adb = AdbConnection(input, output)
            adb.send(CONNECT, VERSION, MAX_DATA, "host::\u0000".toByteArray())
            val offer = adb.receive()
            if (sign != null && offer.command == AUTH && offer.arg0 == TOKEN && offer.data.size == TOKEN_BYTES) {
                adb.send(AUTH, SIGNATURE, 0, sign(offer.data))
                // Neznámý klíč ladění odmítne novou výzvou.
                if (adb.receive().command != CONNECT) throw NotPaired()
                return adb
            }
            if (offer.command != START_TLS) throw IOException(tr("Ladění nenabízí bezpečné spojení"))
            adb.send(START_TLS, TLS_VERSION, 0)
            startTls().let { (i, o) -> adb.input = i; adb.output = o }
            // Neznámý klíč adb odmítne až po navázání TLS zavřením spojení.
            val answer = try { adb.receive() } catch (e: IOException) { throw NotPaired() }
            if (answer.command != CONNECT) throw NotPaired()
            return adb
        }
    }
}
