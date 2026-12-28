package dev.andkarabiner.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Never does anything: the system only reads the layouts listed in this receiver's metadata. */
class KeyboardLayoutReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
