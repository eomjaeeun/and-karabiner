package dev.andkarabiner.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Reads Karabiner-Elements JSON. Accepts a whole `karabiner.json`, an importable asset (`{"title", "rules"}`), an array
 * of rules, or a single rule.
 *
 * Nothing is dropped silently: a manipulator that uses something invalid or unsupported is left out as a whole (running
 * half of it would do something the author did not write) and an [Issue] says why.
 */
object ConfigParser {
    private class Problem(val path: String, message: String) : Exception(message)

    fun parse(text: String): Config {
        val issues = ArrayList<Issue>()
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            return Config(emptyList(), listOf(Issue(Severity.ERROR, "$", "Not valid JSON: ${e.message?.lineSequence()?.first()}")))
        }
        val rules = try {
            Reader(issues).root(root)
        } catch (e: Problem) {
            issues += Issue(Severity.ERROR, e.path, e.message.orEmpty())
            emptyList()
        }
        return Config(rules, issues)
    }

    private class Reader(private val issues: MutableList<Issue>) {
        private fun fail(path: String, message: String): Nothing = throw Problem(path, message)
        private fun unsupported(path: String, what: String): Nothing = fail(path, "$what is not supported on Android")
        private fun warn(path: String, message: String) {
            issues += Issue(Severity.WARNING, path, message)
        }

        fun root(e: JsonElement): List<Rule> = when {
            e is JsonArray -> rules(e, "rules", Parameters())
            e !is JsonObject -> fail("$", "Expected a JSON object or array")
            "profiles" in e -> {
                val profiles = e["profiles"].array("profiles")
                if (profiles.isEmpty()) fail("profiles", "No profiles found")
                val i = profiles.indexOfFirst { p -> ((p as? JsonObject)?.get("selected") as? JsonPrimitive)?.booleanOrNull == true }
                    .coerceAtLeast(0)
                if (profiles.size > 1) warn("profiles", "Only the selected profile (index $i) was imported")
                profile(profiles[i].obj("profiles[$i]"), "profiles[$i].")
            }
            "complex_modifications" in e -> profile(e, "")
            "rules" in e -> modifications(e, "")
            "manipulators" in e -> rules(JsonArray(listOf(e)), "rules", Parameters())
            else -> fail("$", "No `rules` or `manipulators` found: this is not a Karabiner complex_modifications file")
        }

        private fun profile(o: JsonObject, prefix: String): List<Rule> {
            if ((o["simple_modifications"] as? JsonArray)?.isNotEmpty() == true) {
                warn("${prefix}simple_modifications", "simple_modifications are not imported; write them as complex_modifications")
            }
            if ((o["devices"] as? JsonArray)?.isNotEmpty() == true) {
                warn("${prefix}devices", "Per-device settings are not imported; use the keyboard list in the app")
            }
            val c = o["complex_modifications"] ?: return emptyList()
            return modifications(c.obj("${prefix}complex_modifications"), "${prefix}complex_modifications.")
        }

        private fun modifications(o: JsonObject, prefix: String): List<Rule> {
            val params = o["parameters"]?.let { parameters(it, "${prefix}parameters", Parameters()) } ?: Parameters()
            return o["rules"]?.let { rules(it.array("${prefix}rules"), "${prefix}rules", params) }.orEmpty()
        }

        private fun rules(a: JsonArray, path: String, params: Parameters): List<Rule> = a.mapIndexedNotNull { i, e ->
            val p = "$path[$i]"
            attempt { rule(e.obj(p), p, params) }
        }

        private fun rule(o: JsonObject, path: String, params: Parameters): Rule {
            for (k in o.keys - setOf("description", "manipulators", "enabled", "available_since")) {
                warn("$path.$k", "Unknown key `$k`")
            }
            val list = (o["manipulators"] ?: fail(path, "`manipulators` is missing")).array("$path.manipulators")
            return Rule(
                description = o["description"]?.string("$path.description").orEmpty(),
                manipulators = list.mapIndexedNotNull { i, e ->
                    val p = "$path.manipulators[$i]"
                    attempt { manipulator(e.obj(p), p, params) }
                },
                enabled = o["enabled"]?.bool("$path.enabled") ?: true,
            )
        }

        private fun <T> attempt(block: () -> T): T? = try {
            block()
        } catch (e: Problem) {
            issues += Issue(Severity.ERROR, e.path, e.message.orEmpty())
            null
        }

        private fun manipulator(o: JsonObject, path: String, defaults: Parameters): Manipulator {
            val type = o["type"]?.string("$path.type") ?: fail(path, "`type` is missing")
            if (type != "basic") {
                if (type in setOf("mouse_basic", "mouse_motion_to_scroll", "mouse_motion_and_wheel_to_key")) unsupported("$path.type", "`$type`")
                fail("$path.type", "Unknown manipulator type `$type`")
            }
            val source = from((o["from"] ?: fail(path, "`from` is missing")).obj("$path.from"), "$path.from")
            var m = Manipulator(source)
            for ((k, v) in o) {
                val p = "$path.$k"
                m = when (k) {
                    "type", "from", "description" -> m
                    "to" -> m.copy(to = tos(v, p))
                    "to_if_alone" -> m.copy(toIfAlone = tos(v, p))
                    "to_if_held_down" -> m.copy(toIfHeldDown = tos(v, p))
                    "to_after_key_up" -> m.copy(toAfterKeyUp = tos(v, p))
                    "to_delayed_action" -> {
                        val d = v.obj(p)
                        (d.keys - setOf("to_if_invoked", "to_if_canceled")).firstOrNull()?.let { fail("$p.$it", "Unknown key `$it`") }
                        m.copy(
                            toIfInvoked = d["to_if_invoked"]?.let { tos(it, "$p.to_if_invoked") }.orEmpty(),
                            toIfCanceled = d["to_if_canceled"]?.let { tos(it, "$p.to_if_canceled") }.orEmpty(),
                        )
                    }
                    "to_if_other_key_pressed" -> unsupported(p, "`$k`")
                    "conditions" -> m.copy(conditions = conditions(v, p))
                    "parameters" -> m.copy(parameters = parameters(v, p, defaults))
                    else -> fail(p, "Unknown key `$k`")
                }
            }
            if ("parameters" !in o) m = m.copy(parameters = defaults)
            if (source.keys.size > 1 && source.keys.any { it is KeyMatcher.Exact && it.key.name.length == 1 }) {
                warn(
                    "$path.from.simultaneous",
                    "Letter and digit keys used here are held back briefly and then bypass the on-screen keyboard app, " +
                        "so composed input such as Korean will not combine for these keys",
                )
            }
            return m
        }

        private fun parameters(e: JsonElement, path: String, defaults: Parameters): Parameters {
            var r = defaults
            for ((k, v) in e.obj(path)) {
                val p = "$path.$k"
                r = when (k) {
                    "basic.to_if_alone_timeout_milliseconds" -> r.copy(toIfAloneTimeout = v.long(p))
                    "basic.to_if_held_down_threshold_milliseconds" -> r.copy(toIfHeldDownThreshold = v.long(p))
                    "basic.to_delayed_action_delay_milliseconds" -> r.copy(toDelayedActionDelay = v.long(p))
                    "basic.simultaneous_threshold_milliseconds" -> r.copy(simultaneousThreshold = v.long(p))
                    else -> r.also { warn(p, "Parameter `$k` has no effect here") }
                }
            }
            return r
        }

        private fun from(o: JsonObject, path: String): From {
            var single: KeyMatcher? = null
            var simultaneous = emptyList<KeyMatcher>()
            var mandatory = emptySet<Modifier>()
            var optional = emptySet<Modifier>()
            var options = SimultaneousOptions()
            for ((k, v) in o) {
                val p = "$path.$k"
                when (k) {
                    "description" -> Unit
                    "modifiers" -> for ((mk, mv) in v.obj(p)) when (mk) {
                        "mandatory" -> mandatory = modifiers(mv, "$p.$mk").toSet()
                        "optional" -> optional = modifiers(mv, "$p.$mk").toSet()
                        "description" -> Unit
                        else -> fail("$p.$mk", "Unknown key `$mk`")
                    }
                    "simultaneous" -> simultaneous = v.array(p).mapIndexed { i, e ->
                        val (sk, sv) = e.obj("$p[$i]").entries.singleOrNull() ?: fail("$p[$i]", "Expected exactly one key")
                        matcher(sk, sv, "$p[$i].$sk")
                    }
                    "simultaneous_options" -> options = simultaneousOptions(v.obj(p), p)
                    else -> {
                        if (single != null) fail(p, "Only one event can be given in `from`")
                        single = matcher(k, v, p)
                    }
                }
            }
            val keys = simultaneous.ifEmpty { listOfNotNull(single) }
            if (keys.isEmpty()) fail(path, "No key is given in `from`")
            return From(keys, mandatory, optional, options)
        }

        private fun matcher(k: String, v: JsonElement, path: String): KeyMatcher = when (k) {
            "key_code", "consumer_key_code" -> KeyMatcher.Exact(key(v.string(path), path))
            "any" -> when (val t = v.string(path)) {
                "key_code" -> KeyMatcher.AnyOf(KeyPage.KEYBOARD)
                "consumer_key_code" -> KeyMatcher.AnyOf(KeyPage.CONSUMER)
                else -> unsupported(path, "`any: $t`")
            }
            else -> eventProblem(k, path)
        }

        private fun eventProblem(k: String, path: String): Nothing = when (k) {
            "pointing_button", "apple_vendor_keyboard_key_code", "apple_vendor_top_case_key_code", "generic_desktop",
            "dpad", "logitech_hidpp_button", "integer_value", "shell_command", "send_user_command", "select_input_source",
            "set_notification_message", "set_caps_lock_led", "mouse_key", "sticky_modifier", "software_function",
            -> unsupported(path, "`$k`")
            else -> fail(path, "Unknown key `$k`")
        }

        private fun key(name: String, path: String): Key = Keys.find(name)
            ?: if (Keys.isKnownButUnsupported(name)) unsupported(path, "Key `$name`") else fail(path, "Unknown key code `$name`")

        private fun simultaneousOptions(o: JsonObject, path: String): SimultaneousOptions {
            var r = SimultaneousOptions()
            for ((k, v) in o) {
                val p = "$path.$k"
                r = when (k) {
                    "detect_key_down_uninterruptedly" -> r.copy(detectKeyDownUninterruptedly = v.bool(p))
                    "key_down_order" -> r.copy(keyDownOrder = enumValue(v, p))
                    "key_up_order" -> r.copy(keyUpOrder = enumValue(v, p))
                    "key_up_when" -> r.copy(keyUpWhen = enumValue(v, p))
                    "to_after_key_up" -> r.copy(toAfterKeyUp = tos(v, p))
                    "description" -> r
                    else -> fail(p, "Unknown key `$k`")
                }
            }
            return r
        }

        private inline fun <reified T : Enum<T>> enumValue(v: JsonElement, path: String): T {
            val s = v.string(path)
            return enumValues<T>().firstOrNull { it.name.lowercase() == s } ?: fail(path, "Unknown value `$s`")
        }

        private fun modifiers(e: JsonElement, path: String): List<Modifier> {
            val names = if (e is JsonArray) e.mapIndexed { i, v -> v.string("$path[$i]") } else listOf(e.string(path))
            return names.map { Modifier.parse(it) ?: fail(path, "Unknown modifier `$it`") }.distinct()
        }

        private fun tos(e: JsonElement, path: String): List<To> =
            if (e is JsonArray) e.mapIndexed { i, v -> to(v.obj("$path[$i]"), "$path[$i]") } else listOf(to(e.obj(path), path))

        private fun to(o: JsonObject, path: String): To {
            var action: Action? = null
            var r = To(Action.FromEvent)
            for ((k, v) in o) {
                val p = "$path.$k"
                when (k) {
                    "description" -> Unit
                    "modifiers" -> r = r.copy(modifiers = modifiers(v, p))
                    "lazy" -> r = r.copy(lazy = v.bool(p))
                    "repeat" -> r = r.copy(repeat = v.bool(p))
                    "halt" -> r = r.copy(halt = v.bool(p))
                    "hold_down_milliseconds", "held_down_milliseconds" ->
                        if (v.long(p) != 0L) warn(p, "`$k` is ignored: the key is released right away")
                    "conditions" -> r = r.copy(conditions = conditions(v, p))
                    else -> {
                        if (action != null) fail(p, "Only one event can be given per entry")
                        action = parseAction(k, v, p)
                    }
                }
            }
            if (r.flags.any { it == Flag.CAPS_LOCK }) unsupported("$path.modifiers", "Turning Caps Lock on from a rule")
            return r.copy(action = action ?: fail(path, "No event is given"))
        }

        private fun parseAction(k: String, v: JsonElement, path: String): Action = when (k) {
            "key_code", "consumer_key_code" -> {
                val target = key(v.string(path), path)
                // Apps can be sent these keys, but the lock state itself belongs to the system.
                if (target.name in setOf("caps_lock", "keypad_num_lock", "scroll_lock")) unsupported(path, "Toggling `${target.name}` from a rule")
                if (target.name.startsWith("display_brightness") || target.name == "eject") unsupported(path, "Sending `${target.name}`")
                Action.Press(target)
            }
            "from_event" -> if (v.bool(path)) Action.FromEvent else fail(path, "`from_event` must be true")
            "set_variable" -> {
                val o = v.obj(path)
                (o.keys - setOf("name", "value", "key_up_value", "type", "expression", "key_up_expression")).firstOrNull()
                    ?.let { fail("$path.$it", "Unknown key `$it`") }
                listOf("expression", "key_up_expression").firstOrNull { it in o }?.let { unsupported("$path.$it", "`$it`") }
                val unset = when (val t = o["type"]?.string("$path.type") ?: "set") {
                    "set" -> false
                    "unset" -> true
                    else -> fail("$path.type", "Unknown type `$t`")
                }
                val newValue = o["value"]?.let { value(it, "$path.value") }
                val keyUp = o["key_up_value"]?.let { value(it, "$path.key_up_value") }
                if (!unset && newValue == null && keyUp == null) fail(path, "`value` is missing")
                Action.SetVariable(
                    name = (o["name"] ?: fail(path, "`name` is missing")).string("$path.name"),
                    value = if (unset) null else newValue ?: Value.UNSET,
                    keyUpValue = keyUp,
                )
            }
            else -> eventProblem(k, path)
        }

        private fun value(e: JsonElement, path: String): Value {
            val p = e as? JsonPrimitive ?: fail(path, "Expected a number, boolean or string")
            if (p.isString) return Value.Str(p.content)
            p.booleanOrNull?.let { return Value.Bool(it) }
            return Value.Num(p.longOrNull ?: fail(path, "Expected a whole number, boolean or string"))
        }

        private fun conditions(e: JsonElement, path: String): List<Condition> =
            e.array(path).mapIndexed { i, v -> condition(v.obj("$path[$i]"), "$path[$i]") }

        private fun condition(o: JsonObject, path: String): Condition {
            val type = o["type"]?.string("$path.type") ?: fail(path, "`type` is missing")
            val negated = type.endsWith("_unless")
            fun allow(vararg keys: String) = (o.keys - keys.toSet() - setOf("type", "description")).firstOrNull()
                ?.let { fail("$path.$it", "Unknown key `$it`") }
            return when (type) {
                "variable_if", "variable_unless" -> {
                    allow("name", "value")
                    Condition.Variable(
                        (o["name"] ?: fail(path, "`name` is missing")).string("$path.name"),
                        value(o["value"] ?: fail(path, "`value` is missing"), "$path.value"),
                        negated,
                    )
                }
                "device_if", "device_unless", "device_exists_if", "device_exists_unless" -> {
                    allow("identifiers")
                    val ids = (o["identifiers"] ?: fail(path, "`identifiers` is missing")).array("$path.identifiers")
                        .mapIndexed { i, v -> identifier(v.obj("$path.identifiers[$i]"), "$path.identifiers[$i]") }
                    if (type.startsWith("device_exists")) Condition.DeviceExists(ids, negated) else Condition.Device(ids, negated)
                }
                "frontmost_application_if", "frontmost_application_unless" -> {
                    if ("file_paths" in o) unsupported("$path.file_paths", "`file_paths`")
                    allow("bundle_identifiers")
                    val p = "$path.bundle_identifiers"
                    val patterns = (o["bundle_identifiers"] ?: fail(path, "`bundle_identifiers` is missing")).array(p)
                        .mapIndexed { i, v ->
                            val s = v.string("$p[$i]")
                            runCatching { Regex(s) }.getOrElse { fail("$p[$i]", "Not a valid regular expression: $s") }
                        }
                    warn(p, "Compared with Android package names (e.g. com.termux), not macOS bundle identifiers")
                    Condition.FrontmostApplication(patterns, negated)
                }
                "input_source_if", "input_source_unless", "keyboard_type_if", "keyboard_type_unless",
                "event_changed_if", "event_changed_unless", "expression_if", "expression_unless",
                -> unsupported("$path.type", "Condition `$type`")
                else -> fail("$path.type", "Unknown condition type `$type`")
            }
        }

        private fun identifier(o: JsonObject, path: String): DeviceIdentifier {
            var r = DeviceIdentifier()
            for ((k, v) in o) {
                val p = "$path.$k"
                r = when (k) {
                    "vendor_id" -> r.copy(vendorId = v.long(p).toInt())
                    "product_id" -> r.copy(productId = v.long(p).toInt())
                    "is_keyboard" -> r.copy(isKeyboard = v.bool(p))
                    "is_pointing_device" -> r.copy(isPointingDevice = v.bool(p))
                    "is_built_in_keyboard" -> r.copy(isBuiltInKeyboard = v.bool(p))
                    "is_touch_bar" -> r.copy(isTouchBar = v.bool(p))
                    "description" -> r
                    "location_id", "device_address", "serial_number", "transport", "is_game_pad", "is_consumer" -> unsupported(p, "`$k`")
                    else -> fail(p, "Unknown key `$k`")
                }
            }
            if (r == DeviceIdentifier()) fail(path, "The identifier is empty")
            return r
        }

        private fun JsonElement?.array(path: String) = this as? JsonArray ?: fail(path, "Expected an array")
        private fun JsonElement.obj(path: String) = this as? JsonObject ?: fail(path, "Expected an object")
        private fun JsonElement.string(path: String) =
            (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail(path, "Expected a string")
        private fun JsonElement.bool(path: String) =
            (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: fail(path, "Expected true or false")
        private fun JsonElement.long(path: String) =
            (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: fail(path, "Expected a whole number")
    }
}
