package dev.andkarabiner.adb

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** The identity the phone remembers after pairing: an RSA key, and a self-signed certificate for it because TLS wants one. */
class AdbKey private constructor(val privateKey: PrivateKey, private val publicKey: RSAPublicKey) {
    /** PKCS #8, for [load]. */
    val encoded: ByteArray get() = privateKey.encoded

    val certificate: X509Certificate by lazy { selfSign(privateKey, publicKey) }

    /** The key as a line of adb's `adb_keys` file. */
    fun adbPublicKey(name: String): String {
        val n = publicKey.modulus
        val word = BigInteger.ONE.shiftLeft(32)
        val buffer = ByteBuffer.allocate(12 + 2 * BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(BYTES / 4)
        buffer.putInt((word - n.mod(word).modInverse(word)).toInt())
        buffer.put(littleEndian(n))
        buffer.put(littleEndian(BigInteger.ONE.shiftLeft(2 * 8 * BYTES).mod(n)))
        buffer.putInt(publicKey.publicExponent.toInt())
        return Base64.getEncoder().encodeToString(buffer.array()) + " " + name
    }

    private fun littleEndian(n: BigInteger) = ByteArray(BYTES) { n.shiftRight(8 * it).toByte() }

    companion object {
        private const val BYTES = 256

        fun generate(): AdbKey {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(8 * BYTES) }.generateKeyPair()
            return AdbKey(pair.private, pair.public as RSAPublicKey)
        }

        fun load(encoded: ByteArray): AdbKey {
            val factory = KeyFactory.getInstance("RSA")
            val private = factory.generatePrivate(PKCS8EncodedKeySpec(encoded)) as RSAPrivateCrtKey
            return AdbKey(private, factory.generatePublic(RSAPublicKeySpec(private.modulus, private.publicExponent)) as RSAPublicKey)
        }

        private fun selfSign(privateKey: PrivateKey, publicKey: PublicKey): X509Certificate {
            // sha256WithRSAEncryption, and commonName = "andkarabiner"
            val algorithm = der(0x30, der(0x06, hex("2a864886f70d01010b")), der(0x05))
            val name = der(0x30, der(0x31, der(0x30, der(0x06, hex("550403")), der(0x0c, "andkarabiner".toByteArray()))))
            val validity = der(0x30, der(0x17, "200101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray()))
            val body = der(
                0x30, der(0xa0, der(0x02, byteArrayOf(2))), der(0x02, byteArrayOf(1)), algorithm, name, validity, name, publicKey.encoded,
            )
            val signature = Signature.getInstance("SHA256withRSA").run { initSign(privateKey); update(body); sign() }
            val certificate = der(0x30, body, algorithm, der(0x03, byteArrayOf(0), signature))
            return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate
        }

        private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val size = parts.sumOf { it.size }
            val length = when {
                size < 0x80 -> byteArrayOf(size.toByte())
                size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
                else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
            }
            return parts.fold(byteArrayOf(tag.toByte()) + length) { all, part -> all + part }
        }
    }
}
