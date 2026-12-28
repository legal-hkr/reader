package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderPlanTest {
    private val frame = Frame(1280, 2856, 300, 400, 24.0)

    /** Does the work the plan asks for until it asks for nothing, as the queue would. */
    private fun run(view: Viewport, moving: Boolean = false, tileLimit: Int = 27, thumbnails: Thumbnails? = null): List<Work> {
        var current = view
        val had = HashSet<Piece>()
        val done = ArrayList<Work>()
        while (true) {
            val work = RenderPlan.next(Demand(current, moving, thumbnails), { it in had }, { current.layout.isKnown(it) }, tileLimit) ?: return done
            done += work
            check(done.size < 1000) { "The plan never ends" }
            when (work) {
                is Work.Measure -> current = current.with(current.layout.with(mapOf(work.page to 1.4142)))
                is Work.Draw -> had += work.piece
            }
        }
    }

    @Test
    fun softPagesFirstThenTilesThenNeighborsThenTheRest() {
        val work = run(Viewport.at(PageLayout.of(100, 1.4142), frame, Place(10, 0.0, 0.0, 1.0)))
        assertEquals(Work.Measure(10), work[0])
        // Page 9 shows above the line under the bar, 11 below
        assertEquals(setOf(9, 10, 11), work.take(3).map { (it as Work.Measure).page }.toSet())
        assertEquals(Piece.Soft(10, 320), (work[3] as Work.Draw).piece)
        val firstTile = work.indexOfFirst { it is Work.Draw && it.piece is Piece.Tile }
        assertEquals(6, firstTile)
        val neighbor = work.indexOf(Work.Draw(Piece.Soft(12, 320)))
        val visibleTiles = RenderPlan.tiles(Viewport.at(PageLayout.of(100, 1.4142).with(mapOf(9 to 1.4142, 10 to 1.4142, 11 to 1.4142)), frame, Place(10, 0.0, 0.0, 1.0)), 0)
        assertTrue(visibleTiles.all { work.indexOf(Work.Draw(it)) in firstTile until neighbor })
        // Every page is measured in the end, once
        assertEquals((1..99).toList(), work.filterIsInstance<Work.Measure>().map { it.page }.sorted())
        assertTrue(work.last() is Work.Measure)
    }

    @Test
    fun noTilesWhileMoving() {
        val work = run(Viewport.at(PageLayout.of(20, 1.4142), frame, Place.START), moving = true)
        assertFalse(work.any { it is Work.Draw && it.piece is Piece.Tile })
        assertTrue(work.any { it is Work.Draw && it.piece is Piece.Soft })
    }

    @Test
    fun nothingAheadWhenMemoryIsShort() {
        val view = Viewport.at(PageLayout.of(1, 6.0), frame, Place(0, 0.5, 0.0, 1.0))
        val visible = RenderPlan.tiles(view, 0)
        assertEquals(visible.toSet(), run(view, tileLimit = visible.size).filterIsInstance<Work.Draw>().map { it.piece }.filterIsInstance<Piece.Tile>().toSet())
        assertTrue(run(view, tileLimit = 100).count { it is Work.Draw } > visible.size + 1)
    }

    @Test
    fun tilesCoverTheScreenAndStartInItsMiddle() {
        val view = Viewport.at(PageLayout.of(1, 6.0), frame, Place(0, 0.3, 0.2, 5.0))
        val rect = view.rect(0)
        val tiles = RenderPlan.tiles(view, 0)
        fun covers(x: Int, y: Int) = tiles.any { (x - rect.left) / RenderPlan.TILE == it.column && (y - rect.top) / RenderPlan.TILE == it.row }
        for (x in listOf(0, 640, 1279)) for (y in listOf(0, 1428, 2855)) assertTrue("$x, $y", covers(x, y))
        assertEquals((640 - rect.left) / RenderPlan.TILE, tiles.first().column)
        assertTrue(tiles.size <= 15)
    }

    @Test
    fun nothingToDoWhenAllIsThere() {
        assertNull(RenderPlan.next(Demand(Viewport.at(PageLayout.of(1, 1.4), frame, Place.START), false), { true }, { true }, 27))
    }

    @Test
    fun aGridOfPagesComesAfterWhatTheViewShows() {
        val grid = Thumbnails((50..55).toList(), 340, ahead = 3)
        assertEquals(listOf(50, 51, 52, 53, 54, 55, 56, 49, 57, 48, 58, 47), grid.pages(100))
        assertEquals(listOf(0, 1, 2, 3), Thumbnails(listOf(0, 1), 340, ahead = 3).pages(4))
        val work = run(Viewport.at(PageLayout.of(100, 1.4142), frame, Place(10, 0.0, 0.0, 1.0)), thumbnails = grid)
        assertEquals(grid.pages(100), work.filterIsInstance<Work.Draw>().map { it.piece }.filter { it is Piece.Soft && it.width == 340 }.map { it.page })
        val first = work.indexOf(Work.Draw(Piece.Soft(50, 340)))
        assertTrue(first < work.indexOf(Work.Draw(Piece.Soft(12, 320))))
        assertTrue(work.indexOf(Work.Measure(50)) < first)
        assertTrue(work.indexOfFirst { it is Work.Draw && it.piece is Piece.Tile } in 1 until first)
    }
}
