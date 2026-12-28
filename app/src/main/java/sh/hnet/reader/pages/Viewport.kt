package sh.hnet.reader.pages

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The view's own measures in pixels. [top] is the room under the top bar, only the camera's when that is hidden (the owner, 26 Dec 2026); [bottom] the one the document always keeps under the toolbar, whether it shows or not. [side] is the same at both edges: a page starts between them, clear of the camera, and one that is wider goes on under them, but can always be moved out from there. [page] is a page's width at the zoom of 1: all there is between the sides, except on a tablet (SPEC §10). [sideways]: the window is wider than high, whatever the strip of pages has left of it.
 */
data class Frame(val width: Int, val height: Int, val top: Int, val bottom: Int, val gap: Double, val side: Int = 0, val page: Int = width - 2 * side, val sideways: Boolean = width > height) {
    /** Between the sides. */
    val room: Int get() = width - 2 * side

    /** Where a page [wide] pixels wide begins: one that is narrower than the room stands in its middle. */
    fun start(wide: Double): Double = side + max(0.0, (room - wide) / 2)
}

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
 * What of the document the view shows (LOGIKA §2). [y] is the point of the document at the line under the top bar and [x] the one at the start of the room between the sides, in pixels at this zoom. Doubles: 2000 pages at zoom 8 are some 29 million pixels, more than a Float can count one by one. Always within the document's limits; every change makes a new one.
 */
class Viewport private constructor(val layout: PageLayout, val frame: Frame, val zoom: Double, val x: Double, val y: Double) {
    /** The width of a page in pixels. */
    private val unit: Double get() = frame.page * zoom
    private val gap: Double get() = frame.gap * zoom

    private val contentHeight: Double get() = layout.top(layout.count) * unit + (layout.count - 1) * gap

    private val margin: Double get() = frame.start(unit)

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

    /** The page at the line under the top bar and those above it, each counted as one whatever its height. */
    private val passed: Double
        get() {
            val page = pageAt(y)
            return page + ((y - pageTop(page)) / (layout.ratio(page) * unit)).coerceAtMost(1.0)
        }

    private val atEnd: Viewport get() = of(layout, frame, zoom, x, contentHeight)

    /** How much of the way through the document is behind, from 0 to 1, evenly by pages (SPEC §6.3.1). */
    val progress: Double get() = atEnd.passed.let { if (it > 0) (passed / it).coerceIn(0.0, 1.0) else 0.0 }

    /** The document stands at its beginning, or so little below it that going there would hardly be seen. */
    val isAtStart: Boolean get() = y <= gap

    /** The same of a [place] that may not be the one shown. */
    fun isStart(place: Place): Boolean = place.page <= 0 && place.down * layout.ratio(0) * unit <= gap

    /** The place to keep when the room under the top bar grows to that of [other]: at the end of the document its end, else the line at the top. */
    fun placeUnder(other: Frame): Place = if (!isAtStart && y >= atEnd.y - 0.5) at(layout, other, place()).atEnd.place() else place()

    /** The same zoom at another [part] of the way: what [progress] says of the view given back. */
    fun atProgress(part: Double): Viewport {
        val end = atEnd
        if (part >= 1) return end
        val to = part.coerceAtLeast(0.0) * end.passed
        val page = to.toInt().coerceAtMost(layout.count - 1)
        return at(layout, frame, Place(page, to - page, x / unit, zoom))
    }

    /** The place where [page] begins, at this zoom: with the gap before it under the top bar, as it stands between two pages. The first page has none. */
    fun topOf(page: Int): Place = if (page <= 0) Place(0, 0.0, x / unit, zoom) else Place(page - 1, 1.0, x / unit, zoom)

    /**
     * The place where [spot] stands under the top bar at this zoom, with the same gap over it as [topOf] leaves over a page. Sideways nothing changes, unless the spot lies outside the screen.
     */
    fun placeOf(spot: Spot): Place {
        val page = spot.page.coerceIn(0, layout.count - 1)
        val height = layout.ratio(page) * unit
        val under = spot.down.coerceIn(0.0, 1.0) * height - gap
        val top = topOf(page)
        val seen = spot.across?.let { it * unit }?.takeIf { isWiderThanRoom && (it < x || it > x + frame.room) }
        val across = if (seen != null) (seen - gap).coerceAtLeast(0.0) / unit else top.across
        return if (under > 0) Place(page, under / height, across, zoom) else top.copy(across = across)
    }

    /** The height between the bars: under the top one and over the room of the toolbar and the keyboard. */
    private val free: Int get() = (frame.height - frame.bottom - frame.top).coerceAtLeast(0)

