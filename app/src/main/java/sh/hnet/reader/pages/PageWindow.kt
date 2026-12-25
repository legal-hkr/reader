package sh.hnet.reader.pages

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import sh.hnet.reader.text.Box

/** A part of a page in a window: [height] rows from [top] of the page [pageHeight] pixels high, [at] this far from the window's upper edge. */
data class Strip(val page: Int, val pageHeight: Int, val top: Int, val height: Int, val at: Int)

/** The point of a document at [down] of the height of [page]. */
data class PagePoint(val page: Int, val down: Double)

/** What a small window shows of a document at the place it was left at (LOGIKA §5a, H8). Pages are as wide as the window. */
object PageWindow {
    /**
     * @param gap Between two pages
     * @param heightOf A page's height in the window's pixels; asked only for the pages needed
     * @param snap Where to begin rather than at a height of the page, which may cut a line in two; never lower
     */
    fun strips(height: Int, gap: Int, place: Place, count: Int, heightOf: (Int) -> Int, snap: (page: Int, y: Int) -> Int): List<Strip> {
        var page = place.page.coerceIn(0, count - 1)
        var top = (place.down * heightOf(page)).roundToInt().coerceAtLeast(0)
        // Between two pages
        if (top >= heightOf(page)) {
            if (page < count - 1) {
                page++
                top = 0
            } else {
                top = heightOf(page)
            }
        }
        if (top > 0) top = snap(page, top).coerceIn(0, top)
        // At the document's end the window goes up until it is full
        var below = heightOf(page) - top
        var last = page
        while (below < height && last < count - 1) below += gap + heightOf(++last)
        var missing = height - below
        while (missing > 0) {
            if (top >= missing || page == 0) {
                top = max(0, top - missing)
                break
            }
            missing -= top + gap
            page--
            top = heightOf(page)
        }
        val strips = ArrayList<Strip>()
        var at = 0
        while (at < height && page < count) {
            val whole = heightOf(page)
            val shown = min(whole - top, height - at)
            if (shown > 0) strips += Strip(page, whole, top, shown, at)
            at += shown + gap
            top = 0
            page++
        }
        return strips
    }

    /** The beginning of the line of text that [y] cuts, with a little of the space above it; [y] itself when it cuts none. */
    fun lineStart(lines: List<Box>, y: Double, margin: Double): Double {
        val top = lines.filter { it.top < y && y < it.bottom }.minOfOrNull { it.top } ?: return y
        val above = lines.filter { it.bottom <= top }.maxOfOrNull { it.bottom } ?: 0
        return max(top - margin, (above + top) / 2.0)
    }
}
