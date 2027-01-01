package dev.andkarabiner.app

import android.view.InputDevice
import android.view.KeyEvent
import dev.andkarabiner.app.direct.Server
import dev.andkarabiner.engine.DeviceInfo

data class Keyboard(
    val deviceId: Int,
    val descriptor: String,
    val name: String,
    val vendorId: Int,
    val productId: Int,
    /** Whether the layout now in use turns Caps Lock into Ctrl, as the bundled one does. It can differ per typing language. */
    val capsLockIsCtrl: Boolean,
)

object Keyboards {
    /** A virtual keyboard of ours, which types what is remapped already. */
    fun isOurs(device: InputDevice) = device.name.startsWith(Server.NAME_PREFIX)

    /**
     * The gate for the whole app: only events from devices that pass this are ever looked at.
     *
     * The system marks a device external when it is attached over USB or Bluetooth. Requiring an alphabetic keyboard
     * leaves out headset buttons, remotes and game controllers, which also report themselves as key sources.
     */
    fun isExternalKeyboard(device: InputDevice?): Boolean =
        device != null &&
            !device.isVirtual &&
            !isOurs(device) &&
            device.isExternal &&
            device.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
            device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

    fun connected(): List<Keyboard> = InputDevice.getDeviceIds()
        .map { InputDevice.getDevice(it) }
        .filter(::isExternalKeyboard)
        .map {
            val caps = it!!.getKeyCodeForKeyLocation(KeyEvent.KEYCODE_CAPS_LOCK)
            Keyboard(it.id, it.descriptor, it.name, it.vendorId, it.productId, caps == KeyEvent.KEYCODE_CTRL_LEFT)
        }

    /** For the log: everything [isExternalKeyboard] looks at. */
    fun describe(deviceId: Int, device: InputDevice?): String {
        if (device == null) return "device $deviceId (unknown)"
        val type = if (device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) "alphabetic" else "not alphabetic"
        return "device $deviceId ${device.name} (${if (device.isExternal) "external" else "internal"}, " +
            "${if (device.isVirtual) "virtual, " else ""}$type, sources 0x${device.sources.toString(16)})"
    }

    fun describeAll(): List<String> = InputDevice.getDeviceIds().map { describe(it, InputDevice.getDevice(it)) }

    fun info(device: InputDevice) = DeviceInfo(
        vendorId = device.vendorId,
        productId = device.productId,
        isKeyboard = true,
        isPointingDevice = device.supportsSource(InputDevice.SOURCE_MOUSE),
    )
}
