package sh.hnet.reader.annotations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.PageBox

class MarkingTest {
    private val yellow = 0xFFE04D
    private val blue = 0x94D2FF

    private fun line(row: Int, left: Double, right: Double) = PageBox(left, row * 0.03, right, row * 0.03 + 0.02)

    private fun Edits.mark(color: Int, vararg lines: PageBox) = marking(0, lines.toList(), color, highlights)

    private fun inFile(place: Int, color: Int, hasNote: Boolean, vararg lines: PageBox) = Highlight(AnnotationKey(0, place), lines.toList(), color, hasNote)

    @Test
    fun theSameColorMakesItLonger() {
        val edits = Edits().mark(yellow, line(1, 0.2, 0.5)).mark(yellow, line(1, 0.4, 0.8), line(2, 0.1, 0.3))
        assertEquals(listOf(line(1, 0.2, 0.8), line(2, 0.1, 0.3)), edits.highlights.single().lines)
        // Within it nothing happens
        assertEquals(edits, edits.mark(yellow, line(1, 0.3, 0.6)))
    }

    @Test
    fun aStrokeBetweenTwoMakesOneOfThem() {
        val two = Edits().mark(yellow, line(1, 0.1, 0.3)).mark(yellow, line(1, 0.6, 0.9))
        assertEquals(2, two.highlights.size)
        assertEquals(listOf(line(1, 0.1, 0.9)), two.mark(yellow, line(1, 0.2, 0.7)).highlights.single().lines)
    }

    @Test
    fun neighborsStayByThemselves() {
        val edits = Edits().mark(yellow, line(1, 0.1, 0.3)).mark(yellow, line(1, 0.32, 0.5)).mark(yellow, PageBox(0.1, 0.045, 0.5, 0.068))
        assertEquals(3, edits.highlights.size)
    }

    @Test
    fun anotherColorTakesOnlyItsPlace() {
        val edits = Edits().mark(yellow, line(1, 0.1, 0.9), line(2, 0.1, 0.9)).mark(blue, line(1, 0.3, 0.5))
        assertEquals(listOf(yellow to listOf(line(1, 0.1, 0.3), line(1, 0.5, 0.9), line(2, 0.1, 0.9)), blue to listOf(line(1, 0.3, 0.5))), edits.highlights.map { it.color to it.lines })
        // And back: one again, and nothing of the other
        val back = edits.mark(yellow, line(1, 0.2, 0.6))
        assertEquals(yellow, back.highlights.single().color)
        assertEquals(setOf(line(1, 0.1, 0.9), line(2, 0.1, 0.9)), back.highlights.single().lines.toSet())
    }

    @Test
    fun oneCoveredWholeGoes() {
        val old = inFile(4, yellow, false, line(1, 0.3, 0.5))
        val edits = Edits().marking(0, listOf(line(1, 0.2, 0.6)), blue, listOf(old))
        assertEquals(setOf(old.key), edits.removed)
        assertEquals(listOf(line(1, 0.2, 0.6)), edits.highlights.single().lines)
    }

    @Test
    fun oneOfTheFileGoesOnAsItself() {
        val old = inFile(4, yellow, false, line(1, 0.3, 0.5))
        val edits = Edits().marking(0, listOf(line(1, 0.4, 0.6)), yellow, listOf(old))
        assertEquals(listOf(old.copy(lines = listOf(line(1, 0.3, 0.6)))), edits.highlights)
        // A stroke that adds nothing changes nothing in the file
        assertTrue(Edits().marking(0, listOf(line(1, 0.35, 0.45)), yellow, listOf(old)).isEmpty)
    }

    @Test
    fun aHardlyOtherColorOfAnotherProgramIsTheSame() {
        val old = inFile(4, 0xFEE14D, false, line(1, 0.3, 0.5))
        assertEquals(listOf(old.copy(lines = listOf(line(1, 0.3, 0.6)))), Edits().marking(0, listOf(line(1, 0.4, 0.6)), yellow, listOf(old)).highlights)
    }

    @Test
    fun notesAreNeverLost() {
        val one = inFile(0, yellow, true, line(1, 0.1, 0.3))
        val other = inFile(1, yellow, true, line(1, 0.5, 0.7))
        for (color in listOf(yellow, blue)) {
            val edits = Edits().marking(0, listOf(line(1, 0.1, 0.9)), color, listOf(one, other))
            assertTrue(edits.removed.isEmpty())
            val now = listOf(one, other).map { old -> edits.highlights.firstOrNull { it.key == old.key } ?: old }
            assertTrue(now.all { it.color == color && it.hasNote })
            assertEquals(listOf(line(1, 0.1, 0.5), line(1, 0.7, 0.9)), now[0].lines)
            assertEquals(other.lines, now[1].lines)
        }
    }

    @Test
    fun onAPageWithoutTextTheHeightMayDiffer() {
        val edits = Edits().mark(yellow, PageBox(0.1, 0.100, 0.5, 0.115)).mark(yellow, PageBox(0.4, 0.104, 0.8, 0.119))
        assertEquals(listOf(PageBox(0.1, 0.100, 0.8, 0.115)), edits.highlights.single().lines)
    }
}
