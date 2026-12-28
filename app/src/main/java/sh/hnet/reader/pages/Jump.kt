package sh.hnet.reader.pages

import kotlin.math.abs
import kotlin.math.sign

/**
 * The way to another [place], as AktyPrawne's glide to an article (the owner, 25 Dec 2026, over SPEC §6.14): all the way when it is within a screen, else from just before it (just after it, going back), so that the longest document takes as short a moment. A place with another zoom is one further off: the zoom is there at once. In the one-page view another page comes from the side in the same way, the next one with the page it takes over from (LOGIKA §5h, J5).
 */
class Jump(private val start: Viewport, private val place: Place) {
    private val zooms = abs(place.zoom / start.zoom - 1) > SAME_ZOOM
    private val end = end(start.layout)
    private val whole = if (zooms) position(end.place()) - position(start.place()) else end.y - start.y

    /** How many pages of the one-page view it goes on by; 0 within a page. */
    private val turn = if (start.frame.leaf != null) end.position - start.position else 0.0

    /** The place is further than a screen away: what lies between is never seen. */
    val isFar: Boolean = zooms || if (turn != 0.0) abs(turn) > FEW_PAGES else abs(whole) > start.frame.height
    private val way = if (isFar) sign(whole) * start.frame.height / GLIDE_SHARE else whole
    private val aside = if (isFar) 0.0 else end.x - start.x

    /** False when the place is where the view already stands. */
    val isAway: Boolean = zooms || turn != 0.0 || abs(whole) >= 1 || abs(aside) >= 1

    /** The view at a [part] of the way, from 0 to 1; a spring may go a little past the end. [layout] may know more pages than at the start. */
    fun at(layout: PageLayout, part: Double): Viewport = when {
        turn == 0.0 -> end(layout).movedBy(aside * (part - 1), way * (part - 1))
        // Never past the page: the next one would show at its side
        isFar -> end(layout).arriving(start, sign(turn) / GLIDE_SHARE * (1 - part).coerceAtLeast(0.0), isAlone = true)
        else -> end(layout).arriving(start, turn * (1 - part).coerceAtLeast(0.0), isAlone = false)
    }

    fun end(layout: PageLayout): Viewport = Viewport.at(layout, start.frame, place)

    private fun position(place: Place): Double = place.page + place.down

    companion object {
        /** The part of the screen a move to a place further off is seen over. */
        const val GLIDE_SHARE = 3
        private const val SAME_ZOOM = 0.001

        /** The next page, also while the one before it is still on its way. */
        private const val FEW_PAGES = 1.999
    }
}
