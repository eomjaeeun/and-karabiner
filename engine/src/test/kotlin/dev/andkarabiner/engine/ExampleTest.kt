package dev.andkarabiner.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs examples/tab-caps.json, which the build adds to the test resources. */
class ExampleTest {
    private val example = javaClass.getResource("/tab-caps.json")!!.readText()

    private fun keyboard(capsLayout: Boolean = false) = Harness(example, capsLayout)

    @Test fun `profile has no issues`() = assertEquals(emptyList<Issue>(), ConfigParser.parse(example).issues)

    @Test fun `untouched keys are let through`() {
        keyboard().tap("a").down("left_shift").tap("j").up("left_shift")
            .expect("=+a", "=-a", "=+left_shift", "=+j/left_shift", "=-j/left_shift", "=-left_shift")
    }

    @Test fun `tab alone is tab`() {
        keyboard().down("tab").expect().up("tab").expect("+tab", "-tab")
    }

    @Test fun `shift tab alone keeps shift`() {
        keyboard().down("left_shift").tap("tab").up("left_shift")
            .expect("=+left_shift", "+tab/left_shift", "-tab/left_shift", "=-left_shift")
    }

    @Test fun `tab held too long sends nothing`() {
        keyboard().down("tab").wait(1100).up("tab").expect()
    }

    @Test fun `every layer key`() {
        val pairs = listOf(
            "n" to "delete_or_backspace", "m" to "delete_forward",
            "i" to "up_arrow", "j" to "left_arrow", "k" to "down_arrow", "l" to "right_arrow",
        )
        val k = keyboard().down("tab")
        for ((from, to) in pairs) k.tap(from).expect("+$to", "-$to")
        k.up("tab").expect()
        k.tap("j").expect("=+j", "=-j")
    }

    @Test fun `arrow repeats while held and stops on release`() {
        keyboard().down("tab", "j").wait(395 + 100).up("j").wait(500).up("tab")
            .expect("+left_arrow", "*left_arrow", "*left_arrow", "*left_arrow", "-left_arrow")
    }

    @Test fun `rolling between arrows`() {
        keyboard().down("tab", "j", "k").up("j").wait(500).up("k", "tab").log.let { log ->
            assertEquals(listOf("+left_arrow", "+down_arrow", "-left_arrow", "*down_arrow"), log.take(4))
            assertEquals("-down_arrow", log.last())
        }
    }

    @Test fun `layer key released after tab still releases its arrow`() {
        keyboard().down("tab", "j").up("tab").up("j").expect("+left_arrow", "-left_arrow")
    }

    @Test fun `letter pressed before tab is released normally`() {
        keyboard().down("j", "tab").up("j", "tab").expect("=+j", "=-j", "+tab", "-tab")
    }

    @Test fun `shift selects with layer arrows`() {
        keyboard().down("left_shift", "tab").tap("l").up("tab", "left_shift")
            .expect("=+left_shift", "+right_arrow/left_shift", "-right_arrow/left_shift", "=-left_shift")
    }

    @Test fun `alt tab is left to the system`() {
        keyboard().down("left_option").tap("tab").up("left_option")
            .expect("=+left_option", "=+tab/left_option", "=-tab/left_option", "=-left_option")
    }

    @Test fun `caps lock alone is escape`() {
        keyboard().tap("caps_lock").expect("+escape", "-escape")
        keyboard(capsLayout = true).tap("caps_lock").expect("+escape", "-escape")
    }

    @Test fun `with the layout ctrl shortcuts are the original events`() {
        keyboard(capsLayout = true).down("caps_lock").tap("c", "v", "a").up("caps_lock").expect(
            "=+c/left_control", "=-c/left_control",
            "=+v/left_control", "=-v/left_control",
            "=+a/left_control", "=-a/left_control",
        )
    }

    @Test fun `without the layout ctrl shortcuts are sent`() {
        keyboard().down("caps_lock").tap("c").up("caps_lock").expect(
            "+left_control/left_control", "+c/left_control", "-c/left_control", "-left_control",
        )
    }

    @Test fun `caps shift z`() {
        keyboard(capsLayout = true).down("caps_lock", "left_shift").tap("z").up("left_shift", "caps_lock").expect(
            "=+left_shift", "=+z/left_control+left_shift", "=-z/left_control+left_shift", "=-left_shift",
        )
    }

    @Test fun `remapped caps lock does not leave capital letters behind`() {
        val k = keyboard().tap("caps_lock").expect("+escape", "-escape")
        // The system now thinks Caps Lock is on, so the letter has to be corrected.
        k.tap("a").expect("+a", "-a")
        k.tap("caps_lock").expect("+escape", "-escape")
        k.tap("a").expect("=+a", "=-a")
    }

    @Test fun `caps and tab layer combine`() {
        keyboard(capsLayout = true).down("tab", "caps_lock").tap("j").up("caps_lock", "tab").expect(
            "+left_control/left_control", "+left_arrow/left_control", "-left_arrow/left_control", "-left_control",
        )
    }

    @Test fun `reset releases held keys`() {
        val k = keyboard().down("tab", "j").expect("+left_arrow")
        k.engine.reset()
        k.wait(1000).expect("-left_arrow")
    }
}
