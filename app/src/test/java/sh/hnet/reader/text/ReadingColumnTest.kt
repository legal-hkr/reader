package sh.hnet.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.text.ReadingColumn.Span

/** A page as the system tells about it: characters with boxes; what is on one line of the page is one line of the text, when it was written together. */
internal class FakePage {
    private class Character(val code: Char, val box: Box?)

    private val characters = ArrayList<Character>()
    var calls = 0

    /** Writes [text] at 5 units a letter, 9 high; a space takes [space]. */
    fun write(x: Int, y: Int, text: String, space: Int = 3, letter: Int = 5): FakePage {
        var at = x
        for (code in text) {
            if (code == ' ') {
                characters += Character(' ', null)
                at += space
            } else {
                characters += Character(code, Box(at, y, at + letter, y + 9))
                at += letter
            }
        }
        return this
    }

    fun put(code: Int, box: Box?): FakePage = apply { characters += Character(code.toChar(), box) }

    fun space(): FakePage = apply { characters += Character(' ', null) }

    fun line(): FakePage = apply {
        characters += Character('\r', null)
        characters += Character('\n', null)
    }

    /** The hyphen of a word broken at the line's end: one character, which ends the line too. */
    fun broken(x: Int, y: Int): FakePage = apply { characters += Character(BROKEN, Box(x, y, x + 5, y + 9)) }

    private fun isPrinted(character: Character) = character.code != ' ' && character.code != '\r' && character.code != '\n'

    /** As the system does it: both ends moved to the printed text, no answer when nothing in it has a box, the indexes not told. */
    fun select(start: Int, stop: Int): Selected? {
        calls++
        val first = characters.indexOfFirst(::isPrinted).takeIf { it >= 0 } ?: characters.size
        val last = characters.indexOfLast(::isPrinted) + 1
        val from = start.coerceAtLeast(first).coerceAtMost(maxOf(first, last))
        val end = stop.coerceAtLeast(first).coerceAtMost(maxOf(first, last))
        val boxes = ArrayList<Box>()
        var box: Box? = null
        for (character in characters.subList(from, end)) {
            character.box?.let { box = box?.union(it) ?: it }
            if (character.code == '\n' || character.code == BROKEN) {
                box?.let { boxes += it }
                box = null
            }
        }
        box?.let { boxes += it }
        if (boxes.isEmpty()) return null
        return Selected(characters.subList(from, end).joinToString("") { if (it.code == BROKEN) "-\r\n" else it.code.toString() }, boxes)
    }

    fun words() = readWords(::select).last()!!

    private companion object {
        val BROKEN = 2.toChar()
    }
}

class ReadingColumnTest {
    private val full = "words of a line that goes to its end"
    private val fullWidth = full.count { it != ' ' } * 5 + full.count { it == ' ' } * 3
    private val right = 60 + fullWidth + 20

    /** Two columns of 20 lines, [together] in rows or one after the other. */
    private fun twoColumns(together: Boolean): FakePage {
        val page = FakePage().write(60, 40, "A title over both of the columns of the page here now", letter = 7).line()
        val last = "its end"
        fun text(row: Int) = if (row % 7 == 6) last else full
        if (together) {
            for (row in 0 until 20) page.write(60, 80 + 12 * row, text(row)).space().write(right, 80 + 12 * row, text(row + 3)).line()
        } else {
            for (row in 0 until 20) page.write(60, 80 + 12 * row, text(row)).line()
            for (row in 0 until 20) page.write(right, 80 + 12 * row, text(row + 3)).line()
        }
        return page
    }

    @Test
    fun wordsHaveTheirPlacesAndLines() {
        val words = FakePage().write(10, 10, "one two").line().write(10, 22, "three").words()
        assertEquals(listOf(Word(Box(10, 10, 25, 19), 3, 0, 0, "one"), Word(Box(28, 10, 43, 19), 3, 0, 4, "two"), Word(Box(10, 22, 35, 31), 5, 1, 9, "three")), words)
        assertTrue(FakePage().words().isEmpty())
    }

    @Test
    fun wordsAreFoundWithBlanksAroundTheText() {
        for (before in listOf(0, 1, 7, 70, 200)) for (after in listOf(0, 3, 300)) {
            val page = FakePage()
            repeat(before) { page.space() }
            page.write(10, 10, "one two").line().write(10, 22, "three")
            repeat(after) { page.space() }
            assertEquals("$before $after", listOf(3, 3, 5), page.words().map { it.letters })
            assertEquals("$before $after", listOf(0, 0, 1), page.words().map { it.line })
        }
    }

    /** One character of the page is three of the text there. */
    @Test
    fun wordsBrokenAtTheLinesEnds() {
        val page = FakePage()
        for (row in 0 until 40) page.write(60, 80 + 12 * row, full).space().write(60 + fullWidth + 3, 80 + 12 * row, "bro").broken(60 + fullWidth + 18, 80 + 12 * row)
        val words = page.words()
        // A word may come in two parts, none is lost
        assertEquals(40 * (full.count { it != ' ' } + 4), words.sumOf { it.letters })
        assertEquals((0 until 40).toList(), words.map { it.line }.distinct())
        assertTrue("${page.calls}", page.calls < 40 * 10 * 1.4)
        assertEquals(Span(60, 60 + fullWidth + 23), ReadingColumn.at(words, 100, 200))
        // The page's very last character
        assertEquals(2, FakePage().write(10, 10, "one bro").broken(43, 10).words().size)
    }

