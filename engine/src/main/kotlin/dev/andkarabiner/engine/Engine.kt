package dev.andkarabiner.engine

/** A key event read from the physical keyboard. */
data class KeyInput(
    val key: Key,
    val down: Boolean,
    val time: Long,
    /** Modifiers the system attaches to this event if it is left alone. */
    val nativeFlags: Set<Flag> = emptySet(),
    /** Key code the system gave the key; differs from [Key.androidKeyCode] when a keyboard layout remaps it. */
    val androidKeyCode: Int = key.androidKeyCode,
)

/** A key event to deliver to the app in front. [flags] is the full modifier state to put in the event. */
data class KeyOutput(
    val key: Key,
    val androidKeyCode: Int,
    val down: Boolean,
    val repeat: Int,
    val flags: Set<Flag>,
)

fun interface OutputSink {
    fun send(output: KeyOutput)
}

interface Scheduler {
    /** Same clock as [KeyInput.time]. */
    fun now(): Long

    /** Returns a function that cancels the task. */
    fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit
}

/**
 * Evaluates manipulators with the semantics of Karabiner-Elements' `manipulator/manipulators/basic` for one keyboard.
 *
 * Not thread safe: call it, and run scheduled tasks, on one thread.
 *
 * [onKey] decides whether the original event may continue to the app. It may only when nothing about it has to change,
 * including the modifiers the system attaches; everything else is consumed and sent through [sink]. Leaving events
 * alone whenever possible matters because only untouched events pass through the user's normal input method.
 */
