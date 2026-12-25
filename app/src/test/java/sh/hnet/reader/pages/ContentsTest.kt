package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentsTest {
    private fun entry(level: Int, page: Int?, down: Double = 0.0) = ContentsEntry("", level, page?.let { Spot(it, down) })

    /** 1 (1.1, 1.2 (1.2.1)), 2 without a place (2.1), 3 */
    private val contents = Contents(listOf(entry(0, 0), entry(1, 0), entry(1, 2, 0.5), entry(2, 3), entry(0, null), entry(1, 5), entry(0, 8)))

    @Test
    fun showsWhatIsUnfolded() {
        assertEquals(listOf(0, 4, 6), contents.shown(emptySet()))
        assertEquals(listOf(0, 1, 2, 4, 6), contents.shown(setOf(0)))
        assertEquals(listOf(0, 1, 2, 3, 4, 6), contents.shown(setOf(0, 2)))
        // Unfolded under one that isn't
        assertEquals(listOf(0, 4, 6), contents.shown(setOf(2)))
        assertEquals(listOf(true, false, true, false, true, false, false), contents.entries.indices.map(contents::hasMore))
        assertEquals(listOf(2, 0), contents.above(3))
        assertEquals(setOf(0, 2), contents.openAtFirst(3))
        assertEquals(emptySet<Int>(), contents.openAtFirst(6))
    }

    @Test
    fun aSingleEntryOverAllIsUnfolded() {
        assertEquals(setOf(0), Contents(listOf(entry(0, 0), entry(1, 0), entry(1, 4))).openAtFirst(null))
        // A level left out
        assertEquals(listOf(0, 1), Contents(listOf(entry(0, 0), entry(3, 1))).shown(setOf(0)))
    }

    @Test
    fun afterAJumpTheEntryAskedForIsCurrent() {
        // Chapters a little below the top of their pages
        val book = Contents(listOf(entry(0, 2, 0.1), entry(0, 11, 0.1), entry(1, 11, 0.2)))
        assertEquals(1, book.current(Spot(11, 0.1), Spot(11, 0.35)))
        // To a page, which no entry begins with: by the line
        assertEquals(1, book.current(Spot(11), Spot(11, 0.15)))
        assertEquals(2, book.current(null, Spot(11, 0.35)))
        // The document's end, where the page asked for stays below the line
        assertEquals(2, book.current(Spot(12), Spot(10, 0.9)))
        assertEquals(0, book.current(Spot(3), null))
        assertNull(book.current(null, null))
    }

    @Test
    fun findsWhereAPlaceIs() {
        assertEquals(1, contents.at(Spot(0)))
        assertEquals(1, contents.at(Spot(2, 0.4)))
        assertEquals(2, contents.at(Spot(2, 0.5)))
        assertEquals(3, contents.at(Spot(4, 0.9)))
        assertEquals(5, contents.at(Spot(7)))
        assertEquals(6, contents.at(Spot(20)))
        assertNull(Contents(listOf(entry(0, 3))).at(Spot(2, 0.99)))
        // In the order of the places, not of the entries
        assertEquals(0, Contents(listOf(entry(0, 9), entry(0, 1))).at(Spot(12)))
        // Sections that name only their page: the last one goes on over the pages after it
        assertEquals(3, Contents(listOf(entry(0, 4), entry(1, 5), entry(1, 5), entry(1, 5), entry(0, 9))).at(Spot(7)))
        assertNull(Contents.NONE.at(Spot(0)))
        assertTrue(Contents.NONE.isEmpty)
    }
}
