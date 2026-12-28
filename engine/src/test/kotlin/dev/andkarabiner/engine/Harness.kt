package dev.andkarabiner.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class FakeScheduler : Scheduler {
    private class Task(val at: Long, val order: Int, val run: () -> Unit)

    private var time = 1_000L
    private var order = 0
    private val tasks = ArrayList<Task>()

    override fun now() = time

    override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
        val t = Task(time + delayMillis, order++, task)
        tasks += t
        return { tasks -= t }
    }

    fun advance(millis: Long) {
        val end = time + millis
        while (true) {
            val next = tasks.filter { it.at <= end }.minWithOrNull(compareBy({ it.at }, { it.order })) ?: break
            tasks -= next
            time = next.at
            next.run()
        }
        time = end
    }
}

/**
 * A simulated keyboard. Records what the app would see, in order: `=` marks an original event that was let through and
 * `+`/`-`/`*` a press, release or repeat sent by the engine. Modifiers are appended after `/`.
 */
class Harness(
    json: String,
    /** Whether the bundled layout that turns Caps Lock into Ctrl at system level is active. */
    private val capsLayout: Boolean = false,
    device: DeviceInfo = DeviceInfo(0x1234, 0x5678),
    var app: String? = null,
) {
    val scheduler = FakeScheduler()
    val log = ArrayList<String>()
    val config = ConfigParser.parse(json)
    private val native = HashSet<Flag>()
    private var capsLock = false

    init {
        assertTrue(config.issues.toString(), !config.hasErrors)
    }

    val engine = Engine(
        config.manipulators,
        environment(device),
        scheduler,
        { o -> log += (if (!o.down) "-" else if (o.repeat > 0) "*" else "+") + o.key.name + suffix(o.flags) },
    )

    private fun environment(keyboard: DeviceInfo) = object : Environment {
        override val device = keyboard
        override val connectedDevices = listOf(keyboard)
        override val frontmostApplication get() = app
    }

    private fun suffix(flags: Set<Flag>) = if (flags.isEmpty()) "" else "/" + flags.sorted().joinToString("+") { it.name.lowercase() }

    private fun event(name: String, down: Boolean) {
        val key = Keys.find(name)!!
        val mapped = name == "caps_lock" && capsLayout
        val flag = if (mapped) Flag.LEFT_CONTROL else key.flag
        if (flag != null) if (down) native += flag else native -= flag
        if (name == "caps_lock" && !mapped && !down) capsLock = !capsLock
        val flags = native + if (capsLock) setOf(Flag.CAPS_LOCK) else emptySet()
        val code = if (mapped) Keys.find("left_control")!!.androidKeyCode else key.androidKeyCode
        if (!engine.onKey(KeyInput(key, down, scheduler.now(), flags, code))) {
            log += "=" + (if (down) "+" else "-") + name + suffix(if (key.flag != null) emptySet() else flags)
        }
    }

    fun down(vararg names: String) = apply { names.forEach { event(it, true); scheduler.advance(5) } }
    fun up(vararg names: String) = apply { names.forEach { event(it, false); scheduler.advance(5) } }
    fun tap(vararg names: String) = apply { names.forEach { down(it); up(it) } }
    fun wait(millis: Long) = apply { scheduler.advance(millis) }

    fun expect(vararg events: String) = apply {
        assertEquals(events.joinToString("\n"), log.joinToString("\n"))
        log.clear()
    }
}

fun basic(body: String, parameters: String = "{}") =
    """{"parameters": $parameters, "rules": [{"description": "t", "manipulators": [$body]}]}"""
