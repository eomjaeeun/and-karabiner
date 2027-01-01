package dev.andkarabiner.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.andkarabiner.app.direct.Direct
import dev.andkarabiner.engine.ConfigParser
import dev.andkarabiner.engine.DeviceInfo
import dev.andkarabiner.engine.Engine
import dev.andkarabiner.engine.Environment
import dev.andkarabiner.engine.KeyInput
import dev.andkarabiner.engine.Keys
import dev.andkarabiner.engine.Scheduler

/** Receives hardware key events before apps do and runs those from external keyboards through an [Engine]. */
class RemapService : AccessibilityService(), InputManager.InputDeviceListener {
    private val handler = Handler(Looper.getMainLooper())
    private val order = NativeOrder(handler)
    private val engines = HashMap<Int, Engine>()
    private var frontmost: String? = null
    private var connected: List<DeviceInfo> = emptyList()
    private val onSettingsChanged: () -> Unit = { dropEngines() }

    private val scheduler = object : Scheduler {
        override fun now() = SystemClock.uptimeMillis()

        override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
            val runnable = Runnable { task() }
            handler.postDelayed(runnable, delayMillis)
            return { handler.removeCallbacks(runnable) }
        }
    }

    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onUpdateSelection(
            oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int,
        ) = order.cursorMoved()

        override fun onFinishInput() = order.release()
    }

    override fun onServiceConnected() {
        Store.init(this)
        Store.addListener(onSettingsChanged)
        getSystemService(InputManager::class.java).registerInputDeviceListener(this, handler)
        refreshConnected()
        running = true
        Direct.init(this)
        Direct.resume()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        running = false
        Store.removeListener(onSettingsChanged)
        getSystemService(InputManager::class.java).unregisterInputDeviceListener(this)
        dropEngines()
        order.release()
        return super.onUnbind(intent)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val device = InputDevice.getDevice(event.deviceId)
        if (device != null && Keyboards.isOurs(device)) return false
        if (device == null || !Keyboards.isExternalKeyboard(device)) return skip(event, device, "not an external keyboard")
        val settings = Store.settings
        if (!settings.enabled) return skip(event, device, "remapping is switched off")
        if (!settings.keyboard(device.descriptor).enabled) return skip(event, device, "this keyboard is switched off")

        val key = Keys.findByScanCode(event.scanCode)
        val down = event.action == KeyEvent.ACTION_DOWN
        if (key == null) {
            EventLog.add { "${device.name}: unknown scan code ${event.scanCode} (${KeyEvent.keyCodeToString(event.keyCode)}), left alone" }
            return false
        }
        val engine = engines.getOrPut(event.deviceId) { createEngine(device) }
        if (down && event.repeatCount > 0) return engine.onNativeRepeat(key).also { if (!it) notePassed(event) }

        val flags = metaStateToFlags(event.metaState)
        EventLog.add { "${device.name}: ${key.name} ${if (down) "down" else "up"} ${flags.describe()}" }
        val consumed = engine.onKey(KeyInput(key, down, event.eventTime, flags, event.keyCode))
        if (!consumed) {
            EventLog.add { "→ unchanged" }
            if (down) notePassed(event)
        }
        return consumed
    }

    /** Leaves out which key it was: these devices are none of the app's business. */
    private fun skip(event: KeyEvent, device: InputDevice?, reason: String): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) EventLog.add { "skipped, $reason: ${Keyboards.describe(event.deviceId, device)}" }
        return false
    }

    private fun notePassed(event: KeyEvent) {
        if (event.isPrintingKey && !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed) order.letterPassed()
    }

    private fun createEngine(device: InputDevice): Engine {
        val settings = Store.settings
        val config = ConfigParser.parse(settings.profiles.getValue(settings.profileFor(device.descriptor)))
        val info = Keyboards.info(device)
        return Engine(
            config.manipulators,
            object : Environment {
                override val device = info
                override val connectedDevices get() = connected
                override val frontmostApplication get() = frontmost
            },
            scheduler,
            KeySender(this, device.id, order),
        )
    }

    private fun dropEngines() {
        engines.values.forEach { it.reset() }
        engines.clear()
    }

    private fun refreshConnected() {
        connected = Keyboards.connected().map { DeviceInfo(it.vendorId, it.productId) }
        Direct.keyboardsChanged()
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshConnected()

    override fun onInputDeviceRemoved(deviceId: Int) {
        engines.remove(deviceId)?.reset()
        refreshConnected()
    }

    // Also called when the user picks another keyboard layout; held keys and rules stay valid.
    override fun onInputDeviceChanged(deviceId: Int) = refreshConnected()

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val name = event.packageName?.toString() ?: return
        // Overlays such as the notification shade or a keyboard are not the app in front.
        if (packageManager.getLaunchIntentForPackage(name) == null) return
        frontmost = name
        Direct.setFrontmost(name)
    }

    override fun onInterrupt() = Unit

    companion object {
        var running by mutableStateOf(false)
            private set
    }
}
