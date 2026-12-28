package dev.andkarabiner.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineTest {
    @Test fun `first matching manipulator wins`() {
        Harness(basic("""
            {"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"b"}]},
            {"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"c"}]}
        """)).tap("a").expect("+b", "-b")
    }

    @Test fun `without optional modifiers extra modifiers block the rule`() {
        Harness(basic("""{"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"b"}]}"""))
            .down("left_shift").tap("a").up("left_shift")
            .expect("=+left_shift", "=+a/left_shift", "=-a/left_shift", "=-left_shift")
    }

    @Test fun `mandatory modifiers are removed and optional ones kept`() {
        Harness(basic("""{"type":"basic","from":{"key_code":"h","modifiers":{"mandatory":["control"],"optional":["any"]}},"to":[{"key_code":"delete_or_backspace"}]}"""))
            .down("left_control", "left_shift").tap("h").up("left_shift", "left_control").expect(
                "=+left_control", "=+left_shift",
                "+delete_or_backspace/left_shift", "-delete_or_backspace/left_shift",
                "=-left_shift", "=-left_control",
            )
    }

    @Test fun `to modifiers are pressed around the key`() {
        Harness(basic("""{"type":"basic","from":{"key_code":"f1"},"to":[{"key_code":"c","modifiers":["left_control"]}]}"""))
            .tap("f1").expect("+left_control/left_control", "+c/left_control", "-c/left_control", "-left_control")
    }

    @Test fun `only the last to event is held`() {
        Harness(basic("""{"type":"basic","from":{"key_code":"f1"},"to":[{"key_code":"a"},{"key_code":"b"}]}"""))
            .down("f1").expect("+a", "-a", "+b").up("f1").expect("-b")
    }

    @Test fun `repeat false taps at once`() {
        Harness(basic("""{"type":"basic","from":{"key_code":"f1"},"to":[{"key_code":"a","repeat":false}]}"""))
            .down("f1").wait(1000).expect("+a", "-a").up("f1").expect()
    }

    @Test fun `modifier output applies to other rules`() {
        Harness(basic("""
            {"type":"basic","from":{"key_code":"caps_lock","modifiers":{"optional":["any"]}},"to":[{"key_code":"left_control"}]},
            {"type":"basic","from":{"key_code":"h","modifiers":{"mandatory":["left_control"]}},"to":[{"key_code":"left_arrow"}]}
        """), capsLayout = true).down("caps_lock").tap("h").up("caps_lock")
            .expect("+left_control/left_control", "+left_arrow", "-left_arrow", "-left_control")
    }

    @Test fun `held down replaces to`() {
        val k = Harness(basic(
            """{"type":"basic","from":{"key_code":"a"},"to_if_alone":[{"key_code":"a"}],"to_if_held_down":[{"key_code":"b"}]}""",
            """{"basic.to_if_held_down_threshold_milliseconds":200,"basic.to_if_alone_timeout_milliseconds":200}""",
        ))
        k.tap("a").expect("+a", "-a")
        k.down("a").wait(190).expect().wait(10).expect("+b").up("a").expect("-b")
    }

    @Test fun `another key cancels held down`() {
        Harness(basic("""{"type":"basic","from":{"key_code":"a"},"to_if_held_down":[{"key_code":"b"}]}"""))
            .down("a", "c").wait(1000).up("c", "a").expect("=+c", "=-c")
    }

    @Test fun `delayed action is invoked or canceled`() {
        val k = Harness(basic("""{"type":"basic","from":{"key_code":"a"},"to_delayed_action":{"to_if_invoked":[{"key_code":"1"}],"to_if_canceled":[{"key_code":"2"}]}}"""))
        k.tap("a").wait(600).expect("+1", "-1")
        k.tap("a", "c").expect("+2", "-2", "=+c", "=-c")
        k.wait(1000).expect()
    }

    @Test fun `key up value resets the variable`() {
        val k = Harness(basic("""
            {"type":"basic","from":{"key_code":"spacebar"},"to":[{"set_variable":{"name":"v","value":true,"key_up_value":false}}]},
            {"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"b"}],"conditions":[{"type":"variable_if","name":"v","value":true}]}
        """))
        k.down("spacebar").tap("a").up("spacebar").tap("a").expect("+b", "-b", "=+a", "=-a")
        assertEquals(Value.Bool(false), k.engine.variable("v"))
    }

    @Test fun `from event and any`() {
        Harness(basic("""{"type":"basic","from":{"any":"key_code"},"to":[{"from_event":true,"modifiers":["left_shift"]}]}"""))
            .tap("a").expect("+left_shift/left_shift", "+a/left_shift", "-a/left_shift", "-left_shift")
    }

    @Test fun `device conditions`() {
        val json = basic("""{"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"b"}],"conditions":[{"type":"device_if","identifiers":[{"vendor_id":1,"product_id":2}]}]}""")
        Harness(json, device = DeviceInfo(1, 2)).tap("a").expect("+b", "-b")
        Harness(json, device = DeviceInfo(1, 3)).tap("a").expect("=+a", "=-a")
        val unless = json.replace("device_if", "device_unless")
        Harness(unless, device = DeviceInfo(1, 2)).tap("a").expect("=+a", "=-a")
        Harness(unless, device = DeviceInfo(1, 3)).tap("a").expect("+b", "-b")
    }

    @Test fun `frontmost application`() {
        val k = Harness(basic("""{"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"b"}],"conditions":[{"type":"frontmost_application_if","bundle_identifiers":["^com\\.termux$"]}]}"""))
        k.tap("a").expect("=+a", "=-a")
        k.app = "com.termux"
        k.tap("a").expect("+b", "-b")
    }

    private val simultaneous = basic("""{"type":"basic","from":{"simultaneous":[{"key_code":"j"},{"key_code":"k"}]},"to":[{"key_code":"escape"}]}""")

    @Test fun `simultaneous keys`() {
        Harness(simultaneous).down("j", "k").expect("+escape").up("k").expect("-escape").up("j").expect()
    }

    @Test fun `a lone simultaneous key is delivered after the threshold`() {
        Harness(simultaneous).down("j").expect().wait(50).expect("+j").up("j").expect("-j")
    }

    @Test fun `typing order survives a pending simultaneous key`() {
        Harness(simultaneous).down("j", "a").up("j", "a").expect("+j", "+a", "-j", "-a")
    }

    @Test fun `fast tap of a simultaneous key`() {
        Harness(simultaneous).tap("j").expect("+j", "-j")
    }

    @Test fun `shift released while a key is pending still applies`() {
        Harness(simultaneous.replace(""""simultaneous":""", """"modifiers":{"optional":["any"]},"simultaneous":""")).down("left_shift", "j").up("left_shift").wait(60).up("j")
            .expect("=+left_shift", "=-left_shift", "+j/left_shift", "-j")
    }

    @Test fun `strict order and key up when all`() {
        val k = Harness(basic("""{"type":"basic","from":{"simultaneous":[{"key_code":"j"},{"key_code":"k"}],"simultaneous_options":{"key_down_order":"strict","key_up_when":"all"}},"to":[{"key_code":"escape"}]}"""))
        k.down("j", "k").up("j").expect("+escape").up("k").expect("-escape")
        k.down("k", "j").wait(60).log.let { assertEquals(listOf("=+k", "+j"), it.toList()) }
    }

    @Test fun `modifier held before listening is respected`() {
        val k = Harness(basic("""{"type":"basic","from":{"key_code":"f1","modifiers":{"optional":["any"]}},"to":[{"key_code":"f2"}]}"""))
        k.engine.onKey(KeyInput(Keys.find("f1")!!, true, 0, setOf(Flag.LEFT_SHIFT)))
        k.expect("+f2/left_shift")
    }
}
