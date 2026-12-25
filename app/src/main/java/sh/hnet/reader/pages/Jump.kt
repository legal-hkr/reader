package sh.hnet.reader.pages

import kotlin.math.abs
import kotlin.math.sign

/**
 * The way to the beginning of [page], as AktyPrawne's glide to an article (the owner, 25 Dec 2026, over SPEC §6.14): all the way when it is within a screen, else from just before it (just after it, going back), so that the longest document takes as short a moment.
 */
class Jump(private val start: Viewport, page: Int) {
    private val place = start.topOf(page)
    private val whole = end(start.layout).y - start.y

    /** The place is further than a screen away: what lies between is never seen. */
    val isFar: Boolean = abs(whole) > start.frame.height
    private val way = if (isFar) sign(whole) * start.frame.height / GLIDE_SHARE else whole

    /** The view at a [part] of the way, from 0 to 1; a spring may go a little past the end. [layout] may know more pages than at the start. */
    fun at(layout: PageLayout, part: Double): Viewport = end(layout).movedBy(0.0, way * (part - 1))

    fun end(layout: PageLayout): Viewport = Viewport.at(layout, start.frame, place)

    companion object {
        /** The part of the screen a move to a place further off is seen over. */
        const val GLIDE_SHARE = 3
    }
}
