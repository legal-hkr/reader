package sh.hnet.reader.annotations

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.PageMark

class DrawingsTest {
    /** A page of 600 × 800 points, a pixel each. */
    private val scale = PageScale(600.0, 800.0, 1.0)
    private val whole = PageBox(0.0, 0.0, 1.0, 1.0)
    private val key = AnnotationKey(0, number = 1)

    private fun line(vararg points: Pair<Int, Int>) = points.map { (x, y) -> InkPoint(x / 600.0, y / 800.0) }

    private fun at(x: Int, y: Int) = InkPoint(x / 600.0, y / 800.0)

    private val cross = Drawing(key, listOf(line(100 to 100, 200 to 100), line(150 to 50, 150 to 150)), 0, 2.0)

    @Test
    fun linesSoonAfterOneAnotherAreOneDrawing() {
        val one = Edits().drawing(key, line(1 to 1, 5 to 5), 7, 2.0)
        assertTrue(one.goesOn(key, 0, 7, 2.0))
        for ((page, color, width) in listOf(Triple(1, 7, 2.0), Triple(0, 8, 2.0), Triple(0, 7, 4.0))) assertEquals(false, one.goesOn(key, page, color, width))
        // A very long one ends there, or the file couldn't be read again
        assertEquals(false, one.drawing(key, List(20_000) { at(it % 600, it % 800) }, 7, 2.0).goesOn(key, 0, 7, 2.0))
        assertEquals(2, one.drawing(key, line(9 to 9), 7, 2.0).drawings.single().lines.size)
        // A new one never takes the number of a highlight
        assertEquals(2, Edits().adding(0, listOf(whole), 1).newKey(0).number)
    }

    @Test
    fun comesBackFromText() {
        val edits = Edits().changing(cross).removing(AnnotationKey(2, 1))
        assertEquals(edits, Json.decodeFromString(Edits.serializer(), Json.encodeToString(Edits.serializer(), edits)))
        // One kept before there were drawings
        assertEquals(setOf(AnnotationKey(2, 1)), Json.decodeFromString(Edits.serializer(), """{"removed":[{"page":2,"place":1}]}""").removed)
    }

    @Test
    fun theEraserTakesWholeLines() {
        fun erased(from: InkPoint, to: InkPoint = from) = cross.linesUnder(from, to, 5.0, scale)
        assertEquals(setOf(0), erased(at(120, 104)))
        assertEquals(emptySet<Int>(), erased(at(120, 107)))
        assertEquals(setOf(0, 1), erased(at(150, 100)))
        // Between two places a quick finger was seen at
        assertEquals(setOf(0), erased(at(120, 0), at(120, 300)))
        assertEquals(setOf(0, 1), erased(at(140, 60), at(190, 140)))
        val dot = Drawing(key, listOf(line(300 to 300)), 0, 4.0)
        assertEquals(setOf(0), dot.linesUnder(at(300, 200), at(306, 400), 5.0, scale))
        assertEquals(emptySet<Int>(), dot.linesUnder(at(300, 200), at(300, 290), 5.0, scale))
    }

    @Test
    fun theEraserTakesWholeHighlights() {
        val highlight = Highlight(key, listOf(PageBox(0.1, 0.1, 0.5, 0.12), PageBox(0.1, 0.13, 0.2, 0.15)), 1)
        assertEquals(setOf(0), highlight.linesUnder(InkPoint(0.3, 0.05), InkPoint(0.3, 0.3), 0.0, scale))
        assertEquals(emptySet<Int>(), highlight.linesUnder(InkPoint(0.6, 0.05), InkPoint(0.6, 0.3), 0.0, scale))
        assertEquals(setOf(0, 1), highlight.linesUnder(InkPoint(0.15, 0.05), InkPoint(0.15, 0.3), 0.0, scale))
        val mark = ForeignMark(AnnotationKey(0, 3), PageMark.Kind.UNDERLINE, listOf(whole))
        val edits = Edits().changing(highlight).changing(cross.copy(key = AnnotationKey(0, 2)))
        val present = listOf(mark) + edits.changed
        val after = edits.erasing(mapOf(highlight.key to setOf(0), mark.key to setOf(0), AnnotationKey(0, 2) to setOf(1)), present)
        assertEquals(emptyList<Highlight>(), after.highlights)
        assertEquals(setOf(mark.key), after.removed)
        assertEquals(listOf(cross.lines[0]), after.drawings.single().lines)
        // Its last line: nothing is left of it, and the one in the file goes too
        assertEquals(setOf(mark.key, AnnotationKey(0, 2)), after.erasing(mapOf(AnnotationKey(0, 2) to setOf(0)), after.drawings).removed)
        assertSame(edits, edits.erasing(emptyMap(), present))
    }

    @Test
    fun movedItStaysOnThePage() {
        val moved = cross.movedBy(0.1, -0.5, whole)
        assertEquals(0.0, moved.bounds.top, 0.00001)
        assertEquals(cross.bounds.left + 0.1, moved.bounds.left, 0.00001)
        val by = moved.movedFrom(cross)!!
        assertEquals(0.1, by.x, 0.00001)
        assertEquals(-0.0625, by.y, 0.00001)
        assertNull(moved.copy(color = 5).movedFrom(cross))
        assertNull(cross.copy(lines = cross.lines.take(1)).movedFrom(cross))
        assertSame(cross, cross.movedBy(0.0, 0.0, whole))
        // One of another program that lies outside already can only come in
        val outside = Drawing(key, listOf(listOf(InkPoint(-0.2, 0.5), InkPoint(0.3, 0.5))), 0, 1.0)
        assertSame(outside, outside.movedBy(-0.1, 0.0, whole))
        assertEquals(-0.1, outside.movedBy(0.1, 0.0, whole).bounds.left, 0.00001)
    }

    @Test
    fun pointsThatAddNothingAreLeftOut() {
        val many = List(1000) { at(100, 100).copy(x = (100 + it / 10.0) / 600) }
        val kept = many.thinned(1.5, scale)
        assertTrue(kept.size in 60..70)
        assertEquals(many.last().x, kept.last().x, 0.000001)
        // A stylus that only trembled has made a dot
        assertEquals(1, listOf(at(5, 5), at(5, 5), at(6, 5)).thinned(1.5, scale).size)
    }

    @Test
    fun unknownInksAndWidthsAreTheUsualOnes() {
        assertEquals(listOf(PenInk.GREEN, PenInk.RED, PenInk.RED), listOf("green", "pink", null).map(PenInk::named))
        assertEquals(listOf(PenWidth.THICK, PenWidth.MEDIUM), listOf("thick", null).map(PenWidth::named))
    }
}
