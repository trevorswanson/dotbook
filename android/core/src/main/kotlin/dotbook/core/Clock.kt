package dotbook.core

/** Hybrid logical clock. A stamp is "<9 base-36 digits of ms>-<3 of counter>-<device>", and sorts in time order. */
class Clock(val node: String, private val wall: () -> Long = System::currentTimeMillis) {
    private var ms = 0L
    private var counter = 0
    /** Server time minus device time. */
    var offset = 0L

    @Synchronized
    fun next(): String {
        val now = wall() + offset
        if (now > ms) {
            ms = now
            counter = 0
        } else if (++counter >= 36 * 36 * 36) {
            ms++
            counter = 0
        }
        return stamp(ms, counter, node)
    }

    /** The time, as the server has it. */
    fun now() = wall() + offset

    /** Never hand out a stamp older than one already seen. */
    @Synchronized
    fun saw(ts: String) {
        val seen = stampMs(ts)
        val count = ts.substring(10, 13).toInt(36)
        if (seen > ms) {
            ms = seen
            counter = count
        } else if (seen == ms) counter = maxOf(counter, count)
    }

    /** Start over from the server's time, after it refused a stamp from the future. */
    @Synchronized
    fun reset(serverNow: Long) {
        offset = serverNow - wall()
        ms = serverNow - 1
        counter = 0
    }

    companion object {
        fun stamp(ms: Long, counter: Int, node: String) =
            "${ms.toString(36).padStart(9, '0')}-${counter.toString(36).padStart(3, '0')}-$node"

        fun stampMs(ts: String) = ts.take(9).toLong(36)
    }
}

private val random = java.security.SecureRandom()

fun randomId(length: Int = 14) =
    String(CharArray(length) { "0123456789abcdefghijklmnopqrstuvwxyz"[random.nextInt(36)] })
