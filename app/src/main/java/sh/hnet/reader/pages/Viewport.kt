package sh.hnet.reader.pages

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** The one-page view (LOGIKA §5h, J): the part of the screen's height a whole page has for itself, from the camera to the toolbar's place. The same whether the bars show or not, so they never change a page's size. */
data class Leaf(val top: Int, val bottom: Int)

/**
 * The view's own measures in pixels. [top] is the room under the top bar, only the camera's when that is hidden (the owner, 26 Dec 2026); [bottom] the one the document always keeps under the toolbar, whether it shows or not. [side] is the same at both edges: a page starts between them, clear of the camera, and one that is wider goes on under them, but can always be moved out from there. [page] is a page's width at the zoom of 1: all there is between the sides, except on a tablet (SPEC §10). [sideways]: the window is wider than high, whatever the strip of pages has left of it. [leaf]: set when one page is shown at a time, null when they go one under another.
 */
data class Frame(val width: Int, val height: Int, val top: Int, val bottom: Int, val gap: Double, val side: Int = 0, val page: Int = width - 2 * side, val sideways: Boolean = width > height, val leaf: Leaf? = null) {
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
 * What of the document the view shows (LOGIKA §2). In the one-page view each page is a document of its own: [x] and [y] are how far the page shown is moved from its beginning, and the others stand beside it, a screen's width apart. In the continuous one [y] is the point of the document at the line under the top bar and [x] the one at the start of the room between the sides, in pixels at this zoom. Doubles: 2000 pages at zoom 8 are some 29 million pixels, more than a Float can count one by one. Always within the document's limits; every change makes a new one.
 */
class Viewport private constructor(val layout: PageLayout, val frame: Frame, val zoom: Double, val x: Double, val y: Double, private val one: OnePage? = null) {
    /**
     * The page shown alone, or the one that has more of the screen while they change.
     *
     * @param aside How far the pages are moved on towards the next one, in pixels; under half a step either way
     * @param beside Where the page coming or going stands, when not at its beginning
     * @param isAlone No other page is shown beside it: one that comes from afar
     */
    private class OnePage(val page: Int, val aside: Double = 0.0, val beside: Beside? = null, val isAlone: Boolean = false)

    private class Beside(val page: Int, val x: Double, val y: Double)

    /** What a finger has done: the [view] it leads to, and how much of its way was used. */
    class Slid(val view: Viewport, val dx: Double, val dy: Double)

    /** The width of what is shown of a page in pixels; in the one-page view, of the one shown. */
    private val unit: Double get() = unitOf(one?.page ?: 0)

    /** The width of what is shown of a [page] at the zoom of 1. Alone and upright it fits whole; one so long that it would be narrower than half of the screen fills the width instead, as on a phone turned on its side. */
    private fun fit(page: Int): Double {
        val leaf = frame.leaf
        if (leaf == null || frame.sideways) return frame.page.toDouble()
        val whole = (leaf.bottom - leaf.top) / layout.high(page)
        return if (whole < frame.page * NARROWEST) frame.page.toDouble() else min(whole, frame.page.toDouble())
    }

    /** Whether the one-page view shows all of a [page] at the zoom of 1. */
    private fun fitsWhole(page: Int): Boolean = frame.leaf?.let { fit(page) * layout.high(page) <= it.bottom - it.top + 0.5 } == true

    private fun unitOf(page: Int): Double = min(fit(page) * zoom, MAX_ZOOM * frame.page)

    private fun heightOf(page: Int): Double = layout.high(page) * unitOf(page)

    /** The place at [x] and [y] pixels from the beginning of what is shown of a [page]. */
    private fun placeOn(page: Int, x: Double, y: Double): Place = Place(page, layout.down(page, y / heightOf(page)), layout.across(page, x / unitOf(page)), zoom)

