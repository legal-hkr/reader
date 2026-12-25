package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Test
import sh.hnet.reader.text.Box

class PageWindowTest {
    private fun strips(page: Int, down: Double, heights: List<Int>, snap: (Int, Int) -> Int = { _, y -> y }) = PageWindow.strips(400, 20, Place(page, down, 0.0, 1.0), heights.size, { heights[it] }, snap)

    @Test
    fun insideAPage() = assertEquals(listOf(Strip(1, 1000, 500, 400, 0)), strips(1, 0.5, listOf(1000, 1000, 1000)))

    @Test
    fun beginsWithAWholeLine() = assertEquals(listOf(Strip(1, 1000, 488, 400, 0)), strips(1, 0.5, listOf(1000, 1000, 1000)) { _, y -> y - 12 })

    @Test
    fun goesOnToTheNextPage() = assertEquals(listOf(Strip(0, 1000, 900, 100, 0), Strip(1, 1000, 0, 280, 120)), strips(0, 0.9, listOf(1000, 1000)))

    @Test
    fun shortPagesOneUnderAnother() = assertEquals(listOf(Strip(0, 100, 0, 100, 0), Strip(1, 100, 0, 100, 120), Strip(2, 100, 0, 100, 240), Strip(3, 100, 0, 40, 360)), strips(0, 0.0, List(5) { 100 }))

    @Test
    fun atTheEndTheWindowIsFull() = assertEquals(listOf(Strip(1, 1000, 600, 400, 0)), strips(1, 0.95, listOf(1000, 1000)))

    @Test
    fun atTheEndOverTwoPages() = assertEquals(listOf(Strip(0, 1000, 820, 180, 0), Strip(1, 200, 0, 200, 200)), strips(1, 0.5, listOf(1000, 200)))

    @Test
    fun aDocumentShorterThanTheWindow() = assertEquals(listOf(Strip(0, 300, 0, 300, 0)), strips(0, 0.8, listOf(300)))

    @Test
    fun betweenTwoPagesTheNextOneBegins() = assertEquals(listOf(Strip(1, 1000, 0, 400, 0)), strips(0, 1.01, listOf(1000, 1000)))

    @Test
    fun aPageThatIsNoLongerThere() = assertEquals(listOf(Strip(1, 1000, 600, 400, 0)), strips(7, 0.9, listOf(1000, 1000)))

    @Test
    fun lines() {
        val lines = listOf(Box(0, 100, 50, 110), Box(0, 114, 50, 124), Box(60, 118, 90, 128))
        // Between the lines nothing is cut
        assertEquals(112.0, PageWindow.lineStart(lines, 112.0, 6.0), 0.0)
        // No closer to the line above than half way
        assertEquals(112.0, PageWindow.lineStart(lines, 120.0, 6.0), 0.0)
        assertEquals(94.0, PageWindow.lineStart(lines, 105.0, 6.0), 0.0)
        assertEquals(50.0, PageWindow.lineStart(emptyList(), 50.0, 6.0), 0.0)
    }
}
