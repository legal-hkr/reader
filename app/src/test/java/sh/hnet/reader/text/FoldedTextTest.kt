package sh.hnet.reader.text

import org.junit.Assert.assertEquals
import org.junit.Test

class FoldedTextTest {
    private val broken = BROKEN.toChar()

    private fun find(page: String, text: String) = FoldedText(page.codePoints().toArray()).find(text)

    @Test
    fun caseAndAccentsDoNotMatter() {
        assertEquals(listOf(0..4, 6..10), find("Świąt SWIAT", "świat"))
        assertEquals(listOf(0..4), find("ΛΌΓΟΣ", "λόγος"))
        // Except that ł is no l: SearchQuery asks for both
        assertEquals(emptyList<IntRange>(), find("łyk", "lyk"))
    }

    @Test
    fun aLetterMayStandForTwo() {
        assertEquals(listOf(2..3), find("a ﬁlm", "fil"))
        assertEquals(listOf(0..1), find("m² i", "m2"))
    }

    @Test
    fun anAccentThatStandsAloneIsNothing() {
        val page = "raz ´ dwa"
        assertEquals(listOf(0..8), find(page, page))
        assertEquals(listOf(0..8), find(page, "raz dwa"))
        assertEquals(listOf(0..2), find(page, "raz ´"))
        assertEquals(emptyList<IntRange>(), find(page, "´"))
    }

    @Test
    fun spacesAndLineEndsAreOneSpace() {
        assertEquals(listOf(0..6), find("raz \ndwa", "raz dw"))
        // None at all where people write without them
        assertEquals(listOf(1..4), find("東京都\n庁舎", "京都庁"))
    }

    @Test
    fun aWordBrokenAtALineEndIsWhole() {
        val page = "niespo$broken\ndzianie"
        assertEquals(listOf(0..14), find(page, "niespodzianie"))
        assertEquals(listOf(0..9), find(page, "niespo-dz"))
        // Neither begins with the hyphen
        assertEquals(listOf(8..9), find(page, "dz"))
    }

    @Test
    fun matchesDoNotShareLetters() {
        assertEquals(listOf(0..1, 2..3), find("aaaaa", "aa"))
        assertEquals(emptyList<IntRange>(), find("abc", ""))
        assertEquals(emptyList<IntRange>(), find("", "abc"))
        assertEquals(emptyList<IntRange>(), find("ab", "abc"))
    }
}
