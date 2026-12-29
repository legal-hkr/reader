package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-page view (LOGIKA §5h, J and G). */
class OnePageTest {
    private val a4 = 1.4142
    private val upright = Frame(1280, 2856, 300, 400, 24.0, leaf = Leaf(100, 2456))
    private val sideways = Frame(2700, 1280, 200, 300, 24.0, leaf = Leaf(0, 980))
    private val document = PageLayout.of(50, a4)
    private val step = 1280 + 24.0

    private fun at(page: Int, down: Double = 0.0, across: Double = 0.0, zoom: Double = 1.0, frame: Frame = upright, layout: PageLayout = document) = Viewport.at(layout, frame, Place(page, down, across, zoom))

    @Test
    fun aPageStandsInTheMiddleWhetherTheBarsShowOrNot() {
        val page = at(7)
        assertEquals(PageRect(0, 523, 1280, 1810), page.rect(7))
        assertEquals(page.rect(7), at(7, frame = upright.copy(top = 100)).rect(7))
        assertEquals(7..7, page.visiblePages())
        assertFalse(page.isHigherThanRoom)
        assertEquals(page.y, page.movedBy(0.0, 500.0).y, 0.0)
    }

    @Test
    fun theLineTypedIsBroughtBackFromUnderTheKeyboard() {
        val line = PageBox(0.1, 0.8, 0.5, 0.82)
        assertEquals(0.0 to 0.0, at(7).wayTo(7, line, 16.0))
        val view = at(7, frame = upright.copy(bottom = 1400))
        val (across, down) = view.wayTo(7, line, 16.0)
        assertEquals(0.0, across, 0.0)
        val rect = view.movedBy(across, down).rect(7)
        assertEquals(2856.0 - 1400 - 16, rect.top + 0.82 * rect.height, 1.0)
        // Turned away from, the page comes back first, and then the line on it
        val away = view.movedBy(across, down).slidBy(step, 0.0, from = 7).view
        assertTrue(away.isAside(7))
        val back = Viewport.at(document, view.frame, away.standing(7))
        assertFalse(back.isAside(7))
        assertEquals(rect.top.toDouble(), back.wayTo(7, line, 16.0).let { (x, y) -> back.movedBy(x, y) }.rect(7).top.toDouble(), 1.0)
    }

    @Test
    fun aHigherOneIsSeenWholeAndGoesWithTheTopBar() {
        val layout = PageLayout.of(5, 2.0)
        val page = at(1, layout = layout)
        assertEquals(PageRect(51, 300, 1178, 2356), page.rect(1))
        assertEquals(100, at(1, layout = layout, frame = upright.copy(top = 100)).rect(1).top)
        // Its end comes out from under the toolbar
        assertTrue(page.isHigherThanRoom)
        assertEquals(2456, page.movedBy(0.0, 1e9).rect(1).bottom)
        // One so long that it couldn't be read fills the width
        assertEquals(1280, at(1, layout = PageLayout.of(5, 8.0)).rect(1).width)
    }

    @Test
    fun onItsSideItFillsTheWidthAndScrollsToItsOwnEnd() {
        val page = at(3, frame = sideways)
        assertEquals(PageRect(0, 200, 2700, 3818), page.rect(3))
        val end = page.movedBy(0.0, 1e9)
        assertEquals(3, end.currentPage())
        assertEquals(980, end.rect(3).bottom)
        assertEquals(end.rect(3), at(3, down = end.place().down, frame = sideways).rect(3))
    }

    @Test
    fun aFingerTurnsThePageAndTheOneWithMoreOfTheScreenIsCurrent() {
        val start = at(7)
        val some = start.slidBy(300.0, 40.0, from = 7)
        assertEquals(300.0, some.dx, 1e-6)
        assertEquals(0.0, some.dy, 0.0)
        assertEquals(-300, some.view.rect(7).left)
        assertEquals(step.toInt() - 300, some.view.rect(8).left)
        assertEquals(7..8, some.view.visiblePages())
        assertEquals(7, some.view.currentPage())
        val more = some.view.slidBy(500.0, 0.0, from = 7).view
        assertEquals(8, more.currentPage())
        assertEquals(-800, more.rect(7).left)
        assertEquals(7 + 800 / step, more.position, 1e-9)
        // Back with the same finger
        assertEquals(start.rect(7), more.slidBy(-800.0, 0.0, from = 7).view.rect(7))
        assertFalse(more.slidBy(-800.0, 0.0, from = 7).view.isBetweenPages)
    }

