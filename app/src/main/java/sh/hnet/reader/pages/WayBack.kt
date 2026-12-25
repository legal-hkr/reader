package sh.hnet.reader.pages

import kotlin.math.abs

/** The way back after a jump: only the last one counts (the owner). From anywhere else Back leads to the beginning of the document, and from there out of it. */
class WayBack {
    /** [sideways]: the phone lay on its side, so the place's zoom is that orientation's. */
    data class Step(val place: Place, val sideways: Boolean)

    // The page the jump has led to
    private var landing = 0

    /** The place the last jump was made from. */
    var last: Step? = null
        private set

    fun left(step: Step, landing: Int) {
        last = step
        this.landing = landing
    }

    /** The reader is back at the last place, or on the way to the beginning. */
    fun forget() {
        last = null
    }

    /** The reader has moved by themselves to [page]: far enough from where the jump had led, that is where they read now. */
    fun readAt(page: Int) {
        if (abs(page - landing) > NEAR_PAGES) forget()
    }

    private companion object {
        const val NEAR_PAGES = 2
    }
}