class Engine(
    private val manipulators: List<Manipulator>,
    private val environment: Environment,
    private val scheduler: Scheduler,
    private val sink: OutputSink,
    private val repeatDelay: Long = 400,
    private val repeatInterval: Long = 50,
) {
    private class Entry(val input: KeyInput, val releaseOnly: Boolean) {
        /** Set while the caller of [onKey] is waiting, i.e. the original event can still be let through. */
        var live = false
        var passed = false
        /** Claimed by an earlier simultaneous match. */
        var claimed = false
        var started = false
    }

    private class HeldKey(val key: Key, val androidKeyCode: Int, val flags: Set<Flag>, val pressedFlags: List<Flag>)

    private class HeldModifiers(val flags: List<Flag>, var announced: Boolean)

    private class Match(
        val manipulator: Manipulator,
        val keys: List<Key>,
        val mandatory: Set<Flag>,
        val downFlags: Set<Flag>,
        val downTime: Long,
    ) {
        val sources = keys.toMutableList()
        var alone = true
        var finished = false
        var halted = false
        var heldKey: HeldKey? = null
        var heldModifiers: HeldModifiers? = null
        val keyUpVariables = ArrayList<Pair<String, Value>>()
        var cancelHeldDown: (() -> Unit)? = null
        var cancelDelayed: (() -> Unit)? = null
    }

    private sealed interface Search {
        data object None : Search
        data class Wait(val until: Long) : Search
        data class Found(val entries: List<Entry>) : Search
    }

    private val variables = HashMap<String, Value>()
    private val queue = ArrayDeque<Entry>()
    private var cancelWait: (() -> Unit)? = null

    private val matches = ArrayList<Match>()
    private val delayed = ArrayList<Match>()

    /** Keys whose press went to the app untouched; their release must too, or the system keeps them pressed. */
    private val passedKeys = HashSet<Key>()
    /** Unmatched keys that had to be re-sent. */
    private val resentKeys = HashMap<Key, Int>()

    /** How many held keys or rule outputs currently press each modifier. */
    private val flagCounts = IntArray(Flag.entries.size)
    private val physicalDown = HashSet<Key>()
    /** Modifiers that were already held when we started listening. */
    private var strayFlags = emptySet<Flag>()

    private val remapsCapsLock = manipulators.any { m ->
        m.from.keys.any { it is KeyMatcher.Exact && it.key.name == "caps_lock" }
    }
    private var nativeCapsLock = false
    /** The system toggles Caps Lock before rules run. True while its state is only a by-product of a remapped press. */
    private var phantomCapsLock = false
    private var seenInput = false

    private var repeating: Key? = null
    private var cancelRepeat: (() -> Unit)? = null

    /** The modifiers that should be down right now as far as the system is concerned; leaves out lazy ones not used yet. */
    val outputFlags: Set<Flag>
        get() {
            val unused = matches.mapNotNull { it.heldModifiers }.filter { !it.announced }.flatMap { it.flags }
            return currentFlags().filterTo(HashSet()) { f -> f !in unused || flagCounts[f.ordinal] > unused.count { it == f } }
        }

    fun variable(name: String): Value = variables[name] ?: Value.UNSET

    /** Returns true when the original event must not reach the app. */
    fun onKey(input: KeyInput): Boolean {
        trackNative(input)
        if (!input.down && passedKeys.remove(input.key)) {
            if (queue.isEmpty()) release(input.key.flag) else queue.addLast(Entry(input, releaseOnly = true))
            return false
        }
        val entry = Entry(input, releaseOnly = false)
        entry.live = queue.isEmpty()
        queue.addLast(entry)
        process()
        entry.live = false
        return !entry.passed
    }

    /** For auto-repeat events generated by the system. We generate our own repeats for everything we consume. */
    fun onNativeRepeat(key: Key): Boolean = key !in passedKeys

    /** Releases everything that is held. Call when the keyboard disconnects or the rules are replaced. */
    fun reset() {
        cancelWait?.invoke()
        queue.clear()
        stopRepeat()
        for (m in delayed) m.cancelDelayed?.invoke()
        delayed.clear()
        for (m in matches.toList()) {
            m.cancelHeldDown?.invoke()
            closeOutput(m)
        }
        matches.clear()
        for ((key, code) in resentKeys.toMap()) sendKey(key, code, down = false, flags = currentFlags() - setOfNotNull(key.flag))
        resentKeys.clear()
        flagCounts.fill(0)
        for (key in passedKeys) press(key.flag)
        strayFlags = emptySet()
        physicalDown.clear()
        variables.clear()
    }

    // ---- Input ----

    private fun trackNative(input: KeyInput) {
        nativeCapsLock = Flag.CAPS_LOCK in input.nativeFlags
        if (!seenInput) {
            seenInput = true
            phantomCapsLock = remapsCapsLock && nativeCapsLock
        }
        // A layout may turn the key itself into a modifier, which then shows up in its own event.
        val own = setOfNotNull(input.key.flag, FLAG_BY_ANDROID_CODE[input.androidKeyCode])
        val others = input.nativeFlags - Flag.CAPS_LOCK - own
        strayFlags = if (input.down && physicalDown.isEmpty()) others else strayFlags intersect others
        if (input.down) physicalDown += input.key else physicalDown -= input.key
    }

    private fun process() {
        cancelWait?.invoke()
        cancelWait = null
        while (true) {
            val entry = queue.firstOrNull() ?: return
            if (entry.releaseOnly) {
                release(entry.input.key.flag)
            } else if (!entry.claimed) {
                val until = if (entry.input.down) keyDown(entry) else keyUp(entry)
                if (until != null) {
                    cancelWait = scheduler.schedule((until - scheduler.now()).coerceAtLeast(1)) {
                        cancelWait = null
                        process()
                    }
                    return
                }
            }
            queue.removeFirst()
        }
    }

    /** Returns the time to try again at when a simultaneous rule still needs more input. */
    private fun keyDown(entry: Entry): Long? {
        val key = entry.input.key
        if (!entry.started) {
            entry.started = true
            for (m in matches) {
                m.cancelHeldDown?.invoke()
                m.cancelHeldDown = null
            }
            for (m in delayed.toList()) finishDelayed(m, m.manipulator.toIfCanceled)
            if (key.flag == null) stopRepeat()
        }

        val held = currentFlags()
        for (m in manipulators) {
            if (m.from.keys.none { it.matches(key) }) continue
            val mandatory = m.from.testModifiers(held) ?: continue
            if (!fulfilled(m.conditions)) continue
            when (val result = search(m, entry)) {
                Search.None -> continue
                is Search.Wait -> return result.until
                is Search.Found -> {
                    result.entries.forEach { it.claimed = true }
                    start(m, result.entries.map { it.input.key }, mandatory, held, entry.input.time)
                    return null
                }
            }
        }

        cancelAlone(key)
        forwardDown(entry)
        return null
    }

    private fun keyUp(entry: Entry): Long? {
        val key = entry.input.key
        // A remapped Caps Lock press still toggles the system's Caps Lock state, unless a keyboard layout changed the key.
        val match = matches.firstOrNull { key in it.sources }
        if (match == null) {
            forwardUp(entry)
        } else {
            if (key.name == "caps_lock" && entry.input.androidKeyCode == key.androidKeyCode) phantomCapsLock = !phantomCapsLock
            finishSource(match, key, entry.input.time)
        }
        return null
    }

    /** Port of `find_input_match` in Karabiner's basic.hpp. */
    private fun search(m: Manipulator, front: Entry): Search {
        val defs = m.from.keys
        if (defs.size == 1) return Search.Found(listOf(front))

        val options = m.from.options
        val end = front.input.time + m.parameters.simultaneousThreshold
        val downs = ArrayList<Entry>()
        val ups = ArrayList<Key>()
        fun allFound() = defs.all { d -> downs.any { d.matches(it.input.key) } }

        for (e in queue) {
            if (e.claimed || e.releaseOnly) continue
            if (e.input.time > end) break
            val key = e.input.key
            if (e.input.down) {
                if (defs.any { it.matches(key) }) {
                    if (downs.none { it.input.key == key }) downs += e
                } else if (!options.detectKeyDownUninterruptedly && !allFound()) {
                    return Search.None
                }
            } else if (downs.any { it.input.key == key }) {
                if (!allFound()) return Search.None
                if (key !in ups) ups += key
            }
        }

        if (!inOrder(downs.map { it.input.key }, options.keyDownOrder, defs) || !inOrder(ups, options.keyUpOrder, defs)) {
            return Search.None
        }
        val needsKeyUp = options.keyUpOrder != KeyOrder.INSENSITIVE && ups.size + 1 < defs.size
        if (!allFound() || needsKeyUp) {
            if (scheduler.now() < end) return Search.Wait(end)
            if (!allFound()) return Search.None
        }
        return Search.Found(downs)
    }

    private fun inOrder(keys: List<Key>, order: KeyOrder, defs: List<KeyMatcher>): Boolean {
        if (order == KeyOrder.INSENSITIVE) return true
        val expected = if (order == KeyOrder.STRICT) defs else defs.reversed()
        return keys.zip(expected).all { (key, def) -> def.matches(key) }
    }

    // ---- Unmatched keys ----

    private fun forwardDown(entry: Entry) {
        val input = entry.input
        val key = input.key
        val unchanged = key.flag != null || key.page == KeyPage.CONSUMER || key.name in LOCK_KEYS ||
            input.nativeFlags == currentFlags()
        press(key.flag)
        if (entry.live && unchanged) {
            entry.passed = true
            passedKeys += key
            return
        }
        resentKeys[key] = input.androidKeyCode
        val flags = currentFlags()
        if (key.flag == null) announceLazyModifiers()
        sendKey(key, input.androidKeyCode, down = true, flags = flags)
        if (key.flag == null) startRepeat(key, input.androidKeyCode, flags)
    }

    private fun forwardUp(entry: Entry) {
        val key = entry.input.key
        val code = resentKeys.remove(key)
        if (code == null) {
            // Pressed before we were listening.
            if (entry.live) entry.passed = true
            return
        }
        if (repeating == key) stopRepeat()
        release(key.flag)
        sendKey(key, code, down = false, flags = currentFlags())
    }

    // ---- Matches ----

    private fun start(m: Manipulator, keys: List<Key>, mandatory: Set<Flag>, held: Set<Flag>, time: Long) {
        val match = Match(m, keys, mandatory, held, time)
        matches += match
        if (sendHeld(match, m.to)) cancelAlone(keys)
        if (m.toIfHeldDown.isNotEmpty()) {
            match.cancelHeldDown = scheduler.schedule(m.parameters.toIfHeldDownThreshold) {
                match.cancelHeldDown = null
                closeOutput(match)
                if (sendHeld(match, m.toIfHeldDown)) cancelAlone(match.keys)
            }
        }
        if (m.toIfInvoked.isNotEmpty() || m.toIfCanceled.isNotEmpty()) {
            delayed += match
            match.cancelDelayed = scheduler.schedule(m.parameters.toDelayedActionDelay) { finishDelayed(match, m.toIfInvoked) }
        }
    }

    private fun finishDelayed(match: Match, tos: List<To>) {
        delayed -= match
        match.cancelDelayed?.invoke()
        match.cancelDelayed = null
        sendTaps(match, tos, match.downFlags)
    }

    private fun finishSource(match: Match, key: Key, time: Long) {
        match.sources -= key
        val allReleased = match.sources.isEmpty()
        if (allReleased) matches -= match
        val m = match.manipulator

        if (!match.finished && (allReleased || m.from.options.keyUpWhen == KeyUpWhen.ANY)) {
            match.finished = true
            match.cancelHeldDown?.invoke()
            match.cancelHeldDown = null
            closeOutput(match)
            if (match.alone && time - match.downTime < m.parameters.toIfAloneTimeout) {
                sendTaps(match, m.toIfAlone, match.downFlags)
            }
            sendTaps(match, m.toAfterKeyUp)
        }
        if (allReleased) sendTaps(match, m.from.options.toAfterKeyUp)
    }

    private fun cancelAlone(key: Key) = cancelAlone(listOf(key))

    private fun cancelAlone(keys: List<Key>) {
        for (m in matches) if (m.keys.none { it in keys }) m.alone = false
    }

    // ---- Output ----

    /** Sends [tos] for a key press: every entry is tapped, except the last which stays down until the source is released. */
    private fun sendHeld(match: Match, tos: List<To>): Boolean {
        if (match.halted) return false
        val resolved = resolve(match, tos)
        var visible = false
        resolved.forEachIndexed { i, (to, action) ->
            if (action !is Action.Press || action.key != Keys.VK_NONE) visible = true
            send(match, to, action, hold = i == resolved.lastIndex, base = null)
            if (to.halt) match.halted = true
        }
        return visible
    }

    private fun sendTaps(match: Match, tos: List<To>, base: Set<Flag>? = null) {
        if (match.halted) return
        for ((to, action) in resolve(match, tos)) {
            send(match, to, action, hold = false, base = base)
            if (to.halt) match.halted = true
        }
    }

    private fun resolve(match: Match, tos: List<To>): List<Pair<To, Action>> =
        tos.filter { fulfilled(it.conditions) }.flatMap { to ->
            if (to.action == Action.FromEvent) match.keys.map { to to Action.Press(it) } else listOf(to to to.action)
        }

    private fun send(match: Match, to: To, action: Action, hold: Boolean, base: Set<Flag>?) {
        when (action) {
            Action.FromEvent -> error("resolved earlier")
            is Action.SetVariable -> {
                if (action.value == null) variables -= action.name else variables[action.name] = action.value
                action.keyUpValue?.let {
                    if (match.finished) variables[action.name] = it else match.keyUpVariables += action.name to it
                }
            }
            is Action.Press -> when {
                action.key == Keys.VK_NONE -> Unit
                action.key.flag != null -> sendModifier(match, to, action.key.flag, hold)
                else -> sendOrdinary(match, to, action.key, hold, base)
            }
        }
    }

    private fun sendModifier(match: Match, to: To, flag: Flag, hold: Boolean) {
        val held = HeldModifiers((to.flags + flag).distinct(), announced = false)
        held.flags.forEach(::press)
        if (hold) match.heldModifiers = held
        if (!to.lazy) announce(held)
        if (!hold) releaseModifiers(held)
    }

    private fun sendOrdinary(match: Match, to: To, key: Key, hold: Boolean, base: Set<Flag>?) {
        announceLazyModifiers()
        val before = (base ?: currentFlags()) - match.mandatory
        val extra = to.flags.filter { it !in before }
        var flags = before
        for (f in extra) {
            flags = flags + f
            sendFlag(f, down = true, flags = flags)
        }
        sendKey(key, key.androidKeyCode, down = true, flags = flags)
        val held = HeldKey(key, key.androidKeyCode, flags, extra)
        if (hold && to.repeat) {
            match.heldKey = held
            startRepeat(key, key.androidKeyCode, flags)
        } else {
            releaseKey(held)
        }
    }

    private fun closeOutput(match: Match) {
        match.heldKey?.let {
            match.heldKey = null
            if (repeating == it.key) stopRepeat()
            releaseKey(it)
        }
        match.heldModifiers?.let {
            match.heldModifiers = null
            releaseModifiers(it)
        }
        for ((name, value) in match.keyUpVariables) variables[name] = value
        match.keyUpVariables.clear()
    }

    private fun releaseKey(held: HeldKey) {
        sendKey(held.key, held.androidKeyCode, down = false, flags = held.flags)
        var flags = held.flags
        for (f in held.pressedFlags.asReversed()) {
            flags = flags - f
            sendFlag(f, down = false, flags = flags)
        }
    }

    private fun announce(held: HeldModifiers) {
        held.announced = true
        for (f in held.flags) sendFlag(f, down = true, flags = currentFlags())
    }

    private fun announceLazyModifiers() {
        for (m in matches) m.heldModifiers?.let { if (!it.announced) announce(it) }
    }

    private fun releaseModifiers(held: HeldModifiers) {
        for (f in held.flags.asReversed()) {
            release(f)
            if (held.announced) sendFlag(f, down = false, flags = currentFlags())
        }
    }

    private fun sendFlag(flag: Flag, down: Boolean, flags: Set<Flag>) {
        val key = FLAG_KEYS.getValue(flag)
        sendKey(key, key.androidKeyCode, down, flags)
    }

    private fun sendKey(key: Key, code: Int, down: Boolean, flags: Set<Flag>, repeat: Int = 0) =
        sink.send(KeyOutput(key, code, down, repeat, flags))

    private fun startRepeat(key: Key, code: Int, flags: Set<Flag>) {
        stopRepeat()
        repeating = key
        var count = 0
        fun tick() {
            count++
            sendKey(key, code, down = true, flags = flags, repeat = count)
            cancelRepeat = scheduler.schedule(repeatInterval, ::tick)
        }
        cancelRepeat = scheduler.schedule(repeatDelay, ::tick)
    }

    private fun stopRepeat() {
        cancelRepeat?.invoke()
        cancelRepeat = null
        repeating = null
    }

    // ---- State ----

    private fun fulfilled(conditions: List<Condition>) = conditions.all { it.isFulfilled(variables, environment) }

    private fun press(flag: Flag?) {
        if (flag != null) flagCounts[flag.ordinal]++
    }

    private fun release(flag: Flag?) {
        if (flag != null && flagCounts[flag.ordinal] > 0) flagCounts[flag.ordinal]--
    }

    /** The modifiers apps should currently see. */
    private fun currentFlags(): Set<Flag> {
        val flags = Flag.entries.filterTo(HashSet()) { flagCounts[it.ordinal] > 0 }
        flags += strayFlags
        // A modifier that was turned into another modifier (shift + caps_lock -> control) is hidden meanwhile.
        for (m in matches) if (m.heldModifiers != null) flags -= m.mandatory - m.heldModifiers!!.flags.toSet()
        if (nativeCapsLock != phantomCapsLock) flags += Flag.CAPS_LOCK
        return flags
    }

    private companion object {
        val LOCK_KEYS = setOf("caps_lock", "keypad_num_lock", "scroll_lock")
        val FLAG_KEYS: Map<Flag, Key> = Keys.all.filter { it.flag != null }.associateBy { it.flag!! }
        val FLAG_BY_ANDROID_CODE: Map<Int, Flag> = FLAG_KEYS.entries.associate { (flag, key) -> key.androidKeyCode to flag }
    }
}
