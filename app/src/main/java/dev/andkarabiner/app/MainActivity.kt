package dev.andkarabiner.app

import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.andkarabiner.app.direct.Direct
import dev.andkarabiner.app.ui.App

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Store.init(this)
        Direct.init(this)
        Direct.resume()
        setContent { App() }
    }

    /** Shows in the log what still reaches this screen, so that a key the service never got can be told from one that never arrived. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) EventLog.add {
            val device = Keyboards.describe(event.deviceId, InputDevice.getDevice(event.deviceId))
            "this screen got ${KeyEvent.keyCodeToString(event.keyCode)}, scan code ${event.scanCode}, from $device"
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        if (isFinishing) {
            EventLog.recording = false
            Direct.setLogging(false)
        }
        super.onDestroy()
    }
}
