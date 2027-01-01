package dev.andkarabiner.app.direct

import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.andkarabiner.engine.ConfigParser
import dev.andkarabiner.engine.DeviceInfo
import dev.andkarabiner.engine.DirectKeyboard
import dev.andkarabiner.engine.Environment
import dev.andkarabiner.engine.Keys
import dev.andkarabiner.engine.Manipulator
import dev.andkarabiner.engine.Scheduler
import java.io.File
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import org.json.JSONArray
import org.json.JSONObject

/** Starts [Server] in the background, in a session of its own so that it outlives the connection, replacing an older one. */
fun serverCommand(packageName: String, apk: String, library: String, port: Int, token: String): String {
    val name = "andkarabiner-$packageName-server"
    val log = serverLog(packageName)
    // The terminal this runs in hangs up as soon as the command ends, which would take a server with it that has not
    // got its own session yet. So ignore that signal, and wait for the server to say that it is ready.
    return "pkill -f '^$name'; rm -f $log; trap '' HUP; CLASSPATH='$apk' setsid app_process /system/bin --nice-name=$name " +
        "dev.andkarabiner.app.direct.Server $packageName '$apk' '$library' $port $token </dev/null >$log 2>&1 & " +
        "i=0; while [ \$i -lt 20 ] && ! grep -qs '^ready' $log; do sleep 0.5; i=\$((i+1)); done"
}

fun serverLog(packageName: String) = "/data/local/tmp/andkarabiner-$packageName.log"

/**
 * A separate process, started over wireless debugging with the permissions of adb's shell, that takes external keyboards
 * away from the system and types the remapped keys on a virtual keyboard instead. It does not depend on accessibility,
 * which Samsung DeX leaves out.
 *
 * It keeps running without the app. If it dies, the kernel gives the keyboards back to the system.
 */
object Server {
    /** Names of our virtual keyboards start with this; the app leaves those alone. */
    const val NAME_PREFIX = "&karabiner "
    private val LETTERS = intArrayOf(16, 17, 18, 19, 20, 21)
    private const val BUS_USB = 3
    private const val BUS_BLUETOOTH = 5
    private const val SETTLE_MILLIS = 700L

    private lateinit var handler: Handler
    private lateinit var packageName: String
    private lateinit var apk: String
    private lateinit var library: String
    private lateinit var token: String
    private var port = 0
    private lateinit var store: File

    private val keyboards = HashMap<String, Grabbed>()
    private var config = JSONObject()
    private var frontmost: String? = null
    @Volatile private var client: PrintWriter? = null
    @Volatile private var logging = false

    private val work = LinkedBlockingQueue<Unit>()
    private val finished = Semaphore(0)

