package sh.hnet.reader.text

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {
    private fun query(text: String) = checkNotNull(SearchQuery.of(text))

    @Test
    fun needsTwoCharactersOrOneThatIsAWord() {
        assertNull(SearchQuery.of(""))
        assertNull(SearchQuery.of("  a "))
        assertEquals("ab", query(" ab\n").text)
        assertEquals("a b", query("a \n b").text)
        assertEquals("水", query("水").text)
    }

    /** As the system searches: without regard to case and diacritics, but with ł another letter than l. */
    private fun page(text: String): (String) -> List<Found> {
        fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase()
        return { wanted -> Regex.fromLiteral(plain(wanted)).findAll(plain(text)).map { Found(it.range.first, emptyList()) }.toList() }
    }

    private fun found(typed: String, page: String) = query(typed).find(page(page)).map { it.start }

    @Test
    fun anLMayStandForAStrokedOne() {
        assertEquals(setOf("Lala", "łala", "Lała", "łała"), SearchQuery.spellings("Lala").toSet())
        assertEquals(listOf(0, 6), found("lodka", "łódka lodka"))
        assertEquals(listOf(4), found("zwieksz", "nie zwiększaj"))
        // Who writes it means it
        assertEquals(listOf(6), found("łódka", "lodka łódka"))
    }

    @Test
    fun aPhraseMayHaveBothLettersManyTimes() {
        assertEquals(listOf(4), found("wlasciciel lokalu", "Jak właściciel lokalu płaci"))
        assertEquals(listOf(0), found("byl wlasciciel malego lokalu", "Był właściciel małego lokalu"))
        assertEquals(emptyList<Int>(), found("wlasciciel lokalu", "właściciel lasu, lokalu"))
        assertEquals(listOf(0), found("właściciel lokalu lub", "właściciel lokalu lub"))
    }

    @Test
    fun bothApostrophesAreAskedFor() {
        assertEquals(listOf(0, 6), found("don't", "don’t don't"))
        assertEquals(listOf(0, 6), found("don’t", "don’t don't"))
    }

    @Test
    fun matchesSideBySideAreAllFound() {
        fun found(typed: String, page: String) = query(typed).find { text -> FoldedText(page.codePoints().toArray()).find(text).map { Found(it.first, emptyList(), it.last + 1) } }.map { it.start }
        val rare = String(Character.toChars(0x20BB7)) + "野"
        assertEquals(listOf(0, 2, 4), found(rare, rare.repeat(3)))
        assertEquals(listOf(0, 1), found("fi", "ﬁﬁ"))
        assertEquals(listOf(0, 2), found("aa", "aaaaa"))
    }

    @Test
    fun aLongerOneNarrows() {
        assertTrue(query("Krzyw").narrows(query("krz")))
        assertTrue(query("don’t").narrows(query("don'")))
        assertFalse(query("krz").narrows(query("krzyw")))
        assertFalse(query("mała").narrows(query("mal")))
    }

    @Test
    fun matchesOfTwoPatternsDontShareLetters() {
        assertEquals(listOf(0, 4), found("ll", "lłl ll"))
    }

    @Test
    fun aSelectionIsShortened() {
        assertEquals("a b", SearchQuery.shortened(" a\nb "))
        assertEquals(100, SearchQuery.shortened("x".repeat(300)).length)
        assertEquals(99, SearchQuery.shortened("x".repeat(99) + "𠮷").length)
    }
}
