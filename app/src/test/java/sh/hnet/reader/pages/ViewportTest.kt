package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTest {
    private val a4 = 1.4142
    private val portrait = Frame(1280, 2856, 300, 400, 24.0)
    private val landscape = Frame(2700, 1280, 200, 300, 24.0)
    private val document = PageLayout.of(500, a4)

    @Test
    fun startsUnderTheTopBarAndEndsClearOfTheToolbar() {
        val start = Viewport.at(document, portrait, Place.START)
        assertEquals(PageRect(0, 300, 1280, 1810), start.rect(0))
        assertEquals(start.y, start.movedBy(0.0, -500.0).y, 0.0)
        val end = start.movedBy(0.0, 1e9)
        assertEquals((portrait.height - portrait.bottom).toDouble(), end.rect(499).bottom.toDouble(), 1.0)
    }

    @Test
    fun goesToTheEdgeWithTheTopBarAndBack() {
        val hidden = portrait.copy(top = 0)
        val read = Viewport.at(document, portrait, Place(20, 0.4, 0.1, 1.5))
        val up = Viewport.at(document, hidden, read.place())
        assertEquals(read.rect(20).top - 300, up.rect(20).top)
        assertEquals(read.rect(20), Viewport.at(document, portrait, up.place()).rect(20))
        // The end of the document stays clear of the toolbar, so there is nowhere to go
        val end = read.movedBy(0.0, 1e9)
        assertEquals(end.rect(499), Viewport.at(document, hidden, end.place()).rect(499))
    }

    @Test
    fun theEndStaysWhereItIsWhenTheTopBarComesBack() {
        val hidden = portrait.copy(top = 0)
        val end = Viewport.at(document, hidden, Place(20, 0.4, 0.1, 1.0)).movedBy(0.0, 1e9)
        val place = end.placeUnder(portrait)
        // At each step of the bar's way
        for (top in listOf(1, 150, 299, 300)) assertEquals(end.rect(499).bottom.toDouble(), Viewport.at(document, portrait.copy(top = top), place).rect(499).bottom.toDouble(), 1.0)
        // Elsewhere, and in a document that fits on the screen, the line at the top is kept
        val read = Viewport.at(document, hidden, Place(20, 0.4, 0.1, 1.0))
        assertEquals(read.place(), read.placeUnder(portrait))
        val short = Viewport.at(PageLayout.of(1, 0.6), hidden, Place.START)
        assertEquals(short.place(), short.placeUnder(portrait))
    }

    @Test
    fun movesNoFurtherThanAPartOfThePageNeeds() {
        val view = Viewport.at(document, portrait, Place(20, 0.4, 0.2, 2.0))
        val rect = view.rect(20)
        fun part(left: Int, top: Int, right: Int, bottom: Int) = PageBox((left - rect.left).toDouble() / rect.width, (top - rect.top).toDouble() / rect.height, (right - rect.left).toDouble() / rect.width, (bottom - rect.top).toDouble() / rect.height)
        fun assertWay(across: Int, down: Int, part: PageBox) {
            val way = view.wayTo(20, part, 10.0)
            assertEquals(across.toDouble(), way.first, 1.0)
            assertEquals(down.toDouble(), way.second, 1.0)
        }
        assertWay(0, 0, part(100, 400, 200, 500))
        // Under the top bar and beyond the left edge; under the toolbar and beyond the right one
        assertWay(-60, -110, part(-50, 200, 0, 300))
        assertWay(30, 54, part(1250, 2400, 1300, 2500))
        // Too large: its beginning
        assertWay(90, 90, part(100, 400, 2000, 4000))
        // Nothing is free between the bar and the keyboard
        val covered = Viewport.at(document, portrait.copy(bottom = 2700), view.place())
        assertEquals(90.0, covered.wayTo(20, part(100, 400, 200, 500), 10.0).second, 1.0)
    }

    @Test
    fun progressGoesEvenlyByPages() {
        // Pages of very different heights: the thumb's way is the same for each
        val mixed = document.with((0 until 250).associateWith { 0.4 })
        val start = Viewport.at(mixed, portrait, Place.START)
        assertEquals(0.0, start.progress, 1e-9)
        assertEquals(1.0, start.movedBy(0.0, 1e9).progress, 1e-9)
        for (part in listOf(0.0, 0.1, 0.33, 0.5, 0.77, 1.0)) assertEquals(part, start.atProgress(part).progress, 1e-6)
        assertEquals(250.0, start.atProgress(0.5).place().page.toDouble(), 2.0)
        assertEquals(0.0, Viewport.at(PageLayout.of(1, 0.6), portrait, Place.START).progress, 0.0)
    }

    @Test
    fun knowsItsBeginning() {
        for (zoom in listOf(0.5, 1.0, 3.0)) {
            val view = Viewport.at(document, portrait, Place(20, 0.4, 0.1, zoom))
            assertFalse(view.isAtStart)
            // Where Back leads must count as the beginning, or it would never lead out
            assertTrue(Viewport.at(document, portrait, view.placeOf(Spot(0))).isAtStart)
        }
        val start = Viewport.at(document, portrait, Place.START)
        assertTrue(start.movedBy(0.0, 10.0).isAtStart)
        assertFalse(start.movedBy(0.0, 200.0).isAtStart)
        // Turned upright, three slides fit: the one read before the turn is still no beginning
        val slides = PageLayout.of(3, 0.3)
        val slide = Viewport.at(slides, landscape, Place(1, 0.5, 0.0, 1.0)).place()
        val upright = Viewport.at(slides, portrait, slide)
        assertTrue(upright.isAtStart)
        assertFalse(upright.isStart(slide))
        assertTrue(upright.isStart(upright.place()))
        // All of it is on the screen
        assertTrue(Viewport.at(PageLayout.of(1, 0.6), portrait, Place(0, 0.5, 0.0, 1.0)).isAtStart)
    }

    @Test
    fun progressKeepsTheZoomAndTheSide() {
        val zoomed = Viewport.at(document, portrait, Place(20, 0.4, 0.3, 2.5))
        val moved = zoomed.atProgress(0.6)
        assertEquals(zoomed.zoom, moved.zoom, 0.0)
        assertEquals(zoomed.x, moved.x, 1e-6)
    }

    @Test
    fun goesToThePagesTop() {
        val start = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 1.0))
        fun atPage(page: Int) = Viewport.at(document, portrait, start.topOf(page))
        val view = atPage(123)
        // As far from the top bar as from the page before it
        assertEquals(portrait.top + portrait.gap, view.rect(123).top.toDouble(), 1.0)
        assertEquals(portrait.top.toDouble(), view.rect(122).bottom.toDouble(), 1.0)
        assertEquals(123, view.currentPage())
        assertEquals(portrait.top, atPage(0).rect(0).top)
        // The last page can't come up to the top bar when it is lower than the screen: the end is where it stops
        assertEquals(1.0, atPage(499).progress, 1e-9)
    }

    @Test
    fun shortDocumentStaysAtTheTop() {
        val card = Viewport.at(PageLayout.of(1, 0.6), portrait, Place.START).movedBy(0.0, 400.0)
        assertEquals(0.0, card.y, 0.0)
        assertEquals(0, card.currentPage())
    }

    @Test
    fun turningThereAndBackKeepsTheLine() {
        val before = Viewport.at(document, portrait, Place(46, 0.37, 0.0, 1.0))
        val turned = Viewport.at(document, landscape, before.place())
        assertEquals(46, turned.place().page)
        assertEquals(0.37, turned.place().down, 1e-9)
        val back = Viewport.at(document, portrait, turned.place())
        assertEquals(before.y, back.y, 1e-6)
    }

    @Test
    fun pageSizesReadLaterMoveNothingOnTheScreen() {
        val before = Viewport.at(document, portrait, Place(100, 0.5, 0.0, 1.0))
        val after = before.with(document.with(mapOf(3 to 0.5, 40 to 14.0, 99 to 1.0, 200 to 2.0)))
        assertEquals(before.rect(100), after.rect(100))
        assertEquals(before.rect(101).top, after.rect(101).top)
        assertTrue(after.y != before.y)
    }

    @Test
    fun zoomKeepsThePointUnderTheFingers() {
        val before = Viewport.at(document, portrait, Place(10, 0.4, 0.0, 1.0))
        val after = before.zoomedTo(3.0, 900.0, 1500.0)
        fun point(view: Viewport): Pair<Double, Double> = view.rect(10).let { (900.0 - it.left) / it.width to (1500.0 - it.top) / it.height }
        assertEquals(point(before).first, point(after).first, 1e-3)
        assertEquals(point(before).second, point(after).second, 1e-3)
        val back = after.zoomedTo(1.0, 900.0, 1500.0)
        assertEquals(before.y, back.y, 1e-6)
        assertEquals(0.0, back.x, 0.0)
    }

    @Test
    fun zoomStaysWithinItsLimits() {
        val view = Viewport.at(document, portrait, Place.START)
        assertEquals(8.0, view.zoomedTo(50.0, 0.0, 0.0).zoom, 0.0)
        // An A4 page fits a portrait screen at the width, so there is nothing smaller
        assertEquals(1.0, view.zoomedTo(0.1, 0.0, 0.0).zoom, 0.0)
        // In landscape the whole page is smaller than the width and stands in the middle
        val whole = Viewport.at(document, landscape, Place.START).zoomedTo(0.1, 0.0, 0.0)
        assertEquals(landscape.height, whole.rect(0).height)
        assertEquals((landscape.width - whole.rect(0).right).toDouble(), whole.rect(0).left.toDouble(), 1.0)
        val receipt = Viewport.at(PageLayout.of(1, 37.0), portrait, Place.START).zoomedTo(0.01, 0.0, 0.0)
        assertEquals(0.25, receipt.zoom, 0.0)
    }

    @Test
    fun aPinchOnAPageThatAllowsLessDoesNotJump() {
        // A whole portrait page in landscape, then scrolled to a page lying on its side
        val mixed = PageLayout.of(2, a4).with(mapOf(1 to 0.7))
        val whole = Viewport.at(mixed, landscape, Place.START).zoomedTo(0.1, 0.0, 0.0)
        val scrolled = whole.movedBy(0.0, 1e9)
        assertEquals(1, scrolled.currentPage())
        assertTrue(scrolled.minZoom > scrolled.zoom)
        assertEquals(scrolled.zoom, scrolled.zoomedTo(scrolled.zoom * 0.99, 500.0, 500.0).zoom, 0.0)
        assertEquals(scrolled.zoom * 1.1, scrolled.zoomedTo(scrolled.zoom * 1.1, 500.0, 500.0).zoom, 1e-9)
    }

    @Test
    fun sidewaysNothingLeavesThePage() {
        val zoomed = Viewport.at(document, portrait, Place(5, 0.2, 0.0, 2.0))
        assertEquals(0, zoomed.movedBy(-100.0, 0.0).rect(5).left)
        assertEquals(portrait.width, zoomed.movedBy(1e6, 0.0).rect(5).right)
    }

    @Test
    fun aLongDocumentAtTheLargestZoomCountsSinglePixels() {
        val long = PageLayout.of(2000, a4)
        val view = Viewport.at(long, portrait, Place(1999, 0.1, 0.3, 8.0))
        val moved = view.movedBy(0.0, 1.0)
        assertEquals(view.rect(1999).top - 1, moved.rect(1999).top)
        assertEquals(1999, moved.currentPage())
    }

    @Test
    fun theCurrentPageCoversMostOfTheScreen() {
        val view = Viewport.at(document, portrait, Place(7, 0.9, 0.0, 1.0))
        assertEquals(8, view.currentPage())
        assertEquals(7, view.visiblePages().first)
    }

    @Test
    fun aColumnFillsTheWidthAndStaysAtItsHeight() {
        val start = Viewport.at(document, portrait, Place(3, 0.2, 0.0, 1.0))
        // The right one of two columns of an A4 page
        val zoom = start.zoomForColumn(3, 307 / 595.0, 539 / 595.0, 48.0)!!
        val fitted = start.zoomedTo(zoom, start.acrossOnScreen(3, (307 + 539) / 2 / 595.0), 1500.0, portrait.width / 2.0, 1500.0)
        assertEquals(48.0, fitted.acrossOnScreen(3, 307 / 595.0), 0.5)
        assertEquals(portrait.width - 48.0, fitted.acrossOnScreen(3, 539 / 595.0), 0.5)
        val page = start.visiblePages().first { start.rect(it).let { rect -> 1500 in rect.top until rect.bottom } }
        fun down(view: Viewport) = (1500.0 - view.rect(page).top) / view.rect(page).height
        assertEquals(down(start), down(fitted), 0.001)
    }

    @Test
    fun oneColumnLosesItsMarginsAndNoMore() {
        val start = Viewport.at(document, portrait, Place.START)
        val zoom = start.zoomForColumn(0, 56 / 595.0, 539 / 595.0, 48.0)!!
        assertEquals(1.14, zoom, 0.01)
        // Text that fills the page already, and a page number alone
        assertEquals(null, start.zoomForColumn(0, 0.02, 0.98, 48.0))
        assertEquals(4.0, start.zoomForColumn(0, 0.5, 0.51, 48.0)!!, 0.0)
    }

    @Test
    fun onATabletThePageIsNarrowerThanTheView() {
        val tablet = Frame(2560, 1600, 200, 200, 16.0, page = 1680)
        val start = Viewport.at(document, tablet, Place.START)
        assertEquals(440, start.rect(0).left)
        assertEquals(1680, start.rect(0).width)
        assertEquals(false, start.isWiderThanRoom)
        val near = start.zoomedTo(2.0, 1280.0, 800.0)
        assertEquals(true, near.isWiderThanRoom)
        assertEquals(3360, near.rect(0).width)
        assertEquals(1280.0, near.rect(0).left + near.rect(0).width / 2.0, 1.0)
        assertEquals(start.place(), start.with(document).place())
    }

    @Test
    fun besideTheCameraThePageStandsInTheMiddleAndGrowsUnderIt() {
        val camera = Frame(2856, 1280, 200, 300, 24.0, side = 140)
        val start = Viewport.at(document, camera, Place(3, 0.2, 0.0, 1.0))
        val page = start.currentPage()
        assertEquals(140, start.rect(page).left)
        assertEquals(2856 - 140, start.rect(page).right)
        assertEquals(false, start.isWiderThanRoom)
        // Nothing to move at the width
        assertEquals(140, start.movedBy(50.0, 0.0).rect(page).left)

        // Closer it takes the whole screen
        val near = start.zoomedTo(1.5, 1428.0, 640.0)
        assertEquals(true, near.rect(page).left < 0 && near.rect(page).right > 2856)
        // And its edges can be moved out from under the camera, no further
        assertEquals(140, near.movedBy(-5000.0, 0.0).rect(page).left)
        assertEquals(2856 - 140, near.movedBy(5000.0, 0.0).rect(page).right)
        // Smaller it stays in the middle
        val far = start.zoomedTo(0.8, 300.0, 640.0).rect(page)
        assertEquals(far.left.toDouble(), (2856 - far.right).toDouble(), 1.0)
        // The point under the fingers stays there when a page grows out of the room
        val pinched = start.zoomedTo(1.2, 1400.0, 640.0)
        val across = (1400.0 - start.rect(page).left) / start.rect(page).width
        assertEquals(1400.0, pinched.acrossOnScreen(3, across), 0.5)
    }

    @Test
    fun aPlaceStandsUnderTheTopBarWithTheGapOverIt() {
        val start = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 1.0))
        val view = Viewport.at(document, portrait, start.placeOf(Spot(123, 0.3, 0.8)))
        assertEquals(portrait.top + portrait.gap, view.rect(123).top + 0.3 * view.rect(123).height, 1.5)
        assertEquals(0.0, view.x, 0.0)
        // At a page's top as the page itself
        assertEquals(start.topOf(123), start.placeOf(Spot(123)))
        assertEquals(start.topOf(499), start.placeOf(Spot(900)))
        assertEquals(Place.START, Viewport.at(document, portrait, Place.START).placeOf(Spot(0, 0.0, 0.5)))
    }

    @Test
    fun movesSidewaysOnlyToWhatIsOutsideTheScreen() {
        val zoomed = Viewport.at(document, portrait, Place(20, 0.4, 0.3, 2.0))
        assertEquals(0.3, zoomed.placeOf(Spot(30, 0.2, 0.5)).across, 1e-9)
        assertEquals(0.3, zoomed.placeOf(Spot(30, 0.2)).across, 1e-9)
        assertEquals(0.1 - portrait.gap * 2 / 2560, zoomed.placeOf(Spot(30, 0.2, 0.1)).across, 1e-9)
        assertEquals(0.9 - portrait.gap * 2 / 2560, zoomed.placeOf(Spot(30, 0.2, 0.9)).across, 1e-9)
    }

    @Test
    fun knowsWhatIsReadAtALine() {
        val view = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 1.0))
        assertEquals(20, view.spotAt(0.0).page)
        assertEquals(0.4, view.spotAt(0.0).down, 1e-6)
        val third = view.spotAt(1.0 / 3)
        assertEquals(20, third.page)
        assertEquals(0.4 + (portrait.height - portrait.top) / 3.0 / (1280 * a4), third.down, 1e-6)
        assertEquals(21, view.spotAt(0.9).page)
    }

    @Test
    fun aMatchStandsAThirdOfTheWayDown() {
        val part = PageBox(0.2, 0.5, 0.3, 0.51)
        val start = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 1.0))
        val view = Viewport.at(document, portrait, start.placeShowing(123, part))
        val free = portrait.height - portrait.bottom - portrait.top
        assertEquals(portrait.top + free / 3.0, view.rect(123).top + 0.5 * view.rect(123).height, 2.0)
        assertTrue(view.shows(123, part))
        assertFalse(start.shows(123, part))
        // At the beginning there is nothing above to make room with
        assertTrue(Viewport.at(document, portrait, start.placeShowing(0, PageBox(0.1, 0.0, 0.2, 0.01))).isAtStart)
    }

    @Test
    fun aMatchUnderABarIsNotSeen() {
        val view = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 1.0))
        val height = view.rect(20).height.toDouble()
        fun at(y: Int) = PageBox(0.1, (y - view.rect(20).top) / height, 0.2, (y + 10 - view.rect(20).top) / height)
        assertFalse(view.shows(20, at(portrait.top - 5)))
        assertTrue(view.shows(20, at(portrait.top + 5)))
        assertTrue(view.shows(20, at(portrait.height - portrait.bottom - 15)))
        assertFalse(view.shows(20, at(portrait.height - portrait.bottom - 5)))
    }

    @Test
    fun aZoomedPageGoesSidewaysToAMatchOutsideTheScreen() {
        val zoomed = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 3.0))
        val away = PageBox(0.8, 0.5, 0.85, 0.51)
        val view = Viewport.at(document, portrait, zoomed.placeShowing(20, away))
        assertTrue(view.shows(20, away))
        assertEquals(3.0, view.zoom, 0.0)
        // One seen already leaves the page where it is
        assertEquals(zoomed.x, Viewport.at(document, portrait, zoomed.placeShowing(30, PageBox(0.1, 0.5, 0.15, 0.51))).x, 1.0)
    }

    @Test
    fun aMatchAtTheVeryEndIsShown() {
        val start = Viewport.at(document, portrait, Place(20, 0.4, 0.0, 1.0))
        for (zoom in listOf(1.0, 2.0)) for (down in listOf(0.5, 0.8, 0.97)) {
            val part = PageBox(0.2, down, 0.3, down + 0.01)
            val view = Viewport.at(document, portrait, start.place().copy(zoom = zoom))
            assertTrue("$zoom $down", Viewport.at(document, portrait, view.placeShowing(document.count - 1, part)).shows(document.count - 1, part))
        }
    }
}
