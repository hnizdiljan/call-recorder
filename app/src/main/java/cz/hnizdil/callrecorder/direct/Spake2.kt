package cz.hnizdil.callrecorder.direct

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 nad edwards25519 ve stejné podobě, jakou používá párování adb (BoringSSL, spake25519.cc): obě strany
 * znají krátký kód a dohodnou se z něj na silném klíči. Používá se jednou při párování telefonu se sebou samým,
 * proto stačí jednoduchý výpočet bez ochrany proti měření času.
 */
class Spake2(
    private val role: Role,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    password: ByteArray,
    random: SecureRandom = SecureRandom(),
) {
    enum class Role { CLIENT, SERVER }

    private val passwordHash = sha512(password)
    private val passwordScalar = clearCofactor(Ed25519.scalar(passwordHash))
    private val privateKey = Ed25519.scalar(ByteArray(64).also(random::nextBytes)).shiftLeft(3)

    /** Zpráva pro druhou stranu. */
    val message: ByteArray = (Ed25519.BASE * privateKey + mask(role) * passwordScalar).encode()

    /** Společný klíč (64 bajtů); null, když zpráva není bod křivky. Jiný kód dá jiný klíč. */
    fun key(theirMessage: ByteArray): ByteArray? {
        val point = Ed25519.decode(theirMessage) ?: return null
        val other = if (role == Role.CLIENT) Role.SERVER else Role.CLIENT
        val shared = ((point + -(mask(other) * passwordScalar)) * privateKey).encode()
        val client = role == Role.CLIENT
        val sha = MessageDigest.getInstance("SHA-512")
        listOf(
            if (client) myName else theirName, if (client) theirName else myName,
            if (client) message else theirMessage, if (client) theirMessage else message,
            shared, passwordHash,
        ).forEach { part ->
            sha.update(ByteArray(8) { i -> (part.size.toLong() ushr (8 * i)).toByte() })
            sha.update(part)
        }
        return sha.digest()
    }

    private fun mask(role: Role) = if (role == Role.CLIENT) M else N

    private companion object {
        val M = Ed25519.decode("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e".hexToByteArray())!!
        val N = Ed25519.decode("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778".hexToByteArray())!!

        fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

        /** Přičte násobky řádu, aby byl výsledek dělitelný osmi; stejně to dělá BoringSSL. */
        fun clearCofactor(scalar: BigInteger): BigInteger = (0..2).fold(scalar) { s, bit ->
            if (s.testBit(bit)) s + Ed25519.ORDER.shiftLeft(bit) else s
        }
    }
}

/** Body křivky edwards25519 v rozšířených souřadnicích. */
internal object Ed25519 {
    private val P: BigInteger = BigInteger.TWO.pow(255) - BigInteger.valueOf(19)
    val ORDER: BigInteger = BigInteger.TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")
    private val D: BigInteger = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.TWO.modPow((P - BigInteger.ONE).shiftRight(2), P)
    val BASE: Point = decode(ByteArray(32) { if (it == 0) 0x58 else 0x66 })!!

    class Point(private val x: BigInteger, private val y: BigInteger, private val z: BigInteger, private val t: BigInteger) {
        operator fun plus(o: Point): Point {
            val a = ((y - x) * (o.y - o.x)).mod(P)
            val b = ((y + x) * (o.y + o.x)).mod(P)
            val c = (t * o.t * D.shiftLeft(1)).mod(P)
            val d = (z * o.z).shiftLeft(1).mod(P)
            val (e, f, g, h) = listOf(b - a, d - c, d + c, b + a)
            return Point((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
        }

        operator fun unaryMinus() = Point(x.negate().mod(P), y, z, t.negate().mod(P))

        operator fun times(scalar: BigInteger): Point {
            var result = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
            for (bit in scalar.bitLength() - 1 downTo 0) {
                result += result
                if (scalar.testBit(bit)) result += this
            }
            return result
        }

        fun encode(): ByteArray {
            val inverse = z.modInverse(P)
            val out = littleEndian((y * inverse).mod(P))
            if ((x * inverse).mod(P).testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }
    }

    fun decode(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        val y = number(bytes).clearBit(255)
        val square = (y * y).mod(P)
        val x2 = ((square - BigInteger.ONE) * (D * square + BigInteger.ONE).modInverse(P)).mod(P)
        var x = x2.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
        if ((x * x - x2).mod(P).signum() != 0) x = (x * SQRT_M1).mod(P)
        if ((x * x - x2).mod(P).signum() != 0) return null
        if (x.testBit(0) != (bytes[31].toInt() and 0x80 != 0)) x = x.negate().mod(P)
        return Point(x, y, BigInteger.ONE, (x * y).mod(P))
    }

    /** 64 bajtů zmenšených na číslo menší než řád. */
    fun scalar(bytes: ByteArray): BigInteger = number(bytes).mod(ORDER)

    private fun number(littleEndian: ByteArray) = BigInteger(1, littleEndian.reversedArray())
    private fun littleEndian(n: BigInteger): ByteArray = ByteArray(32) { n.shiftRight(8 * it).toByte() }
}
