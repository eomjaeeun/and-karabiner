package dev.andkarabiner.app.direct

import android.annotation.SuppressLint
import dev.andkarabiner.adb.AdbKey
import dev.andkarabiner.adb.PairingCipher
import dev.andkarabiner.adb.Spake2
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt

/** As much of an adb client as it takes to pair with this phone's own wireless debugging and run one command. */
class AdbClient(private val key: AdbKey) {
    private val tls: SSLContext = SSLContext.getInstance("TLSv1.3", Conscrypt.newProvider()).apply {
        init(arrayOf(OneKey(key)), arrayOf(NoCheck), SecureRandom())
    }

    /** Registers our key with the phone. [port] and [code] are on screen while the pairing dialog is open. */
    fun pair(port: Int, code: String) {
        connect(port).use { plain ->
            (tls.socketFactory.createSocket(plain, HOST, port, true) as SSLSocket).use { socket ->
                socket.startHandshake()
                // adb passes the label with its terminating zero.
                val binding = Conscrypt.exportKeyingMaterial(socket, "adb-label\u0000", null, 64)
                val input = DataInputStream(socket.inputStream)
                val output = socket.outputStream

                val exchange = Spake2(
                    client = true, "adb pair client\u0000".toByteArray(), "adb pair server\u0000".toByteArray(), code.toByteArray() + binding,
                )
                output.packet(SPAKE2_MESSAGE, exchange.message)
                val cipher = PairingCipher(exchange.process(input.packet(SPAKE2_MESSAGE)) ?: throw IOException("bad pairing message"))

                val info = ByteArray(PEER_INFO_SIZE)
                // Type 0: an RSA public key.
                (key.adbPublicKey("andkarabiner") + "\u0000").toByteArray().copyInto(info, 1)
                output.packet(PEER_INFO, cipher.encrypt(info))
                // With a wrong code the phone hangs up here, or its answer does not decrypt.
                cipher.decrypt(input.packet(PEER_INFO))
            }
        }
    }

    private fun OutputStream.packet(type: Int, data: ByteArray) {
        write(ByteBuffer.allocate(6 + data.size).put(1).put(type.toByte()).putInt(data.size).put(data).array())
        flush()
    }

    private fun DataInputStream.packet(type: Int): ByteArray {
        val version = readUnsignedByte()
        val actual = readUnsignedByte()
        val size = readInt()
        if (version != 1 || actual != type || size !in 1..2 * PEER_INFO_SIZE) throw IOException("unexpected pairing packet $version/$actual/$size")
        return ByteArray(size).also(::readFully)
    }

    /** Runs [command] in adb's shell and returns what it prints. */
    fun shell(port: Int, command: String): String = connect(port).use { plain ->
        val first = Channel(plain)
        first.send(CNXN, VERSION, MAX_DATA, "host::features=shell_v2,cmd\u0000".toByteArray())
        if (first.receive().command != STLS) throw IOException("this port is not wireless debugging")
        first.send(STLS, TLS_VERSION, 0)
        (tls.socketFactory.createSocket(plain, HOST, port, true) as SSLSocket).use { socket ->
            socket.startHandshake()
            val channel = Channel(socket)
            // Closed without an answer when the phone does not know our key.
            if (channel.receive().command != CNXN) throw IOException("not connected")
            channel.send(OPEN, 1, 0, "shell:$command\u0000".toByteArray())
            val output = ByteArrayOutputStream()
            while (true) {
                val message = channel.receive()
                when (message.command) {
                    WRTE -> {
                        output.write(message.data)
                        channel.send(OKAY, 1, message.arg0)
                    }
                    CLSE -> break
                }
            }
            output.toString()
        }
    }

    private fun connect(port: Int) = Socket().apply {
        connect(InetSocketAddress(HOST, port), 5000)
        soTimeout = 15_000
        tcpNoDelay = true
    }

    private class Message(val command: Int, val arg0: Int, val data: ByteArray)

    private class Channel(socket: Socket) {
        private val input = DataInputStream(socket.inputStream)
        private val output = socket.outputStream

        fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
            val buffer = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
            buffer.putInt(data.sumOf { it.toInt() and 0xff }).putInt(command.inv()).put(data)
            output.write(buffer.array())
            output.flush()
        }

        fun receive(): Message {
            val header = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            val size = header.getInt(12)
            if (header.getInt(20) != header.getInt(0).inv() || size !in 0..MAX_DATA) throw IOException("broken adb message")
            return Message(header.getInt(0), header.getInt(4), ByteArray(size).also(input::readFully))
        }
    }

    private class OneKey(private val key: AdbKey) : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(key.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = key.privateKey
    }

    /**
     * The phone's certificate is self-signed and there is nothing to check it against; adb itself does not either. We only
     * ever connect to this phone, and pairing proves both sides know the code.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object NoCheck : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val ALIAS = "adb"
        const val SPAKE2_MESSAGE = 0
        const val PEER_INFO = 1
        const val PEER_INFO_SIZE = 8192

        const val VERSION = 0x01000001
        const val TLS_VERSION = 0x01000000
        const val MAX_DATA = 256 * 1024
        val CNXN = command("CNXN")
        val STLS = command("STLS")
        val OPEN = command("OPEN")
        val OKAY = command("OKAY")
        val WRTE = command("WRTE")
        val CLSE = command("CLSE")

        fun command(name: String) = ByteBuffer.wrap(name.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
    }
}