    /** Where a page shown alone begins on the screen: it stands in the middle, or under the top bar when it is too high for that. */
    private fun restTop(page: Int): Double {
        val height = heightOf(page)
        val end = (frame.leaf?.bottom ?: frame.height) - height
        return max(frame.top.toDouble(), min((frame.height - height) / 2, end))
    }

    /** How far a page shown alone can be moved up: until its end is clear of the toolbar. */
    private fun lowest(page: Int): Double = max(0.0, restTop(page) + heightOf(page) - (frame.height - frame.bottom))

    private fun furthest(page: Int): Double = max(0.0, unitOf(page) - frame.room)

    /** From one page to the next in the one-page view, in pixels. */
    val step: Double get() = frame.width + frame.gap

    /** Where the pages are, counted in pages: 2.5 is half way from the third to the fourth. */
    val position: Double get() = one?.let { it.page + it.aside / step } ?: currentPage().toDouble()

    /** Two pages are on the screen, or one is on its way in. */
    val isBetweenPages: Boolean get() = one != null && one.aside != 0.0

    /** A page beside the one shown stands where it was left while they change, else at its top: the next one at its start, the one before at its end sideways, so that a finger goes on through both. */
    private fun beside(page: Int): Beside = one?.beside?.takeIf { it.page == page } ?: Beside(page, if (page < (one?.page ?: 0)) furthest(page) else 0.0, 0.0)

    /** The place [page] has when the pages are moved to it. */
    fun standing(page: Int): Place = when (page) {
        one?.page -> place()
        else -> beside(page).let { placeOn(page, it.x, it.y) }
    }

    /** The views a swipe to either side leads to, or with [byKeys] a press of a key, the one further on first. A finger in the continuous view leads to none. */
    fun neighbors(byKeys: Boolean = false): List<Viewport> {
        if (one != null && byKeys) return listOf(true, false).mapNotNull { pressed(it) }.map { at(layout, frame, it) }
        if (one == null && !byKeys) return emptyList()
        val places = listOf(currentPage() + 1, currentPage() - 1).filter { it in 0 until layout.count }.map { if (one != null) standing(it) else topOf(it) }
        return places.map { at(layout, frame, it) }
    }

    /** The part of the screen's width that belongs to a page: one wider than the screen isn't seen over its neighbor. Null in the continuous view. */
    fun slot(page: Int): ClosedFloatingPointRange<Float>? = one?.let { offset(page).toFloat().let { left -> left..left + frame.width } }

    /** Whether a page of the one-page view is beside the screen; in the continuous one pages only go up and down. */
    fun isAside(page: Int): Boolean = one != null && page !in visiblePages()

    private fun offset(page: Int): Double = one?.let { (page - it.page) * step - it.aside } ?: 0.0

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

    /** The whole page; with cropped margins only its [window] is seen. */
    fun rect(page: Int): PageRect = lying(page) { left, top, wide, high ->
        if (!layout.isCropped(page)) return@lying rounded(left, top, wide, high)
        val shown = layout.window(page)
        val width = wide * layout.wide(page)
        val height = width * layout.ratio(page)
        rounded(left - shown.left * width, top - shown.top * height, width, height)
    }

    /** What is shown of a page: its paper on the screen. */
    fun window(page: Int): PageRect = lying(page, ::rounded)

    private fun rounded(left: Double, top: Double, width: Double, height: Double) = PageRect(left.roundToInt(), top.roundToInt(), width.roundToInt(), height.roundToInt().coerceAtLeast(1))

    /** Where what is shown of a page lies: its left edge, its top, its width and its height. */
    private inline fun lying(page: Int, use: (Double, Double, Double, Double) -> PageRect): PageRect {
        if (one == null) return use(margin - x, frame.top + pageTop(page) - y, unit, layout.high(page) * unit)
        val stands = if (page == one.page) Beside(page, x, y) else beside(page)
        val wide = unitOf(page)
        return use(offset(page) + frame.start(wide) - stands.x, restTop(page) - stands.y, wide, heightOf(page))
    }