    @Test
    fun oneSwipeIsOnePage() {
        val far = at(7).slidBy(5000.0, 0.0, from = 7)
        assertEquals(8.0, far.view.position, 1e-9)
        assertEquals(step, far.dx, 1e-6)
        assertFalse(far.view.isBetweenPages)
        assertEquals(6.0, at(7).slidBy(-5000.0, 0.0, from = 7).view.position, 1e-9)
        // The next one begins while the page is still on its way
        val going = at(7).slidBy(900.0, 0.0, from = 7).view
        assertEquals(9.0, going.slidBy(5000.0, 0.0, from = 8).view.position, 1e-9)
        // Nothing before the first page and after the last one
        assertEquals(0.0, at(0).slidBy(-100.0, 0.0, from = 0).dx, 0.0)
        assertEquals(0.0, at(49).slidBy(100.0, 0.0, from = 49).dx, 0.0)
    }

    @Test
    fun aZoomedPageGoesToItsEdgeFirst() {
        val page = at(7, down = 0.3, across = 0.3, zoom = 2.0)
        assertEquals(768.0, page.x, 1e-6)
        val moved = page.slidBy(612.0, 50.0, from = 7)
        // 512 are left of the page, 100 go to the next one
        assertEquals(1280.0, moved.view.x, 1e-6)
        assertEquals(50.0, moved.dy, 1e-6)
        assertEquals(7 + 100 / step, moved.view.position, 1e-9)
        // It comes with its beginning, at the same zoom
        val next = moved.view.slidBy(5000.0, 0.0, from = 7).view
        assertEquals(Place(8, 0.0, 0.0, 2.0), next.place())
        val back = moved.view.slidBy(-300.0, 0.0, from = 7).view
        assertEquals(1080.0, back.x, 1e-6)
        assertEquals(page.y + 50, back.y, 1e-6)
        // Going back, the one before comes with its end
        val before = at(7, zoom = 2.0).slidBy(-5000.0, 0.0, from = 7).view
        assertEquals(6, before.currentPage())
        assertEquals(1280.0, before.x, 1e-6)
    }

    @Test
    fun aZoomedPageStaysInItsRoom() {
        val view = at(7, across = 0.5, zoom = 2.0).slidBy(200.0, 0.0, from = 7).view
        assertEquals(-200f..1080f, view.slot(7)!!)
        assertEquals(7, view.pageAt(1000.0, 1500.0))
        assertEquals(8, view.pageAt(1200.0, 1500.0))
        assertNull(view.pageAt(1090.0, 1500.0))
        assertNull(at(7).pageAt(600.0, 100.0))
    }

    @Test
    fun sizesReadLaterMoveNothingWhileThePagesChange() {
        val view = at(7).slidBy(700.0, 0.0, from = 7).view
        val later = view.with(document.with(mapOf(3 to 0.5, 20 to 3.0)))
        for (page in 7..8) assertEquals(view.rect(page), later.rect(page))
        // The bar comes or goes
        assertEquals(view.position, view.into(document, upright.copy(top = 100)).position, 1e-9)
        // Turned, the page stands still
        assertFalse(view.into(document, sideways).isBetweenPages)
    }

    @Test
    fun zoomKeepsThePointUnderTheFingers() {
        val page = at(7, down = 0.2, across = 0.2, zoom = 2.0)
        fun point(view: Viewport) = view.rect(7).let { (900.0 - it.left) / it.width to (1500.0 - it.top) / it.height }
        val zoomed = page.zoomedTo(3.0, 900.0, 1500.0, 900.0, 1500.0)
        assertEquals(point(page).first, point(zoomed).first, 1e-3)
        assertEquals(point(page).second, point(zoomed).second, 1e-3)
        assertEquals(at(7).rect(7), page.zoomedTo(1.0, 900.0, 1500.0, 900.0, 1500.0).rect(7))
    }

    @Test
    fun itsBeginningIsTheFirstPagesTop() {
        assertTrue(at(0).isAtStart)
        assertFalse(at(1).isAtStart)
        assertTrue(at(3).isStart(Place.START))
        assertFalse(at(3).isStart(at(3).place()))
    }

