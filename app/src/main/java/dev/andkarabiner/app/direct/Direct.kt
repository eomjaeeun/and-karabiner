package dev.andkarabiner.app.direct

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.andkarabiner.adb.AdbKey
import dev.andkarabiner.app.EventLog
import dev.andkarabiner.app.Keyboards
import dev.andkarabiner.app.Store
import java.io.File
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/** The app's side of [Server]: pairs with wireless debugging, starts the server and keeps it supplied with the rules. */
object Direct {
    enum class Status { OFF, WORKING, ON }

    enum class Problem { NO_WIFI, NO_PAIRING_PORT, WRONG_CODE, NO_DEBUGGING, NOT_PAIRED, NOT_STARTED }

    data class Taken(val name: String, val active: Boolean, val problem: String?)

    var status by mutableStateOf(Status.OFF)
        private set
    var problem by mutableStateOf<Problem?>(null)
        private set
    /** Technical cause of [problem]. */
    var detail by mutableStateOf<String?>(null)
        private set
    var keyboards by mutableStateOf<List<Taken>>(emptyList())
        private set
    var paired by mutableStateOf(false)
        private set
    /** Whether the user wants it on; it is then started again when possible. */
    var wanted by mutableStateOf(false)
        private set
    var startsAfterReboot by mutableStateOf(false)
        private set

    private lateinit var context: Context
    private lateinit var file: File
    private lateinit var keyFile: File
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var port = 0
    private var token = ""
    @Volatile private var connection: Connection? = null

    /** Call on the main thread before anything else. Connects to a server that is still running. */
    fun init(context: Context) {
        if (::context.isInitialized) return
        this.context = context.applicationContext
        // Not backed up: the key opens this phone only.
        file = File(context.noBackupFilesDir, "direct.json")
        keyFile = File(context.noBackupFilesDir, "adbkey")
        runCatching {
            val saved = JSONObject(file.readText())
            port = saved.getInt("port")
            token = saved.getString("token")
            paired = saved.getBoolean("paired")
            wanted = saved.getBoolean("wanted")
            startsAfterReboot = saved.getBoolean("startsAfterReboot")
        }
        Store.addListener { connection?.send(config()) }
        if (wanted) worker.execute { connect(tries = 1) }
    }

    private fun save() = file.writeText(
        JSONObject().put("port", port).put("token", token).put("paired", paired).put("wanted", wanted)
            .put("startsAfterReboot", startsAfterReboot).toString(),
    )

    // ---- Actions ----

    /** Uses the code from the system's pairing dialog, which has to be open still; then starts. */
    fun pair(code: String, done: () -> Unit = {}) = work(done) {
        val pairingPort = WirelessDebugging.findPort(context, WirelessDebugging.PAIRING, 8000) ?: fail(Problem.NO_PAIRING_PORT)
        pairAt(pairingPort, code)
        startNow()
    }

    private fun pairAt(pairingPort: Int, code: String) {
        runCatching { AdbClient(key()).pair(pairingPort, code.filter(Char::isDigit)) }.onFailure { fail(Problem.WRONG_CODE, it) }
        main.post {
            paired = true
            save()
        }
    }

    fun start(done: () -> Unit = {}) = work(done) { startNow() }

    /** After a restart of the phone or the app: does nothing unless the user turned this on. */
    fun resume(done: () -> Unit = {}) {
        if (!wanted || status != Status.OFF) return done()
        work(done) { if (!connect(tries = 1)) if (canTurnOnDebugging()) startNow() }
    }

    fun stop() {
        main.post {
            wanted = false
            save()
            connection?.send(JSONObject().put("type", "quit"))
        }
    }

    fun allowRestart(on: Boolean) {
        startsAfterReboot = on
        save()
        connection?.send(JSONObject().put("type", "allow_restart").put("on", on))
    }

    fun setLogging(on: Boolean) = connection?.send(JSONObject().put("type", "log").put("on", on))

    fun setFrontmost(app: String) = connection?.send(JSONObject().put("type", "front").put("app", app))

    // ---- Starting ----

    private class Failure(val problem: Problem, cause: Throwable?) : Exception(cause)

    private fun fail(problem: Problem, cause: Throwable? = null): Nothing = throw Failure(problem, cause)

    private fun work(done: () -> Unit, task: () -> Unit) {
        main.post {
            problem = null
            detail = null
            if (status == Status.OFF) status = Status.WORKING
            worker.execute {
                val failure = runCatching(task).exceptionOrNull()
                if (failure != null) Log.w(TAG, "failed", failure)
                main.post {
                    if (failure != null) {
                        problem = (failure as? Failure)?.problem ?: Problem.NOT_STARTED
                        detail = (failure.cause ?: failure).let { it.message ?: it.javaClass.simpleName }
                    }
                    if (status == Status.WORKING) status = Status.OFF
                    done()
                }
            }
        }
    }

