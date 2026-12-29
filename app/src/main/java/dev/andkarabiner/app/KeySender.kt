package dev.andkarabiner.app

import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import dev.andkarabiner.engine.Flag
import dev.andkarabiner.engine.KeyOutput
import dev.andkarabiner.engine.KeyPage
import dev.andkarabiner.engine.OutputSink

/**
 * Delivers key events to the app in front through the accessibility service's own connection to the focused editor
 * (Android 13+). The user's keyboard app stays selected and keeps working.
 *
 * That connection exists only while something that accepts text has focus. Without it, arrow keys still work through
 * global actions; other keys cannot be delivered without root or ADB-level permission and are counted in [EventLog].
 */
class KeySender(
    private val service: AccessibilityService,
    private val deviceId: Int,
    private val order: NativeOrder,
) : OutputSink {
    private val downTimes = HashMap<Int, Long>()

    override fun send(output: KeyOutput) = order.send { sendNow(output) }

    private fun sendNow(output: KeyOutput) {
        val delivered = deliver(output)
        if (!delivered && output.down && output.repeat == 0) EventLog.undelivered++
        EventLog.add {
            val action = if (!output.down) "up" else if (output.repeat > 0) "repeat" else "down"
            "→ ${output.key.name} $action ${output.flags.describe()}${if (delivered) "" else " (not delivered)"}"
        }
    }

    private fun deliver(o: KeyOutput): Boolean {
        if (o.key.page == KeyPage.CONSUMER) return deliverConsumer(o)
        val connection = service.inputMethod?.currentInputConnection
        if (connection != null) {
            connection.sendKeyEvent(event(o))
            return true
        }
        val action = GLOBAL_ACTIONS[o.androidKeyCode] ?: return false
        return if (o.down) service.performGlobalAction(action) else true
    }

    private fun event(o: KeyOutput): KeyEvent {
        val now = SystemClock.uptimeMillis()
        val downTime = if (o.down && o.repeat == 0) now.also { downTimes[o.androidKeyCode] = it } else downTimes[o.androidKeyCode] ?: now
        if (!o.down) downTimes.remove(o.androidKeyCode)
        return KeyEvent(
            downTime, now, if (o.down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, o.androidKeyCode, o.repeat,
            o.flags.toMetaState(), deviceId, o.key.scanCode, 0, InputDevice.SOURCE_KEYBOARD,
        )
    }

    private fun deliverConsumer(o: KeyOutput): Boolean {
        val audio = service.getSystemService(AudioManager::class.java)
        val volume = when (o.androidKeyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
            KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            KeyEvent.KEYCODE_VOLUME_MUTE -> AudioManager.ADJUST_TOGGLE_MUTE
            else -> null
        }
        if (volume != null) {
            if (o.down) audio.adjustSuggestedStreamVolume(volume, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
        } else if (o.repeat == 0) {
            audio.dispatchMediaKeyEvent(event(o))
        }
        return true
    }

    private companion object {
        val GLOBAL_ACTIONS = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to AccessibilityService.GLOBAL_ACTION_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN to AccessibilityService.GLOBAL_ACTION_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to AccessibilityService.GLOBAL_ACTION_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT to AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT,
        )
    }
}

private val META = listOf(
    Flag.LEFT_CONTROL to (KeyEvent.META_CTRL_LEFT_ON to KeyEvent.META_CTRL_ON),
    Flag.RIGHT_CONTROL to (KeyEvent.META_CTRL_RIGHT_ON to KeyEvent.META_CTRL_ON),
    Flag.LEFT_SHIFT to (KeyEvent.META_SHIFT_LEFT_ON to KeyEvent.META_SHIFT_ON),
    Flag.RIGHT_SHIFT to (KeyEvent.META_SHIFT_RIGHT_ON to KeyEvent.META_SHIFT_ON),
    Flag.LEFT_OPTION to (KeyEvent.META_ALT_LEFT_ON to KeyEvent.META_ALT_ON),
    Flag.RIGHT_OPTION to (KeyEvent.META_ALT_RIGHT_ON to KeyEvent.META_ALT_ON),
    Flag.LEFT_COMMAND to (KeyEvent.META_META_LEFT_ON to KeyEvent.META_META_ON),
    Flag.RIGHT_COMMAND to (KeyEvent.META_META_RIGHT_ON to KeyEvent.META_META_ON),
    Flag.CAPS_LOCK to (KeyEvent.META_CAPS_LOCK_ON to 0),
    Flag.FN to (KeyEvent.META_FUNCTION_ON to 0),
)

fun Set<Flag>.toMetaState(): Int = META.fold(0) { meta, (flag, bits) -> if (flag in this) meta or bits.first or bits.second else meta }

fun metaStateToFlags(meta: Int): Set<Flag> = META.filter { (_, bits) -> meta and bits.first != 0 }.mapTo(HashSet()) { it.first }

fun Set<Flag>.describe(): String = if (isEmpty()) "" else sorted().joinToString("+", "[", "]") { it.name.lowercase() }
