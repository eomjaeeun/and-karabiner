package dev.andkarabiner.app

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import android.widget.EditText

/**
 * Target app for e2e/test.py: a plain text field that logs every key event it receives. Debug builds only.
 * The `profile` extra (Base64 of Karabiner JSON) replaces the first profile.
 */
class EchoActivity : Activity() {
    private lateinit var field: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra("profile")?.let {
            Store.init(this)
            val name = Store.settings.profiles.keys.first()
            Store.saveProfile(name, name, Base64.decode(it, Base64.DEFAULT).decodeToString())
        }
        field = EditText(this)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { Log.i(TAG, "text \"$s\"") }
        })
        val padding = (96 * resources.displayMetrics.density).toInt()
        field.setPadding(padding, padding, padding, padding)
        setContentView(field)
        field.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Log.i(TAG, "ready")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action = when {
            event.action == KeyEvent.ACTION_UP -> "up"
            event.repeatCount > 0 -> "repeat"
            else -> "down"
        }
        val mods = listOfNotNull(
            "ctrl".takeIf { event.isCtrlPressed }, "shift".takeIf { event.isShiftPressed },
            "alt".takeIf { event.isAltPressed }, "caps".takeIf { event.isCapsLockOn },
        ).joinToString("+")
        Log.i(TAG, "key ${KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")} $action [$mods]")
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val TAG = "Echo"
    }
}