    private fun startNow() {
        if (canTurnOnDebugging()) turnOnDebugging()
        if (!onWifi()) fail(Problem.NO_WIFI)
        val adbPort = WirelessDebugging.findPort(context, WirelessDebugging.CONNECT, 10_000) ?: fail(Problem.NO_DEBUGGING)
        val client = AdbClient(key())
        val command = prepare()
        runCatching { client.shell(adbPort, command) }.onFailure { fail(Problem.NOT_PAIRED, it) }
        if (!connect(tries = 20)) {
            val log = runCatching { client.shell(adbPort, "tail -n 12 ${serverLog(context.packageName)}") }.getOrElse { it.toString() }
            fail(Problem.NOT_STARTED, Exception(log.trim().ifEmpty { "no output" }))
        }
        if (startsAfterReboot) connection?.send(JSONObject().put("type", "allow_restart").put("on", true))
    }

    /** Chooses a port and a password for a new server and returns the command that starts it. */
    fun prepare(): String {
        connection?.close()
        connection = null
        val random = SecureRandom()
        port = 20_000 + random.nextInt(12_000)
        token = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        main.post {
            wanted = true
            save()
        }
        val info = context.applicationInfo
        return serverCommand(context.packageName, info.sourceDir, "${info.nativeLibraryDir}/libevdev.so", port, token)
    }

    private fun key(): AdbKey {
        runCatching { return AdbKey.load(keyFile.readBytes()) }
        return AdbKey.generate().also { keyFile.writeBytes(it.encoded) }
    }

    private fun onWifi(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return manager.allNetworks.any { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    private fun canTurnOnDebugging() = startsAfterReboot &&
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun turnOnDebugging() = runCatching { Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1) }

    // ---- Connection ----

    fun connectTo(tries: Int, done: () -> Unit) = work(done) { if (!connect(tries)) fail(Problem.NOT_STARTED) }

    private fun connect(tries: Int): Boolean {
        if (connection != null) return true
        repeat(tries) {
            if (it > 0) Thread.sleep(500)
            runCatching { Connection(port, token) }.onSuccess { c ->
                if (c.answered()) {
                    connection = c
                    return true
                }
                c.close()
            }
        }
        return false
    }

    private fun config() = JSONObject().apply {
        val settings = Store.settings
        put("type", "config")
        put("enabled", settings.enabled)
        put("rules", settings.profiles.values.first())
        put("keyboards", JSONArray().apply {
            for (k in Keyboards.connected()) put(
                JSONObject().put("vendor", k.vendorId).put("product", k.productId).put("name", k.name)
                    .put("enabled", settings.keyboard(k.descriptor).enabled)
                    .put("rules", settings.profiles.getValue(settings.profileFor(k.descriptor))),
            )
        })
    }

    /** Keyboards can have rules of their own, so the server needs to hear about new ones. */
    fun keyboardsChanged() = connection?.send(config())

    private class Connection(port: Int, token: String) {
        private val socket = Socket().apply { connect(InetSocketAddress("127.0.0.1", port), 1000) }
        private val outgoing = LinkedBlockingQueue<String>()
        private val first = LinkedBlockingQueue<Boolean>()
        private var greeted = false

        init {
            thread(name = "direct send", isDaemon = true) {
                runCatching {
                    val writer = PrintWriter(socket.getOutputStream().bufferedWriter(), true)
                    writer.println(token)
                    while (!socket.isClosed) writer.println(outgoing.take())
                }
            }
            thread(name = "direct receive", isDaemon = true) {
                runCatching {
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) receive(JSONObject(reader.readLine() ?: break))
                }
                first += false
                close()
                main.post {
                    if (connection === this) {
                        connection = null
                        status = Status.OFF
                        keyboards = emptyList()
                    }
                }
            }
        }

        /** Whether it is our server, which reports its state as soon as it has accepted the token. */
        fun answered(): Boolean = first.poll(3, TimeUnit.SECONDS) == true

        private fun receive(message: JSONObject) {
            when (message.getString("type")) {
                "state" -> {
                    val isFirst = !greeted
                    greeted = true
                    val list = message.getJSONArray("keyboards")
                    val taken = (0 until list.length()).map(list::getJSONObject)
                        .map { Taken(it.getString("name"), it.getBoolean("active"), if (it.isNull("problem")) null else it.getString("problem")) }
                    main.post {
                        keyboards = taken
                        status = Status.ON
                        if (isFirst) {
                            send(config())
                            if (EventLog.recording) send(JSONObject().put("type", "log").put("on", true))
                        }
                    }
                    first += true
                }
                "log" -> main.post { EventLog.add { message.getString("line") } }
            }
        }

        fun send(message: JSONObject) { outgoing += message.toString() }

        fun close() { runCatching { socket.close() } }
    }

    private const val TAG = "Direct"
}
