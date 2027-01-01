package dev.andkarabiner.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.andkarabiner.app.direct.Direct

/** Stands in for typing the code into the pairing notification, for e2e/test.py. Debug builds only. */
class PairTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Store.init(context)
        Direct.init(context)
        val pending = goAsync()
        Direct.pair(intent.getStringExtra("code")!!) {
            Log.i("Echo", "paired ${Direct.status} ${Direct.problem} ${Direct.detail}")
            pending.finish()
        }
    }
}
