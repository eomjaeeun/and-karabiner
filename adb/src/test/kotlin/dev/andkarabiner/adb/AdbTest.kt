package dev.andkarabiner.adb

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AdbTest {
    private fun side(client: Boolean, code: String) =
        Spake2(client, "client\u0000".toByteArray(), "server\u0000".toByteArray(), code.toByteArray())

    @Test fun `both sides get the same key`() = repeat(8) {
        val client = side(true, "123456")
        val server = side(false, "123456")
        assertArrayEquals(client.process(server.message), server.process(client.message))
    }

    @Test fun `another code gives another key`() {
        val client = side(true, "123456")
        val server = side(false, "123457")
        assertFalse(client.process(server.message).contentEquals(server.process(client.message)))
    }

    @Test fun `rejects what is not a point`() = assertNull(side(true, "1").process(ByteArray(32) { 2 }))

    @Test fun `cipher round trip`() {
        val a = PairingCipher(ByteArray(64) { 7 })
        val b = PairingCipher(ByteArray(64) { 7 })
        for (text in listOf("one", "two")) assertEquals(text, b.decrypt(a.encrypt(text.toByteArray())).decodeToString())
    }

    @Test fun `certificate and key survive storing`() {
        val key = AdbKey.generate()
        key.certificate.verify(key.certificate.publicKey)
        val loaded = AdbKey.load(key.encoded)
        assertEquals(key.adbPublicKey("x"), loaded.adbPublicKey("x"))
        assertEquals(524, Base64.getDecoder().decode(loaded.adbPublicKey("x").substringBefore(' ')).size)
    }
}
