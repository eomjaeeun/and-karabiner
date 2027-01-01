package dev.andkarabiner.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** AES-128-GCM with a key derived from the SPAKE2 result, as in adb's pairing_auth. Each direction counts its own messages. */
class PairingCipher(keyMaterial: ByteArray) {
    private val key: SecretKeySpec
    private var sent = 0L
    private var received = 0L

    init {
        // HKDF-SHA256 without salt; one block is enough for 16 bytes.
        val pseudoRandomKey = hmac(ByteArray(32), keyMaterial)
        key = SecretKeySpec(hmac(pseudoRandomKey, "adb pairing_auth aes-128-gcm key".toByteArray() + 1).copyOf(16), "AES")
    }

    fun encrypt(data: ByteArray): ByteArray = run(Cipher.ENCRYPT_MODE, sent++, data)

    fun decrypt(data: ByteArray): ByteArray = run(Cipher.DECRYPT_MODE, received++, data)

    private fun run(mode: Int, count: Long, data: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(count).array()
        return Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, key, GCMParameterSpec(128, nonce)); doFinal(data) }
    }

    private fun hmac(key: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
}