    @Test
    fun aPlaceAskedForIsReached() {
        val start = at(3)
        assertEquals(Place(9, 0.0, 0.0, 1.0), start.topOf(9))
        assertEquals(at(9).rect(9), Viewport.at(document, upright, start.placeOf(Spot(9, 0.9))).rect(9))
        val turned = at(3, frame = sideways)
        val view = Viewport.at(document, sideways, turned.placeOf(Spot(9, 0.4)))
        assertEquals(200 + 24.0, view.rect(9).run { top + 0.4 * height }, 1.0)
        val part = PageBox(0.1, 0.9, 0.3, 0.92)
        val shown = Viewport.at(document, sideways, turned.placeShowing(9, part))
        assertTrue(shown.shows(9, part))
        assertEquals(9, shown.currentPage())
    }

    @Test
    fun aThrownPageGoesOnAndASlowOneStays() {
        fun moved(from: Int, dx: Double) = at(from).slidBy(dx, 0.0, from).view
        assertEquals(8, moved(7, 100.0).pageAfter(1, from = 7, began = 7.0))
        assertEquals(7, moved(7, 600.0).pageAfter(0, from = 7, began = 7.0))
        assertEquals(8, moved(7, 700.0).pageAfter(0, from = 7, began = 7.0))
        // Thrown back where it came from
        assertEquals(7, moved(7, 700.0).pageAfter(-1, from = 7, began = 7.0))
        assertEquals(7, moved(7, -100.0).pageAfter(1, from = 7, began = 7.0))
        // Again before the last one has come: one page each
        assertEquals(9, moved(7, 0.95 * step).pageAfter(1, from = 8, began = 7.8))
        assertEquals(5, moved(7, -0.95 * step).pageAfter(-1, from = 6, began = 6.2))
        assertEquals(7, moved(7, 0.6 * step).pageAfter(-1, from = 8, began = 7.8))
        assertEquals(49, at(49).slidBy(-100.0, 0.0, from = 49).view.pageAfter(1, from = 49, began = 49.0))
    }

    @Test
    fun aJumpToTheNextPageTakesTheOldOneAlong() {
        val start = at(7)
        val jump = Jump(start, Place(8, 0.0, 0.0, 1.0))
        assertTrue(jump.isAway)
        assertFalse(jump.isFar)
        assertEquals(start.rect(7), jump.at(document, 0.0).rect(7))
        assertEquals(7.5, jump.at(document, 0.5).position, 1e-9)
        assertEquals(7..8, jump.at(document, 0.25).visiblePages())
        assertEquals(at(8).rect(8), jump.at(document, 1.0).rect(8))
        // The spring goes a little further, the page doesn't
        assertFalse(jump.at(document, 1.01).isBetweenPages)
    }

    @Test
    fun aJumpFurtherComesFromTheSideAlone() {
        val jump = Jump(at(7), Place(30, 0.0, 0.0, 1.0))
        assertTrue(jump.isFar)
        val begins = jump.at(document, 0.0)
        assertEquals(30..30, begins.visiblePages())
        assertEquals(step / 3, begins.rect(30).left.toDouble(), 1.0)
        assertEquals(0, jump.at(document, 1.0).rect(30).left)
        assertEquals(-step / 3, Jump(at(30), Place(7, 0.0, 0.0, 1.0)).at(document, 0.0).rect(7).left.toDouble(), 1.0)
    }

    @Test
    fun aPageLetGoGoesTheRestOfTheWay() {
        val left = at(7, down = 0.3, across = 0.5, zoom = 2.0).slidBy(400.0, 0.0, from = 7).view
        val on = Jump(left, left.standing(8))
        assertFalse(on.isFar)
        assertEquals(left.rect(7), on.at(document, 0.0).rect(7))
        assertEquals(Place(8, 0.0, 0.0, 2.0), on.at(document, 1.0).place())
        val back = Jump(left, left.standing(7))
        assertEquals(left.rect(8), back.at(document, 0.0).rect(8))
        assertEquals(0.3, back.at(document, 1.0).place().down, 1e-9)
    }

