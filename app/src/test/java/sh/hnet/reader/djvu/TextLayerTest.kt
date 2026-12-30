package sh.hnet.reader.djvu

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.structure.ByteArraySource
import sh.hnet.reader.text.BROKEN
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.SearchQuery
import sh.hnet.reader.text.SelectableText
import sh.hnet.reader.text.copied
import sh.hnet.reader.text.extract

/** The file text.djvu is made by Temp/Reader/test-data/djvu/tekst.py with DjVuLibre's tools: pages of 1190 × 1684 pixels at 144 dpi, so two of them to a point. */
class TextLayerTest {
    private val broken = BROKEN.toChar()
    private val unitEnd = 0x1F.toChar()
    private val softHyphen = 0xAD.toChar()
    private val file = DjvuFile.read(ByteArraySource(checkNotNull(javaClass.getResourceAsStream("/djvu/text.djvu")).use { it.readBytes() }))

    private fun layer(page: Int) = checkNotNull(TextLayer.read(file, page))

    private fun TextLayer.places() = words.map { it.text to it.box }

    /** The text and zones of a page as they stand in a file, not packed. */
    private fun text(text: String, vararg zones: List<Int>) = chunk("TXTa", ByteArrayOutputStream().apply {
        val bytes = text.toByteArray()
        fun number(value: Int, count: Int) = (count - 1 downTo 0).forEach { write(value shr 8 * it) }
        number(bytes.size, 3)
        write(bytes)
        write(1)
        for ((kind, left, down, width, height, from, length, children) in zones.map { it + List(8 - it.size) { 0 } }) {
            write(kind)
            for (value in listOf(left, down, width, height, from)) number(value + 0x8000, 2)
            number(length, 3)
            number(children, 3)
        }
    }.toByteArray())

    private operator fun <T> List<T>.component6() = this[5]
    private operator fun <T> List<T>.component7() = this[6]
    private operator fun <T> List<T>.component8() = this[7]

    @Test
    fun wordsStandWhereTheFileSays() {
        val layer = layer(0)
        assertEquals(595 to 842, layer.width to layer.height)
        assertEquals(listOf("Czarna" to Box(50, 42, 150, 62), "kawa" to Box(160, 42, 240, 62), "niespo$broken" to Box(250, 42, 350, 62), "dzianie" to Box(50, 72, 130, 92), "ﬁlmy" to Box(150, 72, 220, 92)), layer.places())
        assertEquals(listOf(0, 0, 0, 1, 1), layer.words.map { it.line })
        assertEquals(listOf(Box(50, 42, 350, 62), Box(50, 72, 220, 92)), layer.lines)
        // Letters with places of their own, and others that are taken for equally wide
        assertEquals(listOf(150, 170, 180, 210), layer.letters(layer.words[4].from, 4).map { it?.left })
        assertEquals(listOf(160, 180, 200, 220), layer.letters(layer.words[1].from, 4).map { it?.left })
    }

    @Test
    fun aTurnedPageHasItsTextTurnedToo() {
        val layer = layer(1)
        assertEquals(842 to 595, layer.width to layer.height)
        assertEquals(listOf("obok" to Box(100, 50, 150, 70), "siebie" to Box(170, 50, 300, 70)), layer.places())
    }

    @Test
    fun whatIsNotDividedIsDividedEvenly() {
        assertEquals(listOf("raz" to Box(100, 122, 160, 142), "dwa" to Box(180, 122, 240, 142), "ab" to Box(260, 122, 300, 142), "Trzy" to Box(100, 172, 300, 192)), layer(2).places())
        val whole = layer(3)
        assertEquals(listOf("Pierwszy", "wiersz", "Drugi"), whole.words.map { it.text })
        assertEquals(listOf(Box(0, 0, 595, 421), Box(0, 421, 595, 842)), whole.lines)
    }

