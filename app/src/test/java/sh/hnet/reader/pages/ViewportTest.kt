package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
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
}