    /** Whether a [part] of a page is seen whole, clear of the bars. */
    fun shows(page: Int, part: PageBox): Boolean {
        val rect = rect(page)
        val top = rect.top + part.top * rect.height
        val bottom = rect.top + part.bottom * rect.height
        val left = rect.left + part.left * rect.width
        val right = rect.left + part.right * rect.width
        return top >= frame.top && bottom <= frame.top + free && left >= 0 && right <= frame.width
    }

    /** The place where a [part] of a page stands a third of the way down between the bars, at this zoom. Sideways it comes to the middle, unless it is seen already. */
    fun placeShowing(page: Int, part: PageBox): Place {
        val left = part.left * unit
        val right = part.right * unit
        val across = when {
            !isWiderThanRoom || left >= x && right <= x + frame.room -> x
            right - left < frame.room -> (left + right - frame.room) / 2
            else -> left - gap
        }
        // Held within the document only once, here: near its end the match stands as high as it can
        return of(layout, frame, zoom, across, pageTop(page) + part.top * layout.ratio(page) * unit - free / 3.0).place()
    }

    /** The point of the document at a [part] of the height below the top bar. */
    fun spotAt(part: Double): Spot {
        val at = y + part * (frame.height - frame.top)
        val page = pageAt(at)
        return Spot(page, ((at - pageTop(page)) / (layout.ratio(page) * unit)).coerceIn(0.0, 1.0))
    }

    fun place(): Place {
        val page = pageAt(y)
        return Place(page, (y - pageTop(page)) / (layout.ratio(page) * unit), x / unit, zoom)
    }

    /** From the whole page on the screen, never smaller than a quarter of the width (a till receipt 3 m long), and never above the width (LOGIKA §2.3). */
    val minZoom: Double get() = (frame.height / (layout.ratio(currentPage()) * frame.page)).coerceIn(LOWEST_ZOOM, 1.0)

    /** Moved by [dx] and [dy] pixels of the document: down and to the end are positive. */
    fun movedBy(dx: Double, dy: Double): Viewport = of(layout, frame, zoom, x + dx, y + dy)

    /** Another zoom, with the point of the document at [focusX], [focusY] on the screen staying there – or moving to [toX], [toY] with the fingers – as far as the document's edges allow. */
    fun zoomedTo(target: Double, focusX: Double, focusY: Double, toX: Double = focusX, toY: Double = focusY): Viewport {
        // A page scrolled to may allow less than the zoom it came with: that never makes it jump
        val next = target.coerceIn(min(minZoom, zoom), MAX_ZOOM)
        val change = next / zoom
        val nextX = (x + focusX - margin) * change - toX + frame.start(frame.page * next)
        val nextY = (y + focusY - frame.top) * change - (toY - frame.top)
        return of(layout, frame, next, nextX, nextY)
    }

    val isWiderThanRoom: Boolean get() = unit > frame.room

    /**
     * The zoom at which a column from [left] to [right] (fractions of the page's width) fills the view with [side] pixels free at each edge (SPEC §6.3.4). Null when it fills it already, nearly.
     */
    fun zoomForColumn(left: Double, right: Double, side: Double): Double? =
        ((frame.width - 2 * side) / ((right - left).coerceAtLeast(0.001) * frame.page)).coerceAtMost(COLUMN_MAX_ZOOM).takeIf { it >= COLUMN_MIN_ZOOM }

    /** Where a point [across] the pages (a fraction of their width) is on the screen. */
    fun acrossOnScreen(across: Double): Double = margin - x + across * unit

    /** The same place in a layout that knows more pages: nothing on the screen moves (LOGIKA §2.2). */
    fun with(layout: PageLayout): Viewport = at(layout, frame, place())

    companion object {
        const val MAX_ZOOM = 8.0
        const val LOWEST_ZOOM = 0.25
        private const val COLUMN_MAX_ZOOM = 4.0

        // Lower than the SPEC's 1.3: a page with ordinary margins fits at 1.15, and 1.3 would cut its lines
        private const val COLUMN_MIN_ZOOM = 1.08

        fun at(layout: PageLayout, frame: Frame, place: Place): Viewport {
            val page = place.page.coerceIn(0, layout.count - 1)
            val zoom = place.zoom.coerceIn(LOWEST_ZOOM, MAX_ZOOM)
            val unit = frame.page * zoom
            val y = layout.top(page) * unit + page * frame.gap * zoom + place.down * layout.ratio(page) * unit
            return of(layout, frame, zoom, place.across * unit, y)
        }

        private fun of(layout: PageLayout, frame: Frame, zoom: Double, x: Double, y: Double): Viewport {
            val free = Viewport(layout, frame, zoom, x, y)
            val lowest = max(0.0, free.contentHeight - (frame.height - frame.top - frame.bottom))
            val furthest = max(0.0, free.unit - frame.room)
            return Viewport(layout, frame, zoom, x.coerceIn(0.0, furthest), y.coerceIn(0.0, lowest))
        }
    }
}