    @Test
    fun theTextIsFoundAndCopiedAsThatOfAPdf() {
        val layer = layer(0)
        fun found(text: String) = checkNotNull(SearchQuery.of(text)).find(layer::find)
        assertEquals(listOf(Box(50, 42, 150, 62)), found("czarna").single().boxes)
        // Over a line's end, within a word and between two
        val phrase = found("kawa niespodzianie").single()
        assertEquals(listOf(Box(160, 42, 350, 62), Box(50, 72, 130, 92)), phrase.boxes)
        assertEquals(7, phrase.start)
        assertEquals(listOf(Box(150, 72, 220, 92)), found("filmy").single().boxes)
        assertEquals(0, found("herbata").size)
        val extract = extract(phrase.start, phrase.end, checkNotNull(SearchQuery.of("kawa niespodzianie")), layer::text)
        assertEquals("Czarna kawa niespodzianie ﬁlmy", extract.text)
        assertEquals("kawa niespodzianie", extract.text.substring(extract.start, extract.end))
        val text = SelectableText(layer.words)
        assertEquals("Czarna kawa niespodzianie ﬁlmy", text.copied(checkNotNull(text.whole)))
    }

    /** What the list of results marks when [query] is looked for on a page with one line of [text]. */
    private fun marked(text: String, query: String): String {
        val layer = checkNotNull(TextLayer.read(page(text(text)), 0))
        val searched = checkNotNull(SearchQuery.of(query))
        val found = searched.find(layer::find).single()
        return extract(found.start, found.end, searched, layer::text).let { it.text.substring(it.start, it.end) }
    }

    @Test
    fun theListOfResultsMarksTheLettersFound() {
        assertEquals("ﬁlmy", marked("stare ﬁlmy tu", "filmy"))
        assertEquals("oﬃce", marked("the oﬃce ﬁle", "office"))
        assertEquals("so${softHyphen}cial", marked("a so${softHyphen}cial b", "social"))
        // The end of a line is no space there
        assertEquals("京都庁", marked("東京都\n庁舎", "京都庁"))
    }

    @Test
    fun wordsReadFromTheRightAreDividedFromTheRight() {
        val layer = checkNotNull(TextLayer.read(page(text("שלום", listOf(1, 0, 0, 100, 60, 0, 8, 1), listOf(6, 0, 0, 80, 20, 0, 8))), 0))
        val whole = layer.words.single().box
        val first = layer.find("של").single().boxes.single()
        assertEquals(whole.right to whole.left + whole.width / 2, first.right to first.left)
    }

    @Test
    fun wordsWithoutLinesAreAsLinesAsTheyStand() {
        // Two words side by side, and one below them
        val page = page(text("ab cd ef", listOf(1, 0, 0, 100, 60, 0, 8, 3), listOf(6, 10, 10, 20, 10, 0, 2), listOf(6, 5, 0, 20, 10, 1, 2), listOf(6, -45, -20, 20, 10, 1, 2)))
        val layer = checkNotNull(TextLayer.read(page, 0))
        assertEquals(listOf("ab" to 0, "cd" to 0, "ef" to 1), layer.words.map { it.text to it.line })
        assertEquals("ab cd\nef", layer.text(0, 100))
    }

    @Test
    fun whereThereAreNoSpacesEachLetterAsAWordIsStillOneText() {
        val page = page(text("日本語", listOf(1, 0, 0, 100, 60, 0, 9, 1), listOf(5, 10, 10, 60, 20, 0, 9, 3), listOf(6, 0, 0, 20, 20, 0, 3), listOf(6, 0, 0, 20, 20, 0, 3), listOf(6, 0, 0, 20, 20, 0, 3)))
        val layer = checkNotNull(TextLayer.read(page, 0))
        assertEquals("日本語", layer.text(0, 100))
        assertEquals(1, layer.find("本語").size)
        assertEquals("日本語", SelectableText(layer.words).items.single().word.text)
    }

    @Test
    fun aDateInJapaneseHasNoSpaces() {
        val words = listOf("2026", "年", "12", "月", "a")
        val line = words.joinToString("")
        val zones = words.mapIndexed { at, word -> listOf(6, if (at == 0) 0 else 2, 0, 10, 20, 0, word.toByteArray().size) }
        val page = page(text(line, listOf(1, 0, 0, 100, 60, 0, line.toByteArray().size, 1), listOf(5, 0, 10, 80, 20, 0, line.toByteArray().size, words.size), *zones.toTypedArray()))
        assertEquals("2026年12月 a", checkNotNull(TextLayer.read(page, 0)).text(0, 100))
    }