    /** The pages on the screen, and those up to [extra] pixels above and below it. */
    fun visiblePages(extra: Int = 0): IntRange {
        if (one != null) return when {
            one.isAlone || one.aside == 0.0 -> one.page..one.page
            one.aside > 0 -> one.page..min(one.page + 1, layout.count - 1)
            else -> max(one.page - 1, 0)..one.page
        }
        val start = y - frame.top
        return pageAt(start - extra)..pageAt(start + frame.height + extra)
    }

    /** The page that covers most of the screen, the first of equal ones (SPEC §6.2.1). */
    fun currentPage(): Int = one?.page ?: visiblePages().maxByOrNull { shown(it) } ?: 0

    /** The page at a point of the screen; null between two pages. In the continuous view also beside the paper. */
    fun pageAt(across: Double, down: Double): Int? = visiblePages().firstOrNull { page ->
        val rect = window(page)
        down >= rect.top && down < rect.bottom && slot(page)?.contains(across.toFloat()) != false
    }

    /** How many pixels of the page's height are on the screen; of its room's width in the one-page view. */
    fun shown(page: Int): Int {
        if (one != null) return (frame.width - abs(offset(page))).roundToInt().coerceAtLeast(0)
        val rect = window(page)
        return (min(rect.bottom, frame.height) - max(rect.top, 0)).coerceAtLeast(0)
    }

    /** In the continuous view: the page at the line under the top bar and those above it, each counted as one whatever its height. */
    private val passed: Double
        get() {
            val page = pageAt(y)
            return page + ((y - pageTop(page)) / heightOf(page)).coerceAtMost(1.0)
        }

    private val atEnd: Viewport get() = of(layout, frame, zoom, x, contentHeight)

    /** How much of the way through the document is behind, from 0 to 1, evenly by pages (SPEC §6.3.1). For the scroller, which the one-page view doesn't have. */
    val progress: Double get() = if (one != null) 0.0 else atEnd.passed.let { if (it > 0) (passed / it).coerceIn(0.0, 1.0) else 0.0 }

    /** The document stands at its beginning, or so little below it that going there would hardly be seen. */
    val isAtStart: Boolean get() = (one == null || one.page == 0) && y <= gap

    /** The same of a [place] that may not be the one shown. */
    fun isStart(place: Place): Boolean = place.page <= 0 && layout.shownDown(0, place.down) * heightOf(0) <= gap

    /** How much larger the text gets with [margins], in percent: less than they say where the height of the screen limits a page shown alone. */
    fun gain(margins: Margins): Int {
        val page = currentPage()
        val cropped = layout.cropped(margins, emptyMap())
        if (!cropped.isCropped(page)) return margins.gain
        fun widthIn(layout: PageLayout) = at(layout, frame, Place(page, 0.0, 0.0, 1.0)).rect(page).width
        return (100.0 * widthIn(cropped) / widthIn(layout.cropped(null, emptyMap()))).roundToInt() - 100
    }

    /** Whether [place] is at the very beginning of its page. */
    fun isTop(place: Place): Boolean = layout.shownDown(place.page, place.down) == 0.0

    /** The place to keep when the room under the top bar grows to that of [other]: at the end of the document (of the page, when it is alone) its end, else the line at the top. */
    fun placeUnder(other: Frame): Place = if (one != null) {
        if (y > 0 && y >= lowest(one.page) - 0.5) at(layout, other, place()).atPageEnd.place() else place()
    } else if (!isAtStart && y >= atEnd.y - 0.5) at(layout, other, place()).atEnd.place() else place()

    /** The same zoom at another [part] of the way, in the continuous view: what [progress] says of the view given back. */
    fun atProgress(part: Double): Viewport {
        val end = atEnd
        if (part >= 1) return end
        val to = part.coerceAtLeast(0.0) * end.passed
        val page = to.toInt().coerceAtMost(layout.count - 1)
        return at(layout, frame, Place(page, layout.down(page, to - page), layout.across(page, x / unit), zoom))
    }

