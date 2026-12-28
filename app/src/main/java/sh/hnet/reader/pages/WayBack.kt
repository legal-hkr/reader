package sh.hnet.reader.pages

import kotlin.math.abs

/** The way back after a jump: only the last one counts (the owner). From anywhere else Back leads to the beginning of the document, and from there out of it. */
class WayBack {
    /** [sideways]: the phone lay on its side, so the place's zoom is that orientation's. [page]: the one that was read; the place may begin at the end of the one before. */
    data class Step(val place: Place, val sideways: Boolean, val page: Int = place.page)

    // The page the jump has led to
    private var landing = 0

    // Pages are being tried one after another from the strip beside the page
    private var trying = false

    /** The place the last jump was made from. */
    var last: Step? = null
        private set

    fun left(step: Step, landing: Int) {
        last = step
        this.landing = landing
        trying = false
    }

    /** One page more was tried from the strip: all of them until [triesOver] are one jump, made from where the first one began (SPEC §6.10.4). */
    fun tried(step: Step, landing: Int) {
        if (!trying || last == null) last = step
        this.landing = landing
        trying = true
    }

    /** The strip was closed while the reader stood at [page]: what they looked at on the way there was part of the search. */
    fun triesOver(page: Int) {
        if (trying) landing = page
        trying = false
    }

    /** The pages are another width now, so the zoom of the last place means nothing any more. */
    fun dropZoom() {
        last = last?.let { it.copy(place = it.place.copy(zoom = 1.0)) }
    }

    /** The reader is back at the last place, or on the way to the beginning. */
    fun forget() {
        last = null
        trying = false
    }

    /** The reader has moved by themselves to [page]: far enough from where the jump had led, that is where they read now. */
    fun readAt(page: Int) {
        if (!trying && abs(page - landing) > NEAR_PAGES) forget()
    }

    private companion object {
        const val NEAR_PAGES = 2
    }
}
