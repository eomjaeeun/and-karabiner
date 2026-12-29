package dev.andkarabiner.app

import android.os.Handler

/**
 * Keeps sent keys behind letters that were let through just before them.
 *
 * A letter travels through the user's keyboard app while a sent key goes straight to the editor, so on a busy device
 * an arrow could overtake the letter typed before it. The editor reports a cursor change once a letter has arrived;
 * until then, sent keys wait, at most [TIMEOUT_MILLIS] because not every app reports one.
 */
class NativeOrder(private val handler: Handler) {
    private var pending = 0
    private val waiting = ArrayDeque<() -> Unit>()
    private val giveUp = Runnable { release() }

    /** A letter is about to reach the app by itself. Anything still waiting was pressed earlier, so it goes first. */
    fun letterPassed() {
        flush()
        pending++
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, TIMEOUT_MILLIS)
    }

    fun cursorMoved() {
        if (pending > 0 && --pending == 0) release()
    }

    fun send(task: () -> Unit) {
        if (pending == 0) task() else waiting += task
    }

    fun release() {
        handler.removeCallbacks(giveUp)
        pending = 0
        flush()
    }

    private fun flush() {
        while (waiting.isNotEmpty()) waiting.removeFirst()()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 150L
    }
}