    private val atPageEnd: Viewport get() = movedBy(0.0, Double.MAX_VALUE)

    /** The place where [page] begins, at this zoom: with the gap before it under the top bar, as it stands between two pages. The first page has none, nor one shown alone. */
    fun topOf(page: Int): Place = topOf(page, x / unit)

    /** The top of the page of [place], as far to the side as it is and at its zoom. */
    fun topOf(place: Place): Place = topOf(place.page, layout.shownAcross(place.page, place.across)).copy(zoom = place.zoom)

    private fun topOf(page: Int, across: Double): Place {
        val isAfterAnother = page > 0 && one == null
        val on = if (isAfterAnother) page - 1 else page.coerceIn(0, layout.count - 1)
        return Place(on, if (isAfterAnother) 1.0 else 0.0, layout.across(on, across), zoom)
    }

    /**
     * The place where [spot] stands under the top bar at this zoom, with the same gap over it as [topOf] leaves over a page. Sideways nothing changes, unless the spot lies outside the screen.
     */
    fun placeOf(spot: Spot): Place {
        val page = spot.page.coerceIn(0, layout.count - 1)
        val height = heightOf(page)
        val wide = unitOf(page)
        val under = layout.shownDown(page, spot.down.coerceIn(0.0, 1.0)) * height - gap
        val left = x / unit * wide
        val seen = spot.across?.let { layout.shownAcross(page, it) * wide }?.takeIf { wide > frame.room && (it < left || it > left + frame.room) }
        val across = if (seen != null) (seen - gap).coerceAtLeast(0.0) / wide else x / unit
        return if (under > 0) placeOn(page, across * wide, under) else topOf(page, across)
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

    /** How far the document has to be moved, across and down as in [movedBy], for a [part] of a page to be seen clear of the bars with [aside] pixels around it: no further than it takes. Of one that is too large its beginning. */
    fun wayTo(page: Int, part: PageBox, aside: Double): Pair<Double, Double> {
        val rect = rect(page)
        fun way(from: Double, to: Double, first: Int, last: Int) = if (from < first || to - from > last - first) from - first else max(0.0, to - last)
        val across = if (isWiderThanRoom) way(rect.left + part.left * rect.width - aside, rect.left + part.right * rect.width + aside, 0, frame.width) else 0.0
        return across to way(rect.top + part.top * rect.height - aside, rect.top + part.bottom * rect.height + aside, frame.top, frame.top + free)
    }

    /** The place where a [part] of a page stands a third of the way down between the bars, at this zoom. Sideways it comes to the middle, unless it is seen already. */
    fun placeShowing(page: Int, part: PageBox): Place {
        val wide = unitOf(page)
        val left = layout.shownAcross(page, part.left) * wide
        val right = layout.shownAcross(page, part.right) * wide
        val top = layout.shownDown(page, part.top) * heightOf(page)
        val now = x / unit * wide
        val across = when {
            wide <= frame.room || left >= now && right <= now + frame.room -> now
            right - left < frame.room -> (left + right - frame.room) / 2
            else -> left - gap
        }
        if (one != null) return onPage(layout, frame, zoom, OnePage(page), across, restTop(page) - frame.top + top - free / 3.0).place()
        // Held within the document only once, here: near its end the match stands as high as it can
        return of(layout, frame, zoom, across, pageTop(page) + top - free / 3.0).place()
    }

    /** The point of the document at a [part] of the height below the top bar. */
    fun spotAt(part: Double): Spot {
        if (one != null) return Spot(one.page, layout.down(one.page, ((frame.top + part * (frame.height - frame.top) - restTop(one.page) + y) / heightOf(one.page)).coerceIn(0.0, 1.0)))
        val at = y + part * (frame.height - frame.top)
        val page = pageAt(at)
        return Spot(page, layout.down(page, ((at - pageTop(page)) / heightOf(page)).coerceIn(0.0, 1.0)))
    }

    /** In the one-page view how far the page is moved, which is the line under the top bar for a page that reaches up to it. */
    fun place(): Place {
        if (one != null) return placeOn(one.page, x, y)
        val page = pageAt(y)
        return placeOn(page, x, y - pageTop(page))
    }

    /** From the whole page on the screen, never smaller than a quarter of the width (a till receipt 3 m long), and never above the width (LOGIKA §2.3). */
    val minZoom: Double get() = currentPage().let { frame.height / (layout.high(it) * fit(it)) }.coerceIn(LOWEST_ZOOM, 1.0)

    /** Moved by [dx] and [dy] pixels of the document: down and to the end are positive. Never to another page of the one-page view. */
    fun movedBy(dx: Double, dy: Double): Viewport = if (one != null) onPage(layout, frame, zoom, one, x + dx, y + dy) else of(layout, frame, zoom, x + dx, y + dy)

    /** The pages of the one-page view moved on by [dx] pixels, no further than one page from the one [from]. */
    private fun turnedBy(dx: Double, from: Int): Viewport {
        val now = position
        val first = min(now, max(from - 1, 0).toDouble())
        val last = max(now, min(from + 1, layout.count - 1).toDouble())
        return turnedTo((now + dx / step).coerceIn(first, last))
    }

    /** Whichever page has more of the screen is the one shown; the other keeps its place while it is seen. */
    private fun turnedTo(position: Double): Viewport {
        if (one == null) return this
        val page = if (abs(position - one.page) <= 0.5) one.page else position.roundToInt().coerceIn(0, layout.count - 1)
        val aside = (position - page) * step
        if (page == one.page) return onPage(layout, frame, zoom, if (aside == 0.0) OnePage(page) else OnePage(page, aside, one.beside), x, y)
        val stands = beside(page)
        return onPage(layout, frame, zoom, if (aside == 0.0) OnePage(page) else OnePage(page, aside, Beside(one.page, x, y)), stands.x, stands.y)
    }

    /**
     * Moved with a finger in the one-page view (LOGIKA §5h, J2, J3): first within the page, and from its edge on to the next one, back the same way. While the pages change nothing goes up or down.
     *
     * @param from The page the finger has begun on: one swipe is one page
     */
    fun slidBy(dx: Double, dy: Double, from: Int): Slid {
        if (one == null) return movedBy(dx, dy).let { Slid(it, it.x - x, it.y - y) }
        var view = this
        var rest = dx
        if (one.aside != 0.0 && sign(rest) == -sign(one.aside)) {
            val back = sign(rest) * min(abs(rest), abs(one.aside))
            view = turnedTo(if (back == -one.aside) one.page.toDouble() else position + back / step)
            rest -= back
        }
        var down = dy
        if (!view.isBetweenPages) {
            val moved = view.movedBy(rest, dy)
            rest -= moved.x - view.x
            down = moved.y - view.y
            view = moved
        }
        if (abs(rest) > LEAST_TURN) {
            val before = view.position
            view = view.turnedBy(rest, from)
            rest -= (view.position - before) * step
        }
        return Slid(view, if (abs(rest) > LEAST_TURN) dx - rest else dx, down)
    }

    /**
     * The page to come when the finger lets go between two (LOGIKA §5h, J2). [direction]: 1 when it threw the pages on, -1 back, 0 when it let go slowly, which leaves the page that has more of the screen.
     *
     * @param from The page the finger has begun on, or the one that was on its way then
     * @param began Where the pages were then
     */
    fun pageAfter(direction: Int, from: Int, began: Double): Int {
        val now = position
        val goal = when {
            // Thrown on again before the page of the last swipe had come: that one counts as well
            direction > 0 -> if (began < from && now >= began) from + 1 else floor(now).toInt() + 1
            direction < 0 -> if (began > from && now <= began) from - 1 else ceil(now).toInt() - 1
            else -> now.roundToInt()
        }
        return goal.coerceIn(max(from - 1, 0), min(from + 1, layout.count - 1))
    }

    /** This page on its way in, with [rest] pages still to go, from where [from] had it; [isAlone]: without the pages between, when they are many. */
    fun arriving(from: Viewport, rest: Double, isAlone: Boolean): Viewport {
        if (one == null || from.one == null) return this
        if (isAlone || from.one.isAlone) return onPage(layout, frame, zoom, OnePage(one.page, -rest * step, isAlone = true), x, y)
        val beside = if (from.one.page == one.page) from.one.beside else Beside(from.one.page, from.x, from.y)
        return onPage(layout, frame, zoom, OnePage(one.page, beside = beside), x, y).turnedTo(one.page - rest)
    }

    /**
     * Where one press of a key leads in the one-page view (LOGIKA §5h, G3). A page that fits on the screen gives way to the next one at once, also when it is zoomed, and the same part of that is seen (the owner, 28 Dec 2026); a higher one goes first to its end, nine tenths of the room between the bars at a time, and back to the end of the one before. Null at the end of the document.
     */
    fun pressed(isForward: Boolean): Place? {
        if (one == null) return null
        val next = one.page + if (isForward) 1 else -1
        val exists = next in 0 until layout.count
        if (fitsWhole(one.page)) {
            if (!exists) return null
            val down = if (fitsWhole(next)) y / heightOf(one.page) * heightOf(next) else if (isForward) 0.0 else Double.MAX_VALUE
            return onPage(layout, frame, zoom, OnePage(next), x / unit * unitOf(next), down).place()
        }
        // What is left of a page may be too little to be seen going
        val left = if (isForward) lowest(one.page) - y else y
        if (left <= gap && exists) return onPage(layout, frame, zoom, OnePage(next), x / unit * unitOf(next), if (isForward) 0.0 else Double.MAX_VALUE).place()
        val moved = movedBy(0.0, (if (isForward) free else -free) * SCREEN_PART)
        return moved.place().takeIf { abs(moved.y - y) >= 1 }
    }

    /** Another zoom, with the point of the document at [focusX], [focusY] on the screen staying there – or moving to [toX], [toY] with the fingers – as far as the document's edges allow. */
    fun zoomedTo(target: Double, focusX: Double, focusY: Double, toX: Double = focusX, toY: Double = focusY): Viewport {
        // A page scrolled to may allow less than the zoom it came with: that never makes it jump
        val next = target.coerceIn(min(minZoom, zoom), max(1.0, MAX_ZOOM * frame.page / fit(currentPage())))
        if (one != null) {
            val then = onPage(layout, frame, next, OnePage(one.page, one.aside), 0.0, 0.0)
            val grown = then.unit / unit
            val left = toX - (focusX - (offset(one.page) + margin - x)) * grown
            val top = toY - (focusY - (restTop(one.page) - y)) * grown
            return then.movedBy(then.offset(one.page) + then.margin - left, then.restTop(one.page) - top)
        }
        val change = next / zoom
        val nextX = (x + focusX - margin) * change - toX + frame.start(frame.page * next)
        val nextY = (y + focusY - frame.top) * change - (toY - frame.top)
        return of(layout, frame, next, nextX, nextY)
    }

    val isWiderThanRoom: Boolean get() = unit > frame.room

    /** Whether there is anywhere to go up or down; a page seen whole in the one-page view has nowhere. */
    val isHigherThanRoom: Boolean get() = one == null || lowest(one.page) > 0

    /**
     * The zoom at which a column of a [page] from [left] to [right] (fractions of its width) fills the view with [side] pixels free at each edge (SPEC §6.3.4). Null when it fills it already, nearly.
     */
    fun zoomForColumn(page: Int, left: Double, right: Double, side: Double): Double? =
        ((frame.width - 2 * side) / ((right - left).coerceAtLeast(0.001) * layout.wide(page) * fit(page))).coerceAtMost(COLUMN_MAX_ZOOM).takeIf { it >= COLUMN_MIN_ZOOM }

    /** Where a point [across] a [page] (a fraction of its width) is on the screen. */
    fun acrossOnScreen(page: Int, across: Double): Double = (one?.let { offset(it.page) } ?: 0.0) + margin - x + layout.shownAcross(page, across) * unit

    /** The same place in a layout that knows more pages: nothing on the screen moves (LOGIKA §2.2). */
    fun with(layout: PageLayout): Viewport = into(layout, frame)

    /** [place] in a view of another size or with other bars; pages that are just changing go on doing so. */
    fun into(layout: PageLayout, frame: Frame, place: Place = place()): Viewport {
        val next = at(layout, frame, place)
        if (one == null || one.aside == 0.0 || next.one?.page != one.page || frame.sideways != this.frame.sideways || frame.height != this.frame.height) return next
        return onPage(layout, frame, next.zoom, OnePage(one.page, one.aside * next.step / step, one.beside, one.isAlone), next.x, next.y)
    }

    companion object {
        const val MAX_ZOOM = 8.0
        const val LOWEST_ZOOM = 0.25

        /** A whole page narrower than this part of the screen couldn't be read (a till receipt, a printed web page). */
        private const val NARROWEST = 0.5

        /** What rounding leaves of a movement isn't one. */
        private const val LEAST_TURN = 0.01

        /** How much of the screen a key moves the page by: the last line stays in sight. */
        private const val SCREEN_PART = 0.9
        private const val COLUMN_MAX_ZOOM = 4.0

        // Lower than the SPEC's 1.3: a page with ordinary margins fits at 1.15, and 1.3 would cut its lines
        private const val COLUMN_MIN_ZOOM = 1.08

        fun at(layout: PageLayout, frame: Frame, place: Place): Viewport {
            val page = place.page.coerceIn(0, layout.count - 1)
            if (frame.leaf != null) {
                val free = Viewport(layout, frame, place.zoom.coerceAtLeast(LOWEST_ZOOM), 0.0, 0.0, OnePage(page))
                return onPage(layout, frame, free.zoom, OnePage(page), layout.shownAcross(page, place.across) * free.unit, layout.shownDown(page, place.down) * free.heightOf(page))
            }
            val zoom = place.zoom.coerceIn(LOWEST_ZOOM, MAX_ZOOM)
            val unit = frame.page * zoom
            val y = layout.top(page) * unit + page * frame.gap * zoom + layout.shownDown(page, place.down) * layout.high(page) * unit
            return of(layout, frame, zoom, layout.shownAcross(page, place.across) * unit, y)
        }

        /** Each page is held within its own limits. */
        private fun onPage(layout: PageLayout, frame: Frame, zoom: Double, one: OnePage, x: Double, y: Double): Viewport {
            val free = Viewport(layout, frame, zoom, x, y, one)
            // Pages of other shapes may allow less of a zoom than the one it comes from
            val held = min(zoom, max(1.0, MAX_ZOOM * frame.page / free.fit(one.page)))
            val beside = one.beside?.let { Beside(it.page, it.x.coerceIn(0.0, free.furthest(it.page)), it.y.coerceIn(0.0, free.lowest(it.page))) }
            return Viewport(layout, frame, held, x.coerceIn(0.0, free.furthest(one.page)), y.coerceIn(0.0, free.lowest(one.page)), OnePage(one.page, one.aside, beside, one.isAlone))
        }

        private fun of(layout: PageLayout, frame: Frame, zoom: Double, x: Double, y: Double): Viewport {
            val free = Viewport(layout, frame, zoom, x, y)
            val lowest = max(0.0, free.contentHeight - (frame.height - frame.top - frame.bottom))
            val furthest = max(0.0, free.unit - frame.room)
            return Viewport(layout, frame, zoom, x.coerceIn(0.0, furthest), y.coerceIn(0.0, lowest))
        }
    }
}
