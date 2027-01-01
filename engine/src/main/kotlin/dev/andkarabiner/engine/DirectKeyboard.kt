package dev.andkarabiner.engine

/**
 * Runs an [Engine] for a keyboard that we own completely: every key is read from the device and everything the system
 * sees is typed on a keyboard of our own through [emit], by Linux scan code.
 *
 * Unlike an event sent to an app, a typed key cannot carry its own modifiers. So before each key the modifier keys are
 * pressed and released until they match what the engine asked for, and put back afterwards. The system repeats held keys.
 */
class DirectKeyboard(
    manipulators: List<Manipulator>,
    environment: Environment,
    private val scheduler: Scheduler,
    private val emit: (scanCode: Int, down: Boolean) -> Unit,
) {
    private val pressed = LinkedHashSet<Int>()
    /** Ordinary keys held by a rule. While one is down the modifiers stay as that key needs them. */
    private val heldByEngine = HashSet<Int>()
    private var capsLock = false
    /** Command was pressed and nothing else since. Releasing it now would count as tapping it, which opens the launcher. */
    private var commandAlone = false

    private val engine: Engine = Engine(
        manipulators,
        environment,
        object : Scheduler {
            override fun now() = scheduler.now()
            override fun schedule(delayMillis: Long, task: () -> Unit) = scheduler.schedule(delayMillis) {
                task()
                settle()
            }
        },
        ::send,
    )

    fun key(scanCode: Int, down: Boolean) {
        val key = Keys.findByScanCode(scanCode)
        if (key == null) {
            press(scanCode, down)
            return
        }
        val flags = pressedFlags() + setOfNotNull(Flag.CAPS_LOCK.takeIf { capsLock })
        // Nothing of a remapped Caps Lock press reaches the system, just as when a layout turns the key into Ctrl.
        val code = if (key.name == "caps_lock") CTRL_LEFT else key.androidKeyCode
        if (!engine.onKey(KeyInput(key, down, scheduler.now(), flags, code))) press(scanCode, down)
        settle()
    }

    fun reset() {
        engine.reset()
        for (code in pressed.reversed()) press(code, false)
        heldByEngine.clear()
    }

    private fun send(o: KeyOutput) {
        if (o.repeat > 0) return
        val code = o.key.scanCode
        when {
            o.key.flag != null -> setModifiers(o.flags)
            o.down -> {
                setModifiers(o.flags)
                heldByEngine += code
                press(code, true)
            }
            else -> {
                heldByEngine -= code
                press(code, false)
            }
        }
    }

    private fun settle() {
        if (heldByEngine.isEmpty()) setModifiers(engine.outputFlags)
    }

    private fun setModifiers(wanted: Set<Flag>) {
        val now = pressedFlags()
        for (flag in now - wanted) {
            if (flag in COMMANDS && commandAlone) tapControl()
            press(SCAN_CODES.getValue(flag), false)
        }
        for (flag in wanted - now - Flag.CAPS_LOCK) {
            press(SCAN_CODES.getValue(flag), true)
            // Pressed on the user's behalf in the middle of something else, so it must not look like a fresh tap.
            if (flag in COMMANDS) tapControl()
        }
    }

    private fun tapControl() {
        if (pressed.any { it in CONTROLS }) return
        press(CONTROLS.first(), true)
        press(CONTROLS.first(), false)
    }

    private fun press(scanCode: Int, down: Boolean) {
        if (down == (scanCode in pressed)) return
        if (down) pressed += scanCode else pressed -= scanCode
        val flag = Keys.findByScanCode(scanCode)?.flag
        if (down) commandAlone = flag in COMMANDS
        if (down && scanCode == CAPS_LOCK) capsLock = !capsLock
        emit(scanCode, down)
    }

    private fun pressedFlags(): Set<Flag> = pressed.mapNotNullTo(HashSet()) { Keys.findByScanCode(it)?.flag }

    private companion object {
        const val CTRL_LEFT = 113
        const val CAPS_LOCK = 58
        val CONTROLS = listOf(29, 97)
        val COMMANDS = setOf(Flag.LEFT_COMMAND, Flag.RIGHT_COMMAND)
        val SCAN_CODES: Map<Flag, Int> = Keys.all.filter { it.flag != null }.associate { it.flag!! to it.scanCode }
    }
}
