package sh.hnet.reader.pages

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PageLinksTest {
    private val page = PageRect(100, 200, 1000, 1000)

    private fun link(vararg boxes: PageBox) = PageLink(boxes.toList(), LinkTarget.NotSupported)

    private val footnote = link(PageBox(0.5, 0.5, 0.51, 0.51))
    private val lines = link(PageBox(0.7, 0.1, 0.9, 0.12), PageBox(0.1, 0.12, 0.3, 0.14))

    private fun under(x: Int, y: Int, vararg links: PageLink) = linkUnder(links.toList(), page, x.toDouble(), y.toDouble(), 100.0)

    @Test
    fun aSmallOneTakesTheRoomAFingerNeeds() {
        // It stands at 600..610, 700..710: with a hundred pixels 555..655, 655..755
        assertSame(footnote, under(556, 750, footnote))
        assertNull(under(554, 705, footnote))
        assertNull(under(605, 756, footnote))
    }

    @Test
    fun betweenItsLinesThereIsNoLink() {
        assertSame(lines, under(900, 310, lines))
        assertSame(lines, under(300, 330, lines))
        assertNull(under(600, 320, lines))
    }

    @Test
    fun theNearestOfSeveral() {
        val next = link(PageBox(0.54, 0.5, 0.55, 0.51))
        assertSame(footnote, under(620, 705, footnote, next))
        assertSame(next, under(632, 705, footnote, next))
        // Of two in the same place the one drawn later
        val over = link(PageBox(0.5, 0.5, 0.51, 0.51))
        assertSame(over, under(605, 705, footnote, over))
    }
}
