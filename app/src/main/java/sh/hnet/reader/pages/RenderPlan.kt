package sh.hnet.reader.pages

import kotlin.math.max
import kotlin.math.min

/** A piece of a page kept as a picture. */
sealed interface Piece {
    val page: Int

    /** The whole page at a quarter of the view's width: shown at once and stretched until the tiles are there. */
    data class Soft(override val page: Int, val width: Int) : Piece

    /** One square of the page drawn [pageWidth] pixels wide. */
    data class Tile(override val page: Int, val pageWidth: Int, val column: Int, val row: Int) : Piece
}

/** What the queue does next for a document. */
sealed interface Work {
    data class Measure(val page: Int) : Work
    data class Draw(val piece: Piece) : Work
}

/** What a view wants drawn; published by the view, read by the queue. [moving]: a pinch or a fast fling, when sharp tiles would be stale before they are done (LOGIKA §1.2). [byKeys]: the pages are turned with keys, which may lead to another part of the next one than a finger does. */
class Demand(val viewport: Viewport, val moving: Boolean, val thumbnails: Thumbnails? = null, val byKeys: Boolean = false)

/** The small pictures a grid of pages shows (SPEC §5.5): soft pages [width] pixels wide of the pages [shown], and [ahead] more of them before and after. */
data class Thumbnails(val shown: List<Int>, val width: Int, val ahead: Int) {
    /** Of a document of [count] pages, in the order they are drawn in. */
    fun pages(count: Int): List<Int> = (shown + (1..ahead).flatMap { listOf(shown.last() + it, shown.first() - it) }).filter { it in 0 until count }
}

/**
 * The order of drawing (LOGIKA §1.2). There is no list of orders to cancel: after each piece the queue asks what is missing now, so a page that has left the screen is simply no longer asked for.
 */
object RenderPlan {
    const val TILE = 768
    const val TILE_BYTES = TILE * TILE * 4

    fun softWidth(frame: Frame): Int = (frame.page / 4).coerceAtLeast(1)

    /**
     * @param has The piece is in memory, or drawing it has failed
     * @param measured The page's size has been read, though the view may not know it yet
     * @param tileLimit How many tiles fit in memory
     */
    fun next(demand: Demand, has: (Piece) -> Boolean, measured: (Int) -> Boolean, tileLimit: Int): Work? {
        val view = demand.viewport
        val layout = view.layout
        val visible = view.visiblePages().sortedByDescending { view.shown(it) }
        val softWidth = softWidth(view.frame)

        fun measure(pages: Iterable<Int>): Work? = pages.firstOrNull { !measured(it) }?.let { Work.Measure(it) }
        // A page is drawn only once the view knows its size: until then its place isn't certain
        fun soft(pages: Iterable<Int>): Work? = pages.asSequence().filter { layout.isKnown(it) }.map { Piece.Soft(it, softWidth) }.firstOrNull { !has(it) }?.let { Work.Draw(it) }

        measure(visible)?.let { return it }
        soft(visible)?.let { return it }
        val tiles = if (demand.moving) emptyList() else tiles(view, extra = 0)
        tiles.firstOrNull { !has(it) }?.let { return Work.Draw(it) }
        demand.thumbnails?.let { grid ->
            val pages = grid.pages(layout.count)
            for (page in pages) {
                if (!measured(page)) return Work.Measure(page)
                val piece = Piece.Soft(page, grid.width)
                if (layout.isKnown(page) && !has(piece)) return Work.Draw(piece)
            }
        }
        val range = view.visiblePages()
        val near = listOf(range.last + 1, range.first - 1).filter { it in 0 until layout.count }
        measure(near)?.let { return it }
        soft(near)?.let { return it }
        if (!demand.moving) ahead(view, tileLimit, demand.byKeys).firstOrNull { !has(it) }?.let { return Work.Draw(it) }
        // One at a time: reading a page can take as long as drawing it, and something visible may be wanted meanwhile
        return measure(0 until layout.count)
    }

    /** The tiles worth having with those on the screen: a strip above and below it, so that slow scrolling meets sharp pages, and the pages beside the one shown alone (LOGIKA §5h, J6). Only as many as don't push out what is on the screen: [limit]. */
    fun ahead(view: Viewport, limit: Int, byKeys: Boolean = false): List<Piece.Tile> {
        var all = tiles(view, extra = view.frame.height / 4)
        if (all.size > limit) all = tiles(view, extra = 0)
        for (neighbor in view.neighbors(byKeys)) {
            val more = (all + tiles(neighbor, extra = 0)).distinct()
            if (more.size > limit) break
            all = more
        }
        return all
    }

    /** The tiles of the pages on the screen (and [extra] pixels around it), from the middle of the screen outwards. */
    fun tiles(view: Viewport, extra: Int): List<Piece.Tile> {
        val centerX = view.frame.width / 2.0
        val centerY = view.frame.height / 2.0
        val found = ArrayList<Pair<Piece.Tile, Double>>()
        for (page in view.visiblePages(extra)) {
            if (!view.layout.isKnown(page)) continue
            val rect = view.rect(page)
            // Nothing of the cropped margins
            val shown = view.window(page)
            val left = max(max(0, -rect.left), shown.left - rect.left)
            val right = min(min(rect.width, view.frame.width - rect.left), shown.right - rect.left)
            val top = max(max(0, -extra - rect.top), shown.top - rect.top)
            val bottom = min(min(rect.height, view.frame.height + extra - rect.top), shown.bottom - rect.top)
            if (left >= right || top >= bottom) continue
            for (row in top / TILE..(bottom - 1) / TILE) for (column in left / TILE..(right - 1) / TILE) {
                val dx = rect.left + (column + 0.5) * TILE - centerX
                val dy = rect.top + (row + 0.5) * TILE - centerY
                found += Piece.Tile(page, rect.width, column, row) to dx * dx + dy * dy
            }
        }
        return found.sortedBy { it.second }.map { it.first }
    }
}
