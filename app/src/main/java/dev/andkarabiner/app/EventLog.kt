package dev.andkarabiner.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Key events for the debug screen. Off by default and never written to disk, because it contains what is typed. */
object EventLog {
    private const val MAX = 300

    var recording by mutableStateOf(false)
    val lines = mutableStateListOf<String>()

    /** Counted even when not recording: a key that vanished without a trace would be impossible to explain. */
    var undelivered by mutableIntStateOf(0)

    inline fun add(line: () -> String) {
        if (recording) append(line())
    }

    fun append(line: String) {
        lines.add(0, line)
        if (lines.size > MAX) lines.removeAt(lines.lastIndex)
    }

    fun clear() {
        lines.clear()
        undelivered = 0
    }
}
