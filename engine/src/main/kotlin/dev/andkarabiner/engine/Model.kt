package dev.andkarabiner.engine

/** Karabiner variables are typed: `1`, `true` and `"1"` are three different values. Unset variables read as `0`. */
sealed interface Value {
    data class Num(val value: Long) : Value
    data class Bool(val value: Boolean) : Value
    data class Str(val value: String) : Value

    companion object {
        val UNSET: Value = Num(0)
    }
}

data class Parameters(
    val toIfAloneTimeout: Long = 1000,
    val toIfHeldDownThreshold: Long = 500,
    val toDelayedActionDelay: Long = 500,
    val simultaneousThreshold: Long = 50,
)

sealed interface KeyMatcher {
    fun matches(key: Key): Boolean

    data class Exact(val key: Key) : KeyMatcher {
        override fun matches(key: Key) = key == this.key
    }

    data class AnyOf(val page: KeyPage) : KeyMatcher {
        override fun matches(key: Key) = key.page == page
    }
}

enum class KeyOrder { INSENSITIVE, STRICT, STRICT_INVERSE }
enum class KeyUpWhen { ANY, ALL }

data class SimultaneousOptions(
    val detectKeyDownUninterruptedly: Boolean = false,
    val keyDownOrder: KeyOrder = KeyOrder.INSENSITIVE,
    val keyUpOrder: KeyOrder = KeyOrder.INSENSITIVE,
    val keyUpWhen: KeyUpWhen = KeyUpWhen.ANY,
    val toAfterKeyUp: List<To> = emptyList(),
)

data class From(
    val keys: List<KeyMatcher>,
    val mandatory: Set<Modifier> = emptySet(),
    val optional: Set<Modifier> = emptySet(),
    val options: SimultaneousOptions = SimultaneousOptions(),
) {
    /** Returns the held flags that satisfied `mandatory`, or null when the modifiers do not match. */
    fun testModifiers(held: Set<Flag>): Set<Flag>? {
        if (Modifier.ANY in mandatory) return held
        val used = HashSet<Flag>()
        for (m in mandatory) used += m.flags.firstOrNull { it in held } ?: return null
        if (Modifier.ANY !in optional) {
            val allowed = (mandatory + optional).flatMapTo(HashSet()) { it.flags }
            if (held.any { it !in allowed }) return null
        }
        return used
    }
}

sealed interface Action {
    data class Press(val key: Key) : Action

    /** `{"from_event": true}`: the key(s) that triggered the manipulator. */
    data object FromEvent : Action

    /** [value] null means `"type": "unset"`. */
    data class SetVariable(val name: String, val value: Value?, val keyUpValue: Value?) : Action
}

data class To(
    val action: Action,
    val modifiers: List<Modifier> = emptyList(),
    val lazy: Boolean = false,
    val repeat: Boolean = true,
    val halt: Boolean = false,
    val conditions: List<Condition> = emptyList(),
) {
    val flags: List<Flag> get() = modifiers.mapNotNull { it.flags.firstOrNull() }
}

data class DeviceInfo(
    val vendorId: Int,
    val productId: Int,
    val isKeyboard: Boolean = true,
    val isPointingDevice: Boolean = false,
)

data class DeviceIdentifier(
    val vendorId: Int? = null,
    val productId: Int? = null,
    val isKeyboard: Boolean? = null,
    val isPointingDevice: Boolean? = null,
    val isBuiltInKeyboard: Boolean? = null,
    val isTouchBar: Boolean? = null,
) {
    fun matches(d: DeviceInfo) =
        (vendorId == null || vendorId == d.vendorId) &&
            (productId == null || productId == d.productId) &&
            (isKeyboard == null || isKeyboard == d.isKeyboard) &&
            (isPointingDevice == null || isPointingDevice == d.isPointingDevice) &&
            // Only external keyboards ever reach the engine.
            isBuiltInKeyboard != true && isTouchBar != true
}

/** What conditions can look at. */
interface Environment {
    val device: DeviceInfo
    val connectedDevices: List<DeviceInfo>

    /** Package name of the app in front, or null when unknown. */
    val frontmostApplication: String?
}

sealed interface Condition {
    /** True for `..._unless`. */
    val negated: Boolean

    data class Variable(val name: String, val value: Value, override val negated: Boolean) : Condition
    data class Device(val ids: List<DeviceIdentifier>, override val negated: Boolean) : Condition
    data class DeviceExists(val ids: List<DeviceIdentifier>, override val negated: Boolean) : Condition
    data class FrontmostApplication(val patterns: List<Regex>, override val negated: Boolean) : Condition

    fun isFulfilled(variables: Map<String, Value>, env: Environment): Boolean {
        val hit = when (this) {
            is Variable -> (variables[name] ?: Value.UNSET) == value
            is Device -> ids.any { it.matches(env.device) }
            is DeviceExists -> ids.any { id -> env.connectedDevices.any(id::matches) }
            is FrontmostApplication -> env.frontmostApplication?.let { app -> patterns.any { it.containsMatchIn(app) } } ?: false
        }
        return hit != negated
    }
}

data class Manipulator(
    val from: From,
    val to: List<To> = emptyList(),
    val toIfAlone: List<To> = emptyList(),
    val toIfHeldDown: List<To> = emptyList(),
    val toAfterKeyUp: List<To> = emptyList(),
    val toIfInvoked: List<To> = emptyList(),
    val toIfCanceled: List<To> = emptyList(),
    val conditions: List<Condition> = emptyList(),
    val parameters: Parameters = Parameters(),
)

data class Rule(val description: String, val manipulators: List<Manipulator>, val enabled: Boolean = true)

enum class Severity { ERROR, WARNING }

/** [path] points into the JSON, e.g. `rules[0].manipulators[2].to[0]`. */
data class Issue(val severity: Severity, val path: String, val message: String) {
    override fun toString() = "$severity $path: $message"
}

data class Config(val rules: List<Rule>, val issues: List<Issue> = emptyList()) {
    val manipulators: List<Manipulator> get() = rules.filter { it.enabled }.flatMap { it.manipulators }
    val hasErrors: Boolean get() = issues.any { it.severity == Severity.ERROR }
}
