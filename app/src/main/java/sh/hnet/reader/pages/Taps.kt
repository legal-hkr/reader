package sh.hnet.reader.pages

/** Tells a tap from the second one of a double tap (LOGIKA §3). Times in milliseconds, places in pixels. */
class Taps(private val doubleTapTime: Long, private val doubleTapSlop: Float) {
    enum class Tap { NONE, FIRST, DOUBLE }

    private var time = 0L
    private var x = 0f
    private var y = 0f
    private var waiting = false
    private var second = false
    private var followed = false

    /** A finger was put down. True when it may be the second tap of a double one: then the first is no longer a tap on its own. */
    fun pressed(time: Long, x: Float, y: Float): Boolean {
        second = waiting && isNear(time, x, y)
        waiting = false
        return second
    }

    /** A tap opened a link, which waits for no second one. */
    fun followed(time: Long, x: Float, y: Float) {
        remember(time, x, y)
        followed = true
    }

    /** Asked before [pressed]. True for the second press of a double tap on a link: the first one has done it all, and this one mustn't stop the jump. */
    fun repeats(time: Long, x: Float, y: Float): Boolean = (followed && isNear(time, x, y)).also { followed = false }

    private fun isNear(time: Long, x: Float, y: Float): Boolean {
        val dx = x - this.x
        val dy = y - this.y
        return time - this.time <= doubleTapTime && dx * dx + dy * dy <= doubleTapSlop * doubleTapSlop
    }

    private fun remember(time: Long, x: Float, y: Float) {
        this.time = time
        this.x = x
        this.y = y
    }

    /** A finger that didn't move was lifted. [stopped]: it had stopped a fling, which is all it did, or it [repeats] a tap on a link. */
    fun lifted(time: Long, x: Float, y: Float, stopped: Boolean): Tap {
        if (stopped) return Tap.NONE
        if (second) {
            second = false
            return Tap.DOUBLE
        }
        remember(time, x, y)
        waiting = true
        return Tap.FIRST
    }

    /** The press became a drag, a pinch or a long press. True when the tap before it was held back for it, and so counts on its own after all. */
    fun interrupted(): Boolean = second.also { second = false }
}