    @Test
    fun keysGoByScreensThenByPages() {
        assertEquals(Place(8, 0.0, 0.0, 1.0), at(7).pressed(isForward = true))
        assertEquals(6, at(7).pressed(isForward = false)!!.page)
        assertNull(at(49).pressed(isForward = true))
        assertNull(at(0).pressed(isForward = false))
        // On its side: down to the page's end, then the next one; and back the same way
        var view = at(7, frame = sideways)
        var presses = 0
        while (view.currentPage() == 7) {
            view = Viewport.at(document, sideways, view.pressed(isForward = true)!!)
            presses++
        }
        assertEquals(6, presses)
        assertEquals(0.0, view.y, 0.0)
        val back = Viewport.at(document, sideways, view.pressed(isForward = false)!!)
        assertEquals(7, back.currentPage())
        assertEquals(980, back.rect(7).bottom)
    }

    @Test
    fun keysTurnAZoomedPageAndKeepItsPlace() {
        val view = at(7, down = 0.3, across = 0.3, zoom = 2.0)
        val next = Viewport.at(document, upright, view.pressed(isForward = true)!!)
        assertEquals(view.rect(7), next.rect(8))
        // It comes in from the side at that very height
        val half = Jump(view, next.place()).at(document, 0.5)
        assertEquals(7..8, half.visiblePages())
        assertEquals(view.rect(7).top, half.rect(8).top)
        assertEquals(view.rect(7).top, half.rect(7).top)
        assertEquals(view.rect(7), Viewport.at(document, upright, next.pressed(isForward = false)!!).rect(7))
        // Also at its end, and when only a little zoomed
        for (zoom in listOf(1.1, 1.3, 2.0)) {
            val end = at(7, down = 1.0, zoom = zoom)
            assertEquals(end.rect(7), Viewport.at(document, upright, end.pressed(isForward = true)!!).rect(8))
        }
        assertNull(at(49, zoom = 2.0).pressed(isForward = true))
        // One of another shape: the same part of its height
        val mixed = document.with(mapOf(8 to 1.0))
        assertEquals(0.3, at(7, down = 0.3, zoom = 3.0, layout = mixed).pressed(isForward = true)!!.down, 1e-9)
        // One too long to be seen whole is read from its beginning, or back from its end
        val long = document.with(mapOf(8 to 8.0))
        assertEquals(0.0, at(7, down = 0.3, zoom = 2.0, layout = long).pressed(isForward = true)!!.down, 0.0)
        val back = Viewport.at(long, upright, at(9, zoom = 2.0, layout = long).pressed(isForward = false)!!)
        assertEquals(2856 - 400, back.rect(8).bottom)
        assertEquals(8, back.pressed(isForward = false)!!.page)
    }

    @Test
    fun whatKeysLeadToIsDrawnAhead() {
        val view = at(7, down = 0.5, across = 0.4, zoom = 3.0, layout = document.with((0 until 50).associateWith { a4 }))
        val next = Viewport.at(view.layout, upright, view.pressed(isForward = true)!!)
        assertTrue(RenderPlan.ahead(view, 1000, byKeys = true).containsAll(RenderPlan.tiles(next, extra = 0)))
        assertFalse(RenderPlan.ahead(view, 1000).containsAll(RenderPlan.tiles(next, extra = 0)))
    }

    @Test
    fun whatKeysLeadToIsDrawnAheadInTheContinuousView() {
        val view = Viewport.at(document.with((0 until 50).associateWith { a4 }), upright.copy(leaf = null), Place(7, 1.0, 0.0, 1.0))
        assertEquals(8, view.currentPage())
        val next = Viewport.at(view.layout, view.frame, view.topOf(9))
        assertTrue(RenderPlan.ahead(view, 1000, byKeys = true).containsAll(RenderPlan.tiles(next, extra = 0)))
        assertEquals(RenderPlan.tiles(view, extra = view.frame.height / 4), RenderPlan.ahead(view, 1000))
    }

    @Test
    fun theNeighborsAreDrawnAheadAsTheyWillStand() {
        val view = at(7, layout = document.with((0 until 50).associateWith { a4 }))
        val shown = RenderPlan.tiles(view, extra = 0)
        val all = RenderPlan.ahead(view, 100)
        assertEquals(setOf(6, 7, 8), all.map { it.page }.toSet())
        assertTrue(all.containsAll(shown))
        // Memory for two pages: the next one comes first
        assertEquals(setOf(7, 8), RenderPlan.ahead(view, shown.size * 2).map { it.page }.toSet())
        assertEquals(setOf(7), RenderPlan.ahead(view, shown.size).map { it.page }.toSet())
    }
}
