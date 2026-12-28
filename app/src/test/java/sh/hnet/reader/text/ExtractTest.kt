package sh.hnet.reader.text

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtractTest {
    private fun show(extract: Extract) = extract.text.replaceRange(extract.start, extract.end, "[" + extract.text.substring(extract.start, extract.end) + "]")

    @Test
    fun theMatchStandsAmongWholeWords() {
        assertEquals("…nachylenie i całą [krzywą] w górę o…", show(Extract.of("ostaw nachylenie i\r\ncałą ", true, "krzywą w górę o jed", true, "krzywa")))
        assertEquals("[Krzywa] grzewcza", show(Extract.of("", false, "Krzywa grzewcza\r\n", false, "krzywa")))
        // Within a word
        assertEquals("prze[krzyw]ienie", show(Extract.of("prze", false, "krzywienie", false, "krzyw")))
    }

    @Test
    fun aBrokenWordIsPutTogether() {
        assertEquals("a [krzywa] b", show(Extract.of("a ", false, "krzy-\r\nwa b", false, "krzywa")))
        assertEquals("nad[krzywa]", show(Extract.of("nad-\r\n", false, "krzywa", false, "krzywa")))
        assertEquals("[krzy]wa b", show(Extract.of("", false, "krzy-\r\nwa b", false, "krzy")))
        assertEquals("[Nowak-Kowalska] b", show(Extract.of("", false, "Nowak-\r\nKowalska b", false, "nowak-kowalska")))
        assertEquals("[PN-80] b", show(Extract.of("", false, "PN-\r\n80 b", false, "pn80")))
    }

    @Test
    fun aLinesEndIsASpace() {
        assertEquals("[ciepła woda] b", show(Extract.of("", false, "ciepła  \r\nwoda b", false, "ciepla woda")))
    }

    @Test
    fun aScriptWithoutSpacesIsCutAnywhere() {
        assertEquals("…文章を[読む]ときの…", show(Extract.of("文章を", true, "読むときの", true, "読む")))
    }

    @Test
    fun aTextShorterThanTheQueryIsTakenWhole() = assertEquals("[ab]", show(Extract.of("", false, "ab", false, "abc")))
}
