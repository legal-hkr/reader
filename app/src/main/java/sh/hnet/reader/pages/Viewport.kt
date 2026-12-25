package sh.hnet.reader.pages

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The view's own measures in pixels. [top] and [bottom] are the room the document always keeps under the top bar and the toolbar, whether they show or not (SPEC §5.1).
 */
data class Frame(val width: Int, val height: Int, val top: Int, val bottom: Int, val gap: Double)

/**
 * A place in the document (LOGIKA §2.2), the one true record of where the reader is: the page, the point of it (as fractions of its height and width) that stands at the start of the line under the top bar, and the zoom relative to the width. It survives a turn, another window size and a page above turning out to be higher.
 */
data class Place(val page: Int, val down: Double, val across: Double, val zoom: Double) {
    companion object {
        val START = Place(0, 0.0, 0.0, 1.0)
    }
}

/** A page's rectangle on the screen, in whole pixels, so that what is drawn sharp stays sharp. */
data class PageRect(val left: Int, val top: Int, val width: Int, val height: Int) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
}

/**
 * What of the document the view shows (LOGIKA §2). [y] is the point of the document at the line under the top bar and [x] the one at the start edge, in pixels at this zoom. Doubles: 2000 pages at zoom 8 are some 29 million pixels, more than a Float can count one by one. Always within the document's limits; every change makes a new one.
 */
class Viewport private constructor(val layout: PageLayout, val frame: Frame, val zoom: Double, val x: Double, val y: Double) {
    /** The width of a page in pixels. */
    private val unit: Double get() = frame.width * zoom
    private val gap: Double get() = frame.gap * zoom

    private val contentHeight: Double get() = layout.top(layout.count) * unit + (layout.count - 1) * gap

    /** Pages narrower than the view stand in its middle. */
    private val margin: Double get() = max(0.0, (frame.width - unit) / 2)

    private fun pageTop(page: Int): Double = layout.top(page) * unit + page * gap

    /** The page at a height of the document; the gap under a page counts as that page. */
    private fun pageAt(height: Double): Int {
        var low = 0
        var high = layout.count - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (pageTop(middle) <= height) low = middle else high = middle - 1
        }
        return low
    }

    fun rect(page: Int): PageRect {
        val top = frame.top + pageTop(page) - y
        return PageRect((margin - x).roundToInt(), top.roundToInt(), unit.roundToInt(), (layout.ratio(page) * unit).roundToInt().coerceAtLeast(1))
    }

    /** The pages on the screen, and those up to [extra] pixels above and below it. */
    fun visiblePages(extra: Int = 0): IntRange {
        val start = y - frame.top
        return pageAt(start - extra)..pageAt(start + frame.height + extra)
    }

    /** The page that covers most of the screen, the first of equal ones (SPEC §6.2.1). */
    fun currentPage(): Int = visiblePages().maxByOrNull { shown(it) } ?: 0

    /** How many pixels of the page's height are on the screen. */
    fun shown(page: Int): Int {
        val rect = rect(page)
        return (min(rect.bottom, frame.height) - max(rect.top, 0)).coerceAtLeast(0)
    }

    fun place(): Place {
        val page = pageAt(y)
        return Place(page, (y - pageTop(page)) / (layout.ratio(page) * unit), x / unit, zoom)
    }

    /** From the whole page on the screen, never smaller than a quarter of the width (a till receipt 3 m long), and never above the width (LOGIKA §2.3). */
    val minZoom: Double get() = (frame.height / (layout.ratio(currentPage()) * frame.width)).coerceIn(LOWEST_ZOOM, 1.0)

    /** Moved by [dx] and [dy] pixels of the document: down and to the end are positive. */
    fun movedBy(dx: Double, dy: Double): Viewport = of(layout, frame, zoom, x + dx, y + dy)

    /** Another zoom, with the point of the document at [focusX], [focusY] on the screen staying there – or moving to [toX], [toY] with the fingers – as far as the document's edges allow. */
    fun zoomedTo(target: Double, focusX: Double, focusY: Double, toX: Double = focusX, toY: Double = focusY): Viewport {
        // A page scrolled to may allow less than the zoom it came with: that never makes it jump
        val next = target.coerceIn(min(minZoom, zoom), MAX_ZOOM)
        val change = next / zoom
        val nextMargin = max(0.0, (frame.width - frame.width * next) / 2)
        val nextX = (x + focusX - margin) * change - toX + nextMargin
        val nextY = (y + focusY - frame.top) * change - (toY - frame.top)
        return of(layout, frame, next, nextX, nextY)
    }

    /** The same place in a layout that knows more pages: nothing on the screen moves (LOGIKA §2.2). */
    fun with(layout: PageLayout): Viewport = at(layout, frame, place())

    companion object {
        const val MAX_ZOOM = 8.0
        const val LOWEST_ZOOM = 0.25

        fun at(layout: PageLayout, frame: Frame, place: Place): Viewport {
            val page = place.page.coerceIn(0, layout.count - 1)
            val zoom = place.zoom.coerceIn(LOWEST_ZOOM, MAX_ZOOM)
            val unit = frame.width * zoom
            val y = layout.top(page) * unit + page * frame.gap * zoom + place.down * layout.ratio(page) * unit
            return of(layout, frame, zoom, place.across * unit, y)
        }

        private fun of(layout: PageLayout, frame: Frame, zoom: Double, x: Double, y: Double): Viewport {
            val free = Viewport(layout, frame, zoom, x, y)
            val lowest = max(0.0, free.contentHeight - (frame.height - frame.top - frame.bottom))
            val furthest = max(0.0, free.unit - frame.width)
            return Viewport(layout, frame, zoom, x.coerceIn(0.0, furthest), y.coerceIn(0.0, lowest))
        }
    }
}
