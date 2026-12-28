package dev.andkarabiner.engine

/** One concrete (sided) modifier, like Karabiner's `modifier_flag`. Command is Android's Meta, option is Alt. */
enum class Flag {
    LEFT_CONTROL, LEFT_SHIFT, LEFT_OPTION, LEFT_COMMAND,
    RIGHT_CONTROL, RIGHT_SHIFT, RIGHT_OPTION, RIGHT_COMMAND,
    CAPS_LOCK, FN,
}

/** A modifier name as written in JSON. The first flag is the one pressed when it is used in `to`. */
enum class Modifier(val flags: List<Flag>) {
    ANY(emptyList()),
    CAPS_LOCK(listOf(Flag.CAPS_LOCK)),
    FN(listOf(Flag.FN)),
    COMMAND(listOf(Flag.LEFT_COMMAND, Flag.RIGHT_COMMAND)),
    CONTROL(listOf(Flag.LEFT_CONTROL, Flag.RIGHT_CONTROL)),
    OPTION(listOf(Flag.LEFT_OPTION, Flag.RIGHT_OPTION)),
    SHIFT(listOf(Flag.LEFT_SHIFT, Flag.RIGHT_SHIFT)),
    LEFT_COMMAND(listOf(Flag.LEFT_COMMAND)),
    LEFT_CONTROL(listOf(Flag.LEFT_CONTROL)),
    LEFT_OPTION(listOf(Flag.LEFT_OPTION)),
    LEFT_SHIFT(listOf(Flag.LEFT_SHIFT)),
    RIGHT_COMMAND(listOf(Flag.RIGHT_COMMAND)),
    RIGHT_CONTROL(listOf(Flag.RIGHT_CONTROL)),
    RIGHT_OPTION(listOf(Flag.RIGHT_OPTION)),
    RIGHT_SHIFT(listOf(Flag.RIGHT_SHIFT));

    companion object {
        private val aliases = mapOf(
            "left_gui" to LEFT_COMMAND, "right_gui" to RIGHT_COMMAND,
            "left_alt" to LEFT_OPTION, "right_alt" to RIGHT_OPTION,
        )

        fun parse(name: String): Modifier? =
            aliases[name] ?: entries.firstOrNull { it.name.lowercase() == name }
    }
}

enum class KeyPage { KEYBOARD, CONSUMER, VIRTUAL }

/**
 * A physical key, identified by its Linux scan code: like Karabiner's HID usages, scan codes name a position on the
 * keyboard and do not change with the selected layout.
 */
data class Key(
    val name: String,
    val scanCode: Int,
    val androidKeyCode: Int,
    val page: KeyPage = KeyPage.KEYBOARD,
    val flag: Flag? = null,
)

object Keys {
    val VK_NONE = Key("vk_none", -1, 0, KeyPage.VIRTUAL)

    private val byName = HashMap<String, Key>()
    private val byScanCode = HashMap<Int, Key>()

    /** Names Karabiner knows but which have no Android equivalent; reported as unsupported, not as typos. */
    private val unsupportedNames = setOf(
        "non_us_pound", "execute", "select", "stop", "again", "undo", "cut", "copy", "paste", "find", "menu",
        "locking_caps_lock", "locking_num_lock", "locking_scroll_lock", "keypad_equal_sign_as400",
        "international7", "international8", "international9",
        "lang3", "lang4", "lang5", "lang6", "lang7", "lang8", "lang9",
        "alternate_erase", "sys_req_or_attention", "cancel", "clear", "prior", "return", "separator", "out", "oper",
        "clear_or_again", "cr_sel_or_props", "ex_sel", "power",
        "dashboard", "launchpad", "mission_control", "vk_dashboard", "vk_launchpad", "vk_mission_control",
        "apple_display_brightness_decrement", "apple_display_brightness_increment",
        "apple_top_case_display_brightness_decrement", "apple_top_case_display_brightness_increment",
        "illumination_decrement", "illumination_increment",
        "vk_consumer_illumination_down", "vk_consumer_illumination_up",
    )

    fun find(name: String): Key? = byName[name]
    fun findByScanCode(scanCode: Int): Key? = byScanCode[scanCode]
    fun isKnownButUnsupported(name: String) = name in unsupportedNames
    val all: Collection<Key> get() = byScanCode.values

    private fun add(key: Key, vararg aliases: String) {
        byName[key.name] = key
        aliases.forEach { byName[it] = key }
        byScanCode[key.scanCode] = key
    }

    private fun row(names: List<String>, firstScan: Int, android: (String) -> Int) =
        names.forEachIndexed { i, n -> add(Key(n, firstScan + i, android(n))) }