    @Test
    fun theColumnUnderTheFingerHoweverTheFileHoldsIt() {
        for (together in listOf(true, false)) {
            val words = twoColumns(together).words()
            assertEquals(Span(60, 60 + fullWidth), ReadingColumn.at(words, 100, 200))
            assertEquals(Span(right, right + fullWidth), ReadingColumn.at(words, right + 50, 200))
            // The short last line of a paragraph, and the empty place after it
            assertEquals(Span(60, 60 + fullWidth), ReadingColumn.at(words, 70, 80 + 12 * 6 + 4))
            assertEquals(Span(60, 60 + fullWidth), ReadingColumn.at(words, 60 + fullWidth - 20, 80 + 12 * 6 + 4))
        }
    }

    @Test
    fun aTitleOverBothColumnsIsItself() {
        for (together in listOf(true, false)) {
            val span = ReadingColumn.at(twoColumns(together).words(), 200, 45)!!
            assertEquals(60, span.left)
            assertTrue(span.right > right)
        }
    }

    @Test
    fun oneColumnWithAListIsTheWholeText() {
        val page = FakePage()
        for (row in 0 until 5) page.write(60, 80 + 12 * row, "$full $full").line()
        for (row in 5 until 9) page.write(70, 80 + 12 * row, "•").space().write(90, 80 + 12 * row, full).line()
        page.write(200, 400, "5").line()
        val whole = Span(60, 60 + 2 * fullWidth + 3)
        assertEquals(whole, ReadingColumn.at(page.words(), 100, 100))
        assertEquals(whole, ReadingColumn.at(page.words(), 150, 80 + 12 * 7))
    }

    /** A row of dashes or underscores has nearly no height, and so lies under itself. */
    @Test(timeout = 10_000)
    fun aFlatLineIsTakenOnce() {
        for (height in 0..1) for (at in listOf(140, 141)) {
            val lines = (0 until 9).filter { it != 5 }.mapIndexed { line, row -> Word(Box(60, 80 + 12 * row, 260, 89 + 12 * row), 40, line) }
            val words = lines + Word(Box(60, at, 270, at + height), 40, 8)
            for (y in listOf(82, 141, 180)) assertEquals("$height $at $y", 60, ReadingColumn.at(words, 100, y)!!.left)
        }
    }

    @Test
    fun aWideGapInJustifiedTextIsNoColumn() {
        val page = FakePage()
        for (row in 0 until 9) {
            // One gap of 12, in another place in each line
            val words = full.split(' ')
            var x = 60
            words.forEachIndexed { i, word ->
                page.write(x, 80 + 12 * row, word).space()
                x += word.length * 5 + if (i == row % 8) 12 else 3
            }
            page.line()
        }
        val span = ReadingColumn.at(page.words(), 70, 120)!!
        assertEquals(60, span.left)
        assertEquals(60 + fullWidth + 9, span.right)
    }

    @Test
    fun aFormAndATableAreTakenWhole() {
        val form = FakePage()
        listOf("Name" to "John Example", "Address" to "12 Linden Street, Wieliczka", "Phone" to "600 000 000", "Agreement number" to "U 2026 0418", "Date" to "18 December").forEachIndexed { row, (label, value) ->
            form.write(60, 80 + 20 * row, label).space().write(240, 80 + 20 * row, value).line()
        }
        val span = ReadingColumn.at(form.words(), 65, 84)!!
        assertEquals(60, span.left)
        assertTrue(span.right > 300)
        val table = FakePage()
        for (row in 0 until 8) table.write(60, 80 + 14 * row, "Setting number").space().write(240, 80 + 14 * row, "${row * 7}").space().write(300, 80 + 14 * row, "${row}5").line()
        assertEquals(Span(60, 310), ReadingColumn.at(table.words(), 70, 110))
    }

    @Test
    fun textAroundAPictureIsAsWideAsTheWholeText() {
        val page = FakePage()
        for (row in 0 until 4) page.write(60, 80 + 12 * row, "$full $full").line()
        for (row in 4 until 12) page.write(60, 80 + 12 * row, full).line()
        for (row in 12 until 16) page.write(60, 80 + 12 * row, "$full $full").line()
        assertEquals(Span(60, 60 + 2 * fullWidth + 3), ReadingColumn.at(page.words(), 100, 80 + 12 * 8))
    }

    @Test
    fun nothingFarFromText() {
        assertNull(ReadingColumn.at(twoColumns(true).words(), 100, 600))
        assertNull(ReadingColumn.at(emptyList(), 100, 600))
        assertNotNull(ReadingColumn.at(twoColumns(true).words(), 100, 70))
    }

    @Test
    fun aPageWithoutPlainIndexesIsReadInPieces() {
        // The system leaves characters out of its text: counted by indexes they are still there
        val page = FakePage().write(10, 10, "one two three")
        val words = readWords { from, until -> page.select(from, until)?.let { Selected(it.text.replace("w", ""), it.boxes) } }.last()!!
        assertEquals(10, words.minOf { it.box.left })
        assertEquals(words.maxOf { it.box.right }, page.words().maxOf { it.box.right })
    }
}
