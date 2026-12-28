package sh.hnet.reader.text

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectableTextTest {
    private fun page(vararg lines: String, x: Int = 50): FakePage = FakePage().apply { lines.forEachIndexed { at, text -> write(x, 100 + 14 * at, text).line() } }

    private fun FakePage.text() = SelectableText(words())

    private fun SelectableText.read(passage: Passage) = items.flatMap { letters(it.word) }.subList(passage.start, passage.end).joinToString("")

    private fun SelectableText.wordAt(text: String) = items.indexOfFirst { it.word.text == text }.also { assertTrue(text, it >= 0) }

    private fun SelectableText.copied(from: String, until: String) = copied(Passage(items[wordAt(from)].start, items[wordAt(until)].end))

    @Test
    fun theOrderIsAlwaysThatOfTheFile() {
        // Two columns held row by row: read as they are, right across, in every part of the page
        val page = FakePage()
        for (row in 0 until 8) page.write(50, 100 + 14 * row, "left words of line $row").space().write(300, 100 + 14 * row, "right words of line $row").line()
        val text = page.text()
        assertTrue(text.items.zipWithNext().all { (one, next) -> one.word.from < next.word.from && one.end == next.start })
    }

    @Test
    fun aPressTakesTheWordWithoutTheSignsAroundIt() {
        val text = page("He said „something”, and went").text()
        val item = text.pressed(105, 104)!!
        assertEquals("something", text.read(text.word(item)))
        assertEquals(item, text.pressed(105, 112))
        // Beside the text and far under it nothing is meant
        assertNull(text.pressed(400, 104))
        assertNull(text.pressed(105, 150))
        // Signs alone are taken as they are
        val signs = page("one … two").text()
        assertEquals("…", signs.read(signs.word(signs.wordAt("…"))))
    }

    @Test
    fun aDividedWordIsOne() {
        val text = FakePage().write(50, 100, "the word is divi").broken(150, 100).write(50, 114, "ded here, in the middle").line().text()
        val whole = Passage(text.items[3].start, text.items[4].end)
        assertEquals(whole, text.word(3))
        assertEquals(whole, text.word(4))
        assertEquals("divided", text.copied(text.word(4)))
        assertEquals("the word is divided here,", text.copied("the", "here,"))
    }

    @Test
    fun besideAShortLineThatLineIsMeant() {
        val text = page("a long line that goes on and on", "short", "a long line that goes on again").text()
        assertEquals("short", text.items[text.nearest(180, 118)!!].word.text)
        assertEquals("again", text.items[text.nearest(500, 400)!!].word.text)
        assertEquals("a", text.items[text.nearest(0, 0)!!].word.text)
    }

    @Test
    fun marksAreAsHighAsTheLineAndCellsStayApart() {
        val text = page("some words in a line").text()
        val middle = Passage(text.items[1].start + 1, text.items[2].end)
        assertEquals(listOf(Box(78, 100, 111, 109)), text.boxes(middle) { null })
        // With the exact places of the letters
        assertEquals(listOf(Box(76, 100, 111, 109)), text.boxes(middle) { if (it == 1) intArrayOf(73, 76, 81, 88, 93, 98) else null })
        val cells = FakePage().write(50, 100, "Name").space().write(200, 100, "John").line().text()
        assertEquals(2, cells.boxes(cells.whole!!) { null }.size)
        assertEquals(Edge(200, 100, 109), cells.edge(4, isEnd = false) { null })
        assertEquals(Edge(70, 100, 109), cells.edge(4, isEnd = true) { null })
    }

    @Test
    fun lettersAreFoundByTheirEdges() {
        val text = page("mill").text()
        assertEquals(2, text.letterAt(0, 61, null))
        assertEquals(1, text.letterAt(0, 61, intArrayOf(50, 60, 63, 66, 69)))
        assertArrayEquals(intArrayOf(50, 60, 65, 70), letterEdges(listOf(Box(50, 0, 59, 9), Box(61, 0, 65, 9), Box(65, 0, 70, 9))))
        // One without a box, and one that leans over the next
        assertArrayEquals(intArrayOf(50, 59, 62, 70), letterEdges(listOf(Box(50, 0, 59, 9), null, Box(62, 0, 70, 9))))
        assertArrayEquals(intArrayOf(50, 58, 58, 60), letterEdges(listOf(Box(50, 0, 60, 9), Box(56, 0, 57, 9), Box(55, 0, 60, 9))))
        assertNull(letterEdges(listOf(null, Box(0, 0, 5, 9))))
        assertNull(letterEdges(emptyList()))
    }

    @Test
    fun aLongPressGoesOnByWholeWords() {
        val text = page("one two three four five").text()
        val drag = PassageDrag.ofWord(text, 2)
        assertEquals("three", text.read(drag.passage))
        drag.moveTo(3, text.items[3].start + 1)
        assertEquals("threefour", text.read(drag.passage))
        assertTrue(drag.movesEnd)
        // Back over the first word, which always stays
        drag.moveTo(1, text.items[1].end)
        assertEquals("twothree", text.read(drag.passage))
        assertFalse(drag.movesEnd)
        drag.moveTo(2, text.items[2].start)
        assertEquals("three", text.read(drag.passage))
    }

    @Test
    fun aHandleGoesOutByWordsAndBackByLetters() {
        val text = page("one two three four five").text()
        val drag = PassageDrag.ofHandle(text, text.word(1), isEnd = true)
        drag.moveTo(2, text.items[2].start + 2)
        assertEquals("twothree", text.read(drag.passage))
        // Only the place is known better now: the word stays whole
        drag.settle(2, text.items[2].start + 1)
        assertEquals("twothree", text.read(drag.passage))
        drag.moveTo(2, text.items[2].start + 1)
        assertEquals("twothree", text.read(drag.passage))
        drag.moveTo(2, text.items[2].start)
        assertEquals("two", text.read(drag.passage))
        drag.moveTo(1, text.items[1].start + 1)
        assertEquals("t", text.read(drag.passage))
        // Never nothing
        drag.moveTo(1, text.items[1].start)
        assertEquals("t", text.read(drag.passage))
        // Past the other end: that one stands, and this one is the beginning now
        drag.moveTo(0, 1)
        assertEquals("one", text.read(drag.passage))
        assertFalse(drag.movesEnd)
    }

    @Test
    fun linesOfAParagraphAreOne() {
        val text = page(
            "A paragraph goes on from one line to the",
            "next, and it ends in the middle.",
            "The one after it begins at the margin again",
            "and it ends in the middle.",
        ).text()
        assertEquals("A paragraph goes on from one line to the next, and it ends in the middle.\nThe one after it begins at the margin again and it ends in the middle.", text.copied(text.whole!!))
    }

    @Test
    fun anIndentBeginsAParagraph() {
        // Justified lines from 50 to 327, the first ones of a paragraph from 70. The second paragraph ends at the very end of a line
        val page = FakePage()
        var y = 100
        fun line(x: Int, words: Int, space: Int, first: String) {
            page.write(x, y, (listOf(first) + List(words - 1) { "words" }).joinToString(" "), space).line()
            y += 14
        }
        for (end in listOf(2, 0, 3)) {
            line(70, words = 9, space = 4, first = "First")
            line(50, words = 10, space = 3, first = "after")
            if (end > 0) line(50, words = end, space = 3, first = "after")
        }
        val text = page.text()
        assertEquals(listOf("First", "First", "First"), text.copied(text.whole!!).lines().map { it.substringBefore(' ') })
    }

    @Test
    fun itemsOfAListAreLines() {
        val text = page(
            "The list has these items in it, all of them",
            "1) the first one, which is long and goes on",
            "to the second line,",
            "2) the second one, which is as long as that",
            "a) and one within it, just as long as it is",
        ).text()
        assertEquals(3, text.copied(text.whole!!).count { it == '\n' })
        assertTrue("goes on to the second line," in text.copied(text.whole!!))
    }

    @Test
    fun hyphensOfTheirOwnStay() {
        val text = FakePage().write(50, 100, "near Bielsko").broken(110, 100).write(50, 114, "Biała and elsewhere").line().text()
        assertEquals("near Bielsko-Biała and elsewhere", text.copied(text.whole!!))
    }

    @Test
    fun rowsOfATableAreLines() {
        val page = FakePage()
        for ((row, cells) in listOf("Name" to "John", "Address" to "Lime 12", "Phone" to "600", "Number" to "U/26").withIndex()) page.write(50, 100 + 20 * row, cells.first).space().write(200, 100 + 20 * row, cells.second).line()
        val text = page.text()
        assertEquals("Name John\nAddress Lime 12\nPhone 600\nNumber U/26", text.copied(text.whole!!))
    }

    @Test
    fun aPageWithoutTextHasNothing() {
        val text = SelectableText(emptyList())
        assertNull(text.whole)
        assertNull(text.pressed(0, 0))
        assertNull(text.nearest(0, 0))
    }

    @Test
    fun wordsOfATurnedLineAreMarkedAlone() {
        val page = page("some words in a line")
        // Up the page's edge: every word higher than wide
        for ((at, word) in listOf("copied", "from", "archive").withIndex()) {
            for ((letter, code) in word.withIndex()) page.put(code.code, Box(10, 400 - 50 * at - 5 * letter, 19, 405 - 50 * at - 5 * letter))
            page.space()
        }
        val text = page.line().text()
        val word = text.wordAt("from")
        assertTrue(text.items[word].row.isTurned)
        assertFalse(text.items[0].row.isTurned)
        val passage = text.word(word)
        assertEquals("from", text.read(passage))
        val box = text.items[word].word.box
        assertEquals(listOf(box), text.boxes(passage) { null })
        assertEquals(Edge(box.right, box.top, box.bottom), text.edge(passage.end, isEnd = true) { null })
        // Either handle takes whole words, out and back again
        val start = PassageDrag.ofHandle(text, passage, isEnd = false)
        start.moveTo(word, text.letterAt(word, 12, null))
        assertEquals("from", text.read(start.passage))
        start.moveTo(word - 1, text.letterAt(word - 1, 12, null))
        assertEquals("copiedfrom", text.read(start.passage))
        val end = PassageDrag.ofHandle(text, passage, isEnd = true)
        end.moveTo(word + 1, text.letterAt(word + 1, 12, null))
        assertEquals("fromarchive", text.read(end.passage))
        end.moveTo(word, text.letterAt(word, 12, null))
        assertEquals("from", text.read(end.passage))
    }

    @Test
    fun aLetterThatStandsForSeveralKeepsItsWordWhole() {
        // "ffi" is one letter of the page
        val page = FakePage().write(10, 10, "the o~ce is open")
        val text = SelectableText(readWords { from, until -> page.select(from, until)?.let { Selected(it.text.replace("~", "ffi"), it.boxes) } }.last()!!)
        val item = text.wordAt("office")
        assertEquals(4, text.items[item].word.letters)
        assertEquals("office", text.read(text.word(item)))
        assertEquals("the office is open", text.copied(text.whole!!))
        // Without its first letter
        assertEquals("ffice", text.copied(text.word(item).run { copy(start = start + 1) }))
    }

    @Test
    fun aLetterLeftOutDoesNotDivideItsWord() {
        val page = FakePage().write(10, 10, "one two three")
        val text = SelectableText(readWords { from, until -> page.select(from, until)?.let { if (it.text == "w") null else Selected(it.text.replace("w", ""), it.boxes) } }.last()!!)
        assertEquals(listOf("one", "to", "three"), text.items.map { it.word.text })
        assertEquals("to", text.read(text.word(1)))
        assertEquals("one to three", text.copied(text.whole!!))
    }

    @Test
    fun aVeryDensePageIsTakenByLines() {
        val page = FakePage()
        // More words than are read one by one. The first row ends with a hyphen of its own, the second one with a broken word
        page.write(50, 100, "an empty value -").line().write(50, 114, "and a word that is divi").broken(200, 114).write(50, 128, "ded here").line()
        for (row in 3 until 1100) page.write(50, 100 + 14 * row, "${row}a 4 5 6 7 8").line()
        val words = page.words()
        assertEquals(1100, words.size)
        assertEquals("an empty value -", words[0].text)
        assertFalse(words[0].isBroken)
        assertTrue(words[1].isBroken)
        // The indexes are those of the page: each line is what the system has there
        for (word in listOf(words[1], words[2], words[3], words.last())) assertEquals(word.text.trimEnd(2.toChar()), page.select(word.from, word.from + word.letters)!!.text.removeSuffix("-\r\n"))
        val text = SelectableText(words.subList(0, 40))
        assertTrue("divided here\n3a 4 5 6 7 8\n4a 4 5" in text.copied(text.whole!!))
    }

    @Test
    fun lettersMayGoToTheLeft() {
        val edges = letterEdges(listOf(Box(90, 0, 100, 9), Box(80, 0, 90, 9), Box(70, 0, 80, 9)))!!
        assertArrayEquals(intArrayOf(100, 90, 80, 70), edges)
        val text = page("abc", x = 70).text()
        assertEquals(1, text.letterAt(0, 91, edges))
        assertEquals(listOf(Box(80, 100, 100, 109)), text.boxes(Passage(0, 2)) { edges })
    }

    @Test
    fun aWordDividedAtThePagesEndStandsAlone() {
        // After it the file goes on with the number of the page, or with a footnote
        for (after in listOf("12", "a footnote")) {
            val text = page("a line of the text as long as others", "a line of the text as long as others").write(50, 128, "the last word is divi").broken(155, 128).write(150, 700, after).line().text()
            val divided = text.items.indexOfFirst { it.word.isBroken }
            assertFalse(text.goesOn(divided))
            assertEquals("divi", text.copied(text.word(divided)))
            assertTrue("is divi-\n" + after in text.copied(text.whole!!))
        }
    }

    @Test
    fun linesOfJapaneseHaveNoSpaceBetweenThem() {
        val text = page("文章を読むときの行は続くのである", "そして次の行に続く").text()
        assertEquals("文章を読むときの行は続くのであるそして次の行に続く", text.copied(text.whole!!))
    }
}
