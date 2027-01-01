package dev.andkarabiner.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class DirectKeyboardTest {
    private class Typed(json: String) {
        val scheduler = FakeScheduler()
        val log = ArrayList<String>()
        private val env = object : Environment {
            override val device = DeviceInfo(1, 2)
            override val connectedDevices = listOf(device)
            override val frontmostApplication: String? = null
        }
        val keyboard = DirectKeyboard(ConfigParser.parse(json).manipulators, env, scheduler) { code, down ->
            log += (if (down) "+" else "-") + (Keys.findByScanCode(code)?.name ?: code)
        }

        fun play(script: String) = apply {
            for (word in script.split(" ")) {
                val name = word.drop(1)
                keyboard.key(name.toIntOrNull() ?: Keys.find(name)!!.scanCode, word[0] == '+')
                scheduler.advance(5)
            }
        }

        fun expect(events: String) = apply {
            assertEquals(events, log.joinToString(" "))
            log.clear()
        }
    }

    private val example = javaClass.getResource("/tab-caps.json")!!.readText()

    @Test fun `without rules everything passes`() {
        Typed("""{"rules": []}""").play("+a -a +left_shift +b -b -left_shift +caps_lock -caps_lock +c -c +999 -999")
            .expect("+a -a +left_shift +b -b -left_shift +caps_lock -caps_lock +c -c +999 -999")
    }

    @Test fun `tab layer`() {
        Typed(example).play("+tab +j -j -tab").expect("+left_arrow -left_arrow")
            .play("+tab -tab").expect("+tab -tab")
    }

    @Test fun `held arrow stays down for the system to repeat`() {
        val t = Typed(example).play("+tab +j")
        t.scheduler.advance(2000)
        t.expect("+left_arrow").play("-j -tab").expect("-left_arrow")
    }

    @Test fun `caps lock is escape alone and control when held`() {
        Typed(example).play("+caps_lock -caps_lock").expect("+escape -escape")
            .play("+a -a").expect("+a -a")
            .play("+caps_lock +c -c -caps_lock").expect("+left_control +c -c -left_control")
            .play("+a -a").expect("+a -a")
    }

    @Test fun `shift selects with the arrows`() {
        Typed(example).play("+left_shift +tab +l -l -tab -left_shift").expect("+left_shift +right_arrow -right_arrow -left_shift")
    }

    @Test fun `command becomes control`() {
        val json = basic("""{"type":"basic","from":{"key_code":"left_command","modifiers":{"optional":["any"]}},"to":[{"key_code":"left_control"}]}""")
        Typed(json).play("+left_command +c -c -left_command").expect("+left_control +c -c -left_control")
    }

    @Test fun `a mandatory modifier is lifted for the key and put back`() {
        val json = basic("""{"type":"basic","from":{"key_code":"h","modifiers":{"mandatory":["control"]}},"to":[{"key_code":"delete_or_backspace"}]}""")
        Typed(json).play("+left_control +h -h +a -a -left_control")
            .expect("+left_control -left_control +delete_or_backspace -delete_or_backspace +left_control +a -a -left_control")
    }

    @Test fun `lifting command does not look like tapping it`() {
        val json = basic("""{"type":"basic","from":{"key_code":"h","modifiers":{"mandatory":["command"]}},"to":[{"key_code":"left_arrow"}]}""")
        Typed(json).play("+left_command +h -h -left_command").expect(
            "+left_command +left_control -left_control -left_command +left_arrow -left_arrow " +
                "+left_command +left_control -left_control -left_command",
        )
    }

    @Test fun `added modifiers are released again`() {
        val json = basic("""{"type":"basic","from":{"key_code":"f1"},"to":[{"key_code":"c","modifiers":["left_control"]}]}""")
        Typed(json).play("+f1 -f1 +a -a").expect("+left_control +c -c -left_control +a -a")
    }

    @Test fun `reset releases everything`() {
        val t = Typed(example).play("+tab +j")
        t.keyboard.reset()
        t.expect("+left_arrow -left_arrow")
    }
}
