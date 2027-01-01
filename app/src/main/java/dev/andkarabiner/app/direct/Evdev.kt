package dev.andkarabiner.app.direct

/** See evdev.c. Errors are negative errno values. Only usable in [Server]'s process. */
object Evdev {
    const val EV_SYN = 0
    const val EV_KEY = 1
    const val EV_MSC = 4
    const val EV_LED = 17
    const val EV_REP = 20
    const val SYN_REPORT = 0
    const val SYN_DROPPED = 3
    const val MSC_SCAN = 4
    const val MAX_EVENTS = 64

    external fun open(path: String): Int
    external fun close(fd: Int)
    external fun name(fd: Int): String
    external fun ids(fd: Int): IntArray
    external fun hasKey(fd: Int, code: Int): Boolean
    external fun anyKeyDown(fd: Int): Boolean
    external fun grab(fd: Int, on: Boolean): Int
    external fun clone(source: Int, name: String, keys: IntArray): Int
    external fun read(fd: Int, out: IntArray): Int
    external fun write(fd: Int, events: IntArray): Int
}