    @JvmStatic
    fun main(args: Array<String>) {
        packageName = args[0]
        apk = args[1]
        library = args[2]
        port = args[3].toInt()
        token = args[4]
        System.load(library)
        Looper.prepareMainLooper()
        handler = Handler(Looper.getMainLooper())
        store = File("/data/local/tmp/andkarabiner-$packageName.json")
        runCatching { config = JSONObject(store.readText()) }

        val listener = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))
        thread(name = "clients") { while (true) serve(listener.accept()) }
        thread(name = "watchdog", isDaemon = true) { watch() }

        val observer = object : FileObserver(File("/dev/input"), FileObserver.CREATE or FileObserver.ATTRIB or FileObserver.DELETE) {
            override fun onEvent(event: Int, path: String?) {
                handler.postDelayed(::scan, 300)
                handler.postDelayed(::scan, 2000)
            }
        }
        observer.startWatching()
        scan()
        checkInstalled()
        println("ready")
        Looper.loop()
        observer.stopWatching()
    }

    /** With the keyboards grabbed, a hang here would leave the user without them. Dying gives them back. */
    private fun watch() {
        while (true) {
            work.take()
            if (!finished.tryAcquire(3, TimeUnit.SECONDS)) {
                System.err.println("main thread hangs, giving up")
                Runtime.getRuntime().halt(1)
            }
        }
    }

    /** Follows an update of the app and ends with its removal. */
    private fun checkInstalled() {
        if (!File(apk).exists()) {
            val current = shell("pm path $packageName").lineSequence().firstOrNull()?.removePrefix("package:").orEmpty()
            when {
                current.isEmpty() -> {
                    store.delete()
                    exitProcess(0)
                }
                current != apk -> {
                    val newLibrary = library.replace(File(apk).parent!!, File(current).parent!!)
                    val command = serverCommand(packageName, current, newLibrary, port, token)
                    ProcessBuilder("sh", "-c", "sleep 1; $command").redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
                    exitProcess(0)
                }
            }
        }
        handler.postDelayed(::checkInstalled, 30_000)
    }

    private fun shell(command: String): String =
        ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim()

    // ---- The app ----

    private fun serve(socket: Socket) = thread(name = "client") {
        runCatching {
            socket.use {
                socket.soTimeout = 5000
                val reader = socket.getInputStream().bufferedReader()
                // Any app can connect to this port.
                if (!MessageDigest.isEqual(reader.readLine().orEmpty().toByteArray(), token.toByteArray())) return@use
                socket.soTimeout = 0
                val writer = PrintWriter(socket.getOutputStream().bufferedWriter(), true)
                handler.post {
                    client = writer
                    report()
                }
                while (true) {
                    val message = JSONObject(reader.readLine() ?: break)
                    handler.post { receive(message) }
                }
                handler.post {
                    if (client === writer) {
                        client = null
                        logging = false
                    }
                }
            }
        }.onFailure { System.err.println("client: $it") }
    }

    private fun receive(message: JSONObject) {
        when (message.getString("type")) {
            "config" -> if (message.toString() != config.toString()) {
                config = message
                runCatching { store.writeText(message.toString()) }
                keyboards.values.forEach { it.configure() }
                report()
            }
            "front" -> frontmost = message.optString("app").ifEmpty { null }
            "log" -> logging = message.getBoolean("on")
            "allow_restart" -> thread {
                val verb = if (message.getBoolean("on")) "grant" else "revoke"
                shell("pm $verb $packageName android.permission.WRITE_SECURE_SETTINGS")
            }
            "quit" -> {
                keyboards.values.forEach { it.release() }
                store.delete()
                exitProcess(0)
            }
        }
    }

    private fun tell(message: JSONObject) {
        val writer = client ?: return
        // Never let a stuck reader hold up typing.
        sender.offer { writer.println(message.toString()) }
    }

    private val sender = LinkedBlockingQueue<() -> Unit>(1000).also { queue ->
        thread(name = "sender", isDaemon = true) { while (true) queue.take()() }
    }

    private fun report() {
        val list = JSONArray()
        for (k in keyboards.values) list.put(JSONObject().put("name", k.name).put("active", k.active).put("problem", k.problem ?: JSONObject.NULL))
        tell(JSONObject().put("type", "state").put("keyboards", list))
    }

    private inline fun log(line: () -> String) {
        if (logging) tell(JSONObject().put("type", "log").put("line", "direct: " + line()))
    }

    // ---- Keyboards ----

    private fun scan() {
        val present = File("/dev/input").list().orEmpty().filter { it.startsWith("event") }.toSet()
        for (node in present - keyboards.keys) {
            val fd = Evdev.open("/dev/input/$node")
            if (fd < 0) continue
            val name = Evdev.name(fd)
            val (bus, vendor, product) = Evdev.ids(fd)
            // The same test as Keyboards.isExternalKeyboard: on USB or Bluetooth, with letters, and not one of ours.
            if ((bus != BUS_USB && bus != BUS_BLUETOOTH) || name.startsWith(NAME_PREFIX) || LETTERS.any { !Evdev.hasKey(fd, it) }) {
                Evdev.close(fd)
                continue
            }
            val keyboard = Grabbed(node, fd, name, DeviceInfo(vendor, product))
            keyboards[node] = keyboard
            keyboard.start()
            report()
        }
    }

    private val scheduler = object : Scheduler {
        override fun now() = SystemClock.uptimeMillis()
        override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
            val runnable = Runnable { task() }
            handler.postDelayed(runnable, delayMillis)
            return { handler.removeCallbacks(runnable) }
        }
    }

    private class Grabbed(val node: String, private val fd: Int, val name: String, private val info: DeviceInfo) {
        var active = false
            private set
        var problem: String? = null
            private set
        private var removed = false
        private var output = -1
        private var remapper: DirectKeyboard? = null
        /** The key being handled and what the device said about it; some layouts go by that. */
        private var current = -1
        private var usage: Int? = null

        private val environment = object : Environment {
            override val device = info
            override val connectedDevices get() = keyboards.values.map { it.info }
            override val frontmostApplication get() = frontmost
        }

        fun start() {
            thread(name = node) {
                val buffer = IntArray(3 * Evdev.MAX_EVENTS)
                while (true) {
                    val count = Evdev.read(fd, buffer)
                    if (count <= 0) break
                    val events = buffer.copyOf(3 * count)
                    handler.post {
                        handle(events)
                        finished.release()
                    }
                    work.put(Unit)
                }
                handler.post(::remove)
            }
            configure()
        }

        fun configure() {
            remapper?.reset()
            val rules = rules()
            if (rules == null) {
                release()
                return
            }
            remapper = DirectKeyboard(rules, environment, scheduler, ::type)
            if (output >= 0) return
            output = Evdev.clone(fd, NAME_PREFIX + name, Keys.all.map { it.scanCode }.toIntArray())
            if (output < 0) {
                problem = "uinput: errno ${-output}"
                output = -1
                return
            }
            // The system needs a moment to notice the new keyboard; what is typed on it before that would be lost.
            handler.postDelayed(::takeOver, SETTLE_MILLIS)
        }

        /** The rules for this keyboard, or null when it is to be left alone. */
        private fun rules(): List<Manipulator>? {
            if (!config.optBoolean("enabled", false)) return null
            val known = config.optJSONArray("keyboards") ?: JSONArray()
            val entries = (0 until known.length()).map(known::getJSONObject)
                .filter { it.getInt("vendor") == info.vendorId && it.getInt("product") == info.productId }
            val entry = entries.firstOrNull { it.getString("name") == name } ?: entries.firstOrNull()
            if (entry?.getBoolean("enabled") == false) return null
            return ConfigParser.parse(entry?.optString("rules")?.ifEmpty { null } ?: config.getString("rules")).manipulators
        }

        private fun takeOver() {
            if (removed || active || output < 0) return
            // The system would never see the release of a key that is down now.
            if (Evdev.anyKeyDown(fd)) {
                handler.postDelayed(::takeOver, 50)
                return
            }
            val error = Evdev.grab(fd, true)
            active = error == 0
            problem = if (active) null else "grab: errno ${-error}"
            if (!active) closeOutput()
            report()
        }

        fun release() {
            remapper?.reset()
            remapper = null
            if (active) Evdev.grab(fd, false)
            active = false
            closeOutput()
        }

        private fun closeOutput() {
            if (output >= 0) Evdev.close(output)
            output = -1
        }

        private fun remove() {
            if (removed) return
            removed = true
            release()
            Evdev.close(fd)
            keyboards.remove(node)
            report()
        }

        private fun handle(events: IntArray) {
            val remapper = remapper
            if (!active || remapper == null) return
            val others = ArrayList<Int>()
            for (i in events.indices step 3) {
                val (type, code, value) = events.slice(i..i + 2)
                when (type) {
                    Evdev.EV_KEY -> if (value != 2) {
                        log { "$name: ${Keys.findByScanCode(code)?.name ?: "scan code $code"} ${if (value == 1) "down" else "up"}" }
                        current = code
                        remapper.key(code, value == 1)
                        current = -1
                        usage = null
                    }
                    Evdev.EV_MSC -> if (code == Evdev.MSC_SCAN) usage = value
                    Evdev.EV_LED, Evdev.EV_REP -> Unit
                    Evdev.EV_SYN -> {
                        if (code == Evdev.SYN_DROPPED) remapper.reset()
                        if (code == Evdev.SYN_REPORT && others.isNotEmpty()) {
                            Evdev.write(output, others.toIntArray() + REPORT)
                            others.clear()
                        }
                        usage = null
                    }
                    else -> if (others.size < 3 * (Evdev.MAX_EVENTS - 1)) others += listOf(type, code, value)
                }
            }
        }

        private fun type(scanCode: Int, down: Boolean) {
            log { "→ ${Keys.findByScanCode(scanCode)?.name ?: "scan code $scanCode"} ${if (down) "down" else "up"}" }
            val scan = usage?.takeIf { scanCode == current }?.let { intArrayOf(Evdev.EV_MSC, Evdev.MSC_SCAN, it) } ?: IntArray(0)
            val error = Evdev.write(output, scan + intArrayOf(Evdev.EV_KEY, scanCode, if (down) 1 else 0) + REPORT)
            if (error < 0) log { "could not type: errno ${-error}" }
        }
    }

    private val REPORT = intArrayOf(Evdev.EV_SYN, Evdev.SYN_REPORT, 0)
}
