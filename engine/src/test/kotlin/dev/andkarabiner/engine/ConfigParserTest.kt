package dev.andkarabiner.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigParserTest {
    private fun errors(json: String) = ConfigParser.parse(json).issues.filter { it.severity == Severity.ERROR }

    @Test fun `accepts every container format`() {
        val m = """{"type":"basic","from":{"key_code":"a"},"to":{"key_code":"b"}}"""
        val rule = """{"description":"r","manipulators":[$m]}"""
        val forms = listOf(
            rule,
            "[$rule]",
            """{"title":"t","rules":[$rule]}""",
            """{"complex_modifications":{"rules":[$rule]}}""",
            """{"global":{},"profiles":[{"name":"x"},{"name":"y","selected":true,"complex_modifications":{"parameters":{"basic.to_if_alone_timeout_milliseconds":123},"rules":[$rule]}}]}""",
        )
        for (f in forms) {
            val c = ConfigParser.parse(f)
            assertEquals(f, 1, c.manipulators.size)
            assertTrue(c.issues.toString(), !c.hasErrors)
        }
        assertEquals(123L, ConfigParser.parse(forms.last()).manipulators[0].parameters.toIfAloneTimeout)
    }

    @Test fun `unsupported features drop the manipulator and say where`() {
        val c = ConfigParser.parse(basic("""
            {"type":"basic","from":{"key_code":"a"},"to":[{"shell_command":"ls"}]},
            {"type":"basic","from":{"key_code":"b"},"to":[{"key_code":"c"}]}
        """))
        assertEquals(1, c.manipulators.size)
        assertEquals("rules[0].manipulators[0].to[0].shell_command", c.issues.single().path)
        assertTrue(c.issues.single().message.contains("not supported"))
    }

    @Test fun `mistakes are errors`() {
        val bad = listOf(
            """{"type":"basic","from":{"key_code":"nope"}}""",
            """{"type":"basic","from":{"key_code":"a"},"too":[]}""",
            """{"type":"basic","from":{"key_code":"a","modifiers":{"mandatory":["ctrl"]}}}""",
            """{"type":"basic","from":{}}""",
            """{"type":"basic"}""",
            """{"from":{"key_code":"a"}}""",
            """{"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"mission_control"}]}""",
            """{"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"caps_lock"}]}""",
            """{"type":"basic","from":{"key_code":"a"},"conditions":[{"type":"input_source_if"}]}""",
            """{"type":"basic","from":{"key_code":"a"},"conditions":[{"type":"variable_if","name":"x"}]}""",
            """{"type":"basic","from":{"key_code":"a"},"to":[{"key_code":"b","lazy":"yes"}]}""",
        )
        for (b in bad) {
            assertEquals(b, 1, errors(basic(b)).size)
            assertEquals(b, 0, ConfigParser.parse(basic(b)).manipulators.size)
        }
        assertEquals(1, errors("{").size)
        assertEquals(1, errors("{}").size)
    }

    @Test fun `disabled rules are kept but not run`() {
        val c = ConfigParser.parse("""[{"description":"r","enabled":false,"manipulators":[{"type":"basic","from":{"key_code":"a"}}]}]""")
        assertEquals(1, c.rules.size)
        assertEquals(0, c.manipulators.size)
    }

    @Test fun `values are typed`() {
        val c = ConfigParser.parse(basic("""{"type":"basic","from":{"key_code":"a"},"to":[{"set_variable":{"name":"a","value":1}},{"set_variable":{"name":"b","value":true}},{"set_variable":{"name":"c","value":"1"}}]}"""))
        assertEquals(
            listOf(Value.Num(1), Value.Bool(true), Value.Str("1")),
            c.manipulators[0].to.map { (it.action as Action.SetVariable).value },
        )
    }

    @Test fun `scan codes are unique`() {
        val names = Keys.all.map { it.name }
        assertEquals(names.size, names.toSet().size)
        assertEquals(58, Keys.find("caps_lock")!!.scanCode)
        assertEquals(54, Keys.find("z")!!.androidKeyCode)
        assertEquals(7, Keys.find("0")!!.androidKeyCode)
    }
}
