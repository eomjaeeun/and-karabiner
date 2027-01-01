package dev.andkarabiner.adb

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over edwards25519, compatible with BoringSSL's `SPAKE2_CTX`, which Android's wireless debugging uses to turn
 * the six digit pairing code into a shared key. Written from the description in BoringSSL's spake25519.cc.
 *
 * Not constant time. That is acceptable here: it runs once per pairing, against the phone itself, with a one-time code.
 */
class Spake2(
    private val client: Boolean,
    clientName: ByteArray,
    serverName: ByteArray,
    password: ByteArray,
    random: SecureRandom = SecureRandom(),
) {
    private val names = listOf(clientName, serverName)
    private val passwordHash = sha512(password)
    // A multiple of the group order is added until the scalar is divisible by eight, as BoringSSL does.
    private val passwordScalar = generateSequence(littleEndian(passwordHash).mod(L)) { it + L }.first { it.mod(EIGHT).signum() == 0 }
    private val secret = littleEndian(ByteArray(64).also(random::nextBytes)).mod(L) * EIGHT

    val message: ByteArray = (BASE * secret + (if (client) M else N) * passwordScalar).encode()

    /** Returns the 64 byte key, or null when [theirs] is not a valid point. */
    fun process(theirs: ByteArray): ByteArray? {
        val point = Point.decode(theirs) ?: return null
        val shared = (point + -((if (client) N else M) * passwordScalar)) * secret
        val sha = MessageDigest.getInstance("SHA-512")
        val messages = if (client) listOf(message, theirs) else listOf(theirs, message)
        for (part in names + messages + listOf(shared.encode(), passwordHash)) {
            sha.update(ByteArray(8) { (part.size.toLong() ushr (8 * it)).toByte() })
            sha.update(part)
        }
        return sha.digest()
    }

    /** Extended coordinates: x = X/Z, y = Y/Z, xy = T/Z. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {
        operator fun plus(o: Point): Point {
            val a = (y - x) * (o.y - o.x) % P
            val b = (y + x) * (o.y + o.x) % P
            val c = t * TWO * D % P * o.t % P
            val d = z * TWO * o.z % P
            val e = b - a
            val f = d - c
            val g = d + c
            val h = b + a
            return Point((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
        }

        operator fun unaryMinus() = Point((-x).mod(P), y, z, (-t).mod(P))

        operator fun times(n: BigInteger): Point {
            var result = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
            for (i in n.bitLength() - 1 downTo 0) {
                result += result
                if (n.testBit(i)) result += this
            }
            return result
        }

        fun encode(): ByteArray {
            val inverse = z.modInverse(P)
            val out = toLittleEndian(y * inverse % P)
            if ((x * inverse % P).testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }

        companion object {
            fun decode(bytes: ByteArray): Point? {
                if (bytes.size != 32) return null
                val odd = bytes[31].toInt() and 0x80 != 0
                val y = littleEndian(bytes.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() })
                if (y >= P) return null
                val y2 = y * y % P
                val x2 = (y2 - BigInteger.ONE) * (D * y2 + BigInteger.ONE).modInverse(P) % P
                var x = x2.mod(P).modPow((P + BigInteger.valueOf(3)) / EIGHT, P)
                if ((x * x - x2).mod(P).signum() != 0) x = x * SQRT_MINUS_ONE % P
                if ((x * x - x2).mod(P).signum() != 0) return null
                if (x.testBit(0) != odd) x = (P - x).mod(P)
                return Point(x, y, BigInteger.ONE, x * y % P)
            }
        }
    }

    private companion object {
        val TWO: BigInteger = BigInteger.TWO
        val EIGHT: BigInteger = BigInteger.valueOf(8)
        val P: BigInteger = TWO.pow(255) - BigInteger.valueOf(19)
        val L: BigInteger = TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")
        val D: BigInteger = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        val SQRT_MINUS_ONE: BigInteger = TWO.modPow((P - BigInteger.ONE) / BigInteger.valueOf(4), P)
        val BASE = point("5866666666666666666666666666666666666666666666666666666666666666")
        val M = point("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        val N = point("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

        fun point(hex: String) = Point.decode(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())!!
        fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)
        fun littleEndian(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())
        fun toLittleEndian(n: BigInteger): ByteArray = ByteArray(32) { n.shiftRight(8 * it).toByte() }
    }
}
