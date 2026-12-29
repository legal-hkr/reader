package sh.hnet.reader.annotations

import kotlin.math.max
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox

class TextsTest {
    /** A page of 600 × 800 points: 6000 × 8000 units. */
    private val page = TextPage(600.0, 800.0)

    /** Each letter is half as wide as it is high, and a line breaks anywhere. */
    private val measure: TextMeasure = { text, size, width ->
        val letter = (size * 5).toInt()
        val inLine = max(1, width / letter)
        val lines = text.split('\n').flatMap { it.chunked(inLine).ifEmpty { listOf("") } }
        TextExtent(if (lines.size > text.count { it == '\n' } + 1) width else lines.maxOf { it.length } * letter, lines.size * (size * 12).toInt())
    }

    private fun text(text: String, left: Double, top: Double) = TextBox(AnnotationKey(0, number = 1), PageBox(left / 600, top / 800, left / 600, top / 800), text, 0, 20.0)

    /** In points. */
    private fun assertBox(left: Double, top: Double, width: Double, height: Double, one: TextBox) {
        for ((wanted, now) in listOf(left to one.box.left * 600, top to one.box.top * 800, width to one.box.width * 600, height to one.box.height * 800)) assertEquals(wanted, now, 0.02)
    }

    @Test
    fun theBoxGrowsWithTheText() {
        // Letters 10 points wide, lines 24 points high, a margin of 5
        assertBox(100.0, 100.0, 60.0, 34.0, text("abcde", 100.0, 100.0).laidOut(page, measure))
        assertBox(100.0, 100.0, 60.0, 58.0, text("abcde\nab", 100.0, 100.0).laidOut(page, measure))
        // An empty one is seen too
        assertBox(100.0, 100.0, 50.0, 34.0, text("", 100.0, 100.0).laidOut(page, measure))
        // At the edge of the page the lines break
        assertBox(500.0, 100.0, 100.0, 58.0, text("abcdefghijk", 500.0, 100.0).laidOut(page, measure))
        // A finger right at that edge leaves room for three letters
        assertBox(530.0, 100.0, 70.0, 58.0, text("abcdefghijk", 598.0, 100.0).laidOut(page, measure))
        assertBox(0.0, 0.0, 20.0, 34.0, text("a", -5.0, -5.0).laidOut(page, measure))
    }

    @Test
    fun atTheBottomOfThePageItGoesUp() {
        val low = text("ab\nab", 100.0, 780.0)
        assertBox(100.0, 742.0, 30.0, 58.0, low.laidOut(page, measure))
        // One higher than the page begins at its top
        assertEquals(0.0, low.copy(text = "a\n".repeat(50)).laidOut(page, measure).box.top, 0.0)
        // Nor does it leave what is shown of a page
        assertBox(100.0, 342.0, 30.0, 58.0, low.laidOut(TextPage(600.0, 800.0, PageBox(0.0, 0.0, 1.0, 0.5)), measure))
    }

    @Test
    fun aWidthSetByHandStays() {
        val one = text("abcdefghij", 100.0, 100.0).laidOut(page, measure)
        val narrow = one.widenedTo(170.0 / 600, isLeft = false, page, measure)
        assertBox(100.0, 100.0, 70.0, 58.0, narrow)
        assertTrue(narrow.isFixed)
        // Typed on it grows down only
        assertBox(100.0, 100.0, 70.0, 82.0, narrow.copy(text = narrow.text + "klm").laidOut(page, measure))
        // By its left side the right one stays
        assertBox(130.0, 100.0, 80.0, 58.0, one.widenedTo(130.0 / 600, isLeft = true, page, measure))
        // Never narrower than three letters, nor beyond the page
        assertBox(100.0, 100.0, 70.0, 58.0, one.widenedTo(0.0, isLeft = false, page, measure))
        assertBox(140.0, 100.0, 70.0, 58.0, one.widenedTo(1.0, isLeft = true, page, measure))
        assertBox(100.0, 100.0, 500.0, 34.0, one.widenedTo(2.0, isLeft = false, page, measure))
        assertBox(0.0, 100.0, 210.0, 34.0, one.widenedTo(-1.0, isLeft = true, page, measure))
    }

    @Test
    fun linesAreAsWideInTheBoxAsTheyWereLaidOut() {
        val one = text("abcdefghijk", 333.3, 100.0).copy(size = 13.7)
        for (now in listOf(one.laidOut(page, measure), one.widenedTo(0.71234, isLeft = false, page, measure))) {
            assertEquals(now.box.width * 6000 - 2 * textMargin(13.7), now.lineIn(page).toDouble(), 0.01)
            val again = now.copy(isFixed = true).laidOut(page, measure)
            assertEquals(now.box.right, again.box.right, 0.000001)
            assertEquals(now.box.bottom, again.box.bottom, 0.000001)
        }
    }

    @Test
    fun keepsOnlyWhatIsText() {
        assertEquals("a\nb\n\tc", cleanText("a\r\nb\r\tc \n "))
        assertEquals("  a", cleanText("  a" + Char(0) + Char(7)))
        assertEquals("a😀b", cleanText("a😀" + Char(0xD83D) + "b" + Char(0xDE00)))
        assertEquals("", cleanText(" \n "))
    }

    @Test
    fun sizesGoWithThePage() {
        assertEquals(listOf(10.0, 14.0, 20.0), TextSize.entries.map { it.on(595.0, 842.0) })
        assertEquals(listOf(10.0, 14.0, 20.0), TextSize.entries.map { it.on(842.0, 595.0) })
        assertEquals(35.0, TextSize.MEDIUM.on(1487.5, 2105.0), 0.0)
        for (one in TextSize.entries) assertEquals(one, TextSize.of(one.on(1600.0, 900.0), 1600.0, 900.0))
        // A label a few points high, too
        assertEquals(listOf(0.1, 0.1, 0.2), TextSize.entries.map { it.on(100.0, 5.0) })
        assertEquals(TextLook(PenInk.RED.color, TextSize.LARGE, false), TextLook.of("red", "large", false))
        assertEquals(TextLook(PenInk.BLUE.color, TextSize.MEDIUM, true), TextLook.of("violet", null, null))
    }

    @Test
    fun movesWithinThePage() {
        val one = text("abcde", 100.0, 100.0).laidOut(page, measure)
        val moved = one.movedBy(2.0, 0.1, page.room)
        assertBox(540.0, 180.0, 60.0, 34.0, moved)
        assertTrue(moved.looksAs(one))
        assertFalse(moved.copy(color = 5).looksAs(one))
        assertFalse(one.copy(text = "abcdef").laidOut(page, measure).looksAs(one))
        assertSame(one, one.movedBy(0.0, 0.0, page.room))
    }

    @Test
    fun theEraserTakesAllOfIt() {
        val one = text("abcde", 100.0, 100.0).laidOut(page, measure)
        val edits = Edits().changing(one)
        val under = one.linesUnder(InkPoint(0.2, 0.0), InkPoint(0.2, 0.3), 0.0, PageScale(600.0, 800.0, 1.0))
        assertEquals(setOf(0), under)
        assertTrue(edits.erasing(mapOf(one.key to under), listOf(one)).isEmpty)
        assertEquals(edits, Json.decodeFromString(Edits.serializer(), Json.encodeToString(Edits.serializer(), edits)))
        assertEquals(2, edits.newKey(0).number)
    }
}