    @Test
    fun aWordWrittenDownThePageIsDividedFromTheTop() {
        val layer = checkNotNull(TextLayer.read(page(text("日本語版", listOf(1, 0, 0, 100, 60, 0, 12, 1), listOf(6, 0, 0, 10, 48, 0, 12))), 0))
        val whole = layer.words.single().box
        val half = layer.find("日本").single().boxes.single()
        assertEquals(Box(whole.left, whole.top, whole.right, whole.top + whole.height / 2), half)
    }

    @Test
    fun lettersWithoutWordsKeepTheSpacesOfTheText() {
        val page = page(text("ab cd", listOf(1, 0, 0, 100, 60, 0, 5, 1), listOf(5, 0, 0, 80, 20, 0, 5, 4), listOf(7, 0, 0, 10, 20, 0, 1), listOf(7, 0, 0, 10, 20, 0, 1), listOf(7, 5, 0, 10, 20, 1, 1), listOf(7, 0, 0, 10, 20, 0, 1)))
        assertEquals("ab cd", checkNotNull(TextLayer.read(page, 0)).text(0, 100))
    }

    @Test(timeout = 30_000)
    fun textsMadeToNeverEndAreRead() {
        // Accents without an end, in an order that has to be put right
        val accents = "e" + (String(Character.toChars(0x301)) + String(Character.toChars(0x316))).repeat(90_000)
        assertEquals(1, checkNotNull(TextLayer.read(page(text(accents)), 0)).words.size)
        // Letters far from each other in the text, there and back
        val count = 200_000
        val zones = Array(count) { listOf(7, 0, 0, 1, 1, if (it == 0) 0 else if (it % 2 == 1) 32_000 else -32_002, 1) }
        val far = page(text("a".repeat(32_100), listOf(1, 0, 0, 100, 60, 0, 32_100, 1), listOf(5, 0, 0, 100, 60, 0, 32_100, count), *zones))
        assertEquals(1, checkNotNull(TextLayer.read(far, 0)).words.size)
    }

    @Test
    fun aPageWithoutTextHasNone() {
        assertNull(TextLayer.read(page(), 0))
        assertNull(TextLayer.read(page(text("")), 0))
        assertNull(TextLayer.read(page(text(" \n$unitEnd ", listOf(1, 0, 0, 100, 60, 0, 4))), 0))
        assertNull(TextLayer.read(page(chunk("TXTa", ByteArray(0))), 0))
    }

    @Test
    fun damagedZonesLeaveWhatCanBeRead() {
        // Far more children than there are, a place outside of the page, a text longer than all there is
        val lying = page(text("one two", listOf(1, 0, 0, 100, 60, 0, 7, 0xFFFFFF), listOf(6, -500, 10, 20, 10, 0, 3), listOf(6, 600, 0, 20, 10, 1, 0xFFFFFF)))
        assertEquals(listOf("one", "two"), checkNotNull(TextLayer.read(lying, 0)).words.map { it.text })
        // Zones in zones without an end
        val deep = page(text("deep", *Array(50_000) { listOf(2, 0, 0, 100, 60, 0, 4, 1) }))
        assertEquals("deep", checkNotNull(TextLayer.read(deep, 0)).text(0, 100))
        // Zones that all claim the same text
        val greedy = page(text("a ".repeat(16_000), listOf(1, 0, 0, 100, 60, 0, 32_000, 200_000), *Array(200_000) { listOf(6, 0, 0, 1, 1, if (it == 0) 0 else -32_000, 32_000) }))
        val began = System.nanoTime()
        assertEquals(200_000, checkNotNull(TextLayer.read(greedy, 0)).words.size)
        assertTrue((System.nanoTime() - began) / 1_000_000_000 < 10)
        // A text without any zones
        assertEquals("a b", checkNotNull(TextLayer.read(page(text("a b")), 0)).text(0, 100))
    }
}