    init {
        byName["vk_none"] = VK_NONE

        val letter = { n: String -> 29 + (n[0] - 'a') }
        row("qwertyuiop".map { it.toString() }, 16, letter)
        row("asdfghjkl".map { it.toString() }, 30, letter)
        row("zxcvbnm".map { it.toString() }, 44, letter)
        row("1234567890".map { it.toString() }, 2) { 7 + (it[0] - '0') }
        for (i in 1..10) add(Key("f$i", 58 + i, 130 + i))
        add(Key("f11", 87, 141))
        add(Key("f12", 88, 142))
        for (i in 13..24) add(Key("f$i", 170 + i, 313 + i))

        add(Key("escape", 1, 111))
        add(Key("hyphen", 12, 69))
        add(Key("equal_sign", 13, 70))
        add(Key("delete_or_backspace", 14, 67))
        add(Key("tab", 15, 61))
        add(Key("open_bracket", 26, 71))
        add(Key("close_bracket", 27, 72))
        add(Key("return_or_enter", 28, 66))
        add(Key("semicolon", 39, 74))
        add(Key("quote", 40, 75))
        add(Key("grave_accent_and_tilde", 41, 68))
        add(Key("backslash", 43, 73))
        add(Key("comma", 51, 55))
        add(Key("period", 52, 56))
        add(Key("slash", 53, 76))
        add(Key("spacebar", 57, 62))
        add(Key("caps_lock", 58, 115))
        add(Key("non_us_backslash", 86, 73))

        add(Key("left_control", 29, 113, flag = Flag.LEFT_CONTROL))
        add(Key("left_shift", 42, 59, flag = Flag.LEFT_SHIFT))
        add(Key("left_option", 56, 57, flag = Flag.LEFT_OPTION), "left_alt")
        add(Key("left_command", 125, 117, flag = Flag.LEFT_COMMAND), "left_gui")
        add(Key("right_control", 97, 114, flag = Flag.RIGHT_CONTROL))
        add(Key("right_shift", 54, 60, flag = Flag.RIGHT_SHIFT))
        add(Key("right_option", 100, 58, flag = Flag.RIGHT_OPTION), "right_alt")
        add(Key("right_command", 126, 118, flag = Flag.RIGHT_COMMAND), "right_gui")
        add(Key("fn", 464, 119, flag = Flag.FN))

        add(Key("print_screen", 99, 120))
        add(Key("scroll_lock", 70, 116))
        add(Key("pause", 119, 121))
        add(Key("insert", 110, 124))
        add(Key("home", 102, 122))
        add(Key("page_up", 104, 92))
        add(Key("delete_forward", 111, 112))
        add(Key("end", 107, 123))
        add(Key("page_down", 109, 93))
        add(Key("up_arrow", 103, 19))
        add(Key("down_arrow", 108, 20))
        add(Key("left_arrow", 105, 21))
        add(Key("right_arrow", 106, 22))
        add(Key("application", 127, 82))
        add(Key("help", 138, 259))

        add(Key("keypad_num_lock", 69, 143))
        add(Key("keypad_slash", 98, 154))
        add(Key("keypad_asterisk", 55, 155))
        add(Key("keypad_hyphen", 74, 156))
        add(Key("keypad_plus", 78, 157))
        add(Key("keypad_enter", 96, 160))
        add(Key("keypad_period", 83, 158))
        add(Key("keypad_equal_sign", 117, 161))
        add(Key("keypad_comma", 121, 159))
        val pad = intArrayOf(82, 79, 80, 81, 75, 76, 77, 71, 72, 73)
        for (i in 0..9) add(Key("keypad_$i", pad[i], 144 + i))

        add(Key("international1", 89, 217))
        add(Key("international2", 93, 215), "japanese_pc_katakana")
        add(Key("international3", 124, 216))
        add(Key("international4", 92, 214), "japanese_pc_xfer")
        add(Key("international5", 94, 213), "japanese_pc_nfer")
        add(Key("international6", 95, 159))
        add(Key("lang1", 122, 218), "japanese_kana")
        add(Key("lang2", 123, 212), "japanese_eisuu")

        fun consumer(name: String, scan: Int, android: Int, vararg aliases: String) =
            add(Key(name, scan, android, KeyPage.CONSUMER), *aliases)
        consumer("mute", 113, 164)
        consumer("volume_decrement", 114, 25, "volume_down")
        consumer("volume_increment", 115, 24, "volume_up")
        consumer("play_or_pause", 164, 85, "vk_consumer_play")
        consumer("scan_next_track", 163, 87, "vk_consumer_next")
        consumer("scan_previous_track", 165, 88, "vk_consumer_previous")
        consumer("rewind", 168, 89)
        consumer("fast_forward", 208, 90, "fastforward")
        consumer("eject", 161, 129)
        consumer("display_brightness_decrement", 224, 220, "vk_consumer_brightness_down")
        consumer("display_brightness_increment", 225, 221, "vk_consumer_brightness_up")
    }
}
