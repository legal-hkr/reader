package sh.hnet.reader.annotations

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.ByteArraySource
import sh.hnet.reader.structure.PageAnnotation
import sh.hnet.reader.structure.PageDrawing
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.structure.PageMark
import sh.hnet.reader.structure.PageText
import sh.hnet.reader.structure.PdfArray
import sh.hnet.reader.structure.PdfDictionary
import sh.hnet.reader.structure.PdfEditor
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfNumber
import sh.hnet.reader.structure.PdfStructure
import sh.hnet.reader.structure.everything
import sh.hnet.reader.structure.highlights

/** On the files of [sh.hnet.reader.structure.PdfEditorTest]: on the first page a highlight with "secret" texts and a green one with a "kept" note. */
class AnnotatedDocumentTest {
    private val annotated = listOf("annotated", "annotated-streams", "annotated-rc4", "annotated-aes-128", "annotated-aes-256")
    private val lines = listOf(PageBox(0.1, 0.3, 0.8, 0.32), PageBox(0.1, 0.33, 0.4, 0.35))
    private val red = 0xE53935

    /** As it stands in the look of a highlight. */
    private val redInFile = "0.898 0.2235 0.2078"

    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/structure/$name.pdf")).use { it.readBytes() }

    private fun written(file: ByteArray, edits: Edits, draw: (TextBox) -> ByteArray = { drawnText(it.text) }): Pair<ByteArray, Long> {
        val out = ByteArrayOutputStream()
        val keeps = writeAnnotated(ByteArraySource(file), "u", edits, out, { text, _, _ -> draw(text) }) { ByteArraySource(out.toByteArray()) }
        return out.toByteArray() to keeps
    }

    private fun highlights(file: ByteArray, page: Int): List<PageHighlight> = PdfGuide(PdfStructure.read(ByteArraySource(file), "u")!!).highlights(page)

    private fun PageHighlight.key(page: Int) = AnnotationKey(page, place)

    @Test
    fun newOnesStandAfterTheFile() {
        for (name in annotated) {
            val before = bytes(name)
            val (after, keeps) = written(before, Edits().adding(0, lines, red).adding(1, lines, 0xA5E88A))
            assertEquals(name, before.size.toLong(), keeps)
            assertArrayEquals(name, before, after.copyOf(before.size))
            assertEquals(name, red, highlights(after, 0).last().color)
            assertEquals(name, 2, highlights(after, 0).last().lines.size)
            assertEquals(name, listOf(0xA5E88A), highlights(after, 1).map { it.color })
        }
    }

    @Test
    fun ownOnesChangeAndGoWithoutATrace() {
        for (name in annotated) {
            val before = bytes(name)
            val (once, _) = written(before, Edits().adding(0, lines, red).adding(1, lines, 0xA5E88A))
            assertTrue(name, redInFile in everything(once))
            val mine = highlights(once, 0).last()
            // Another color: the file before stays as it was, and nothing tells the old one
            val (changed, keeps) = written(once, Edits().changing(Highlight(mine.key(0), mine.lines, 0x94D2FF)))
            assertEquals(name, before.size.toLong(), keeps)
            assertArrayEquals(name, before, changed.copyOf(before.size))
            assertFalse(name, redInFile in everything(changed))
            assertEquals(name, 0x94D2FF, highlights(changed, 0).last().color)
            assertEquals(name, 1, highlights(changed, 1).size)
            // Both removed: the very file it was
            val (none, kept) = written(once, Edits().removing(mine.key(0)).removing(highlights(once, 1).single().key(1)))
            assertArrayEquals(name, before, none)
            assertEquals(name, before.size.toLong(), kept)
        }
    }

    /** This app's stand after all others: however many there are, they have to be found again, or nothing could be saved. */
    @Test
    fun onAPageWithThousandsOfOthers() {
        val others = "<< /Subtype /Link /Rect [0 0 9 9] >> ".repeat(6_000) + "<< /Subtype /Highlight /Rect [0 0 9 9] /QuadPoints 4 0 R >> ".repeat(60)
        val quads = "0 9 9 9 0 0 9 0 ".repeat(10_000)
        val objects = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] /Annots [$others] >>", "[$quads]")
        val text = StringBuilder("%PDF-1.4\n")
        val places = objects.mapIndexed { i, body -> text.length.also { text.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val table = text.length
        text.append("xref\n0 5\n0000000000 65535 f \n")
        for (place in places) text.append(place.toString().padStart(10, '0')).append(" 00000 n \n")
        val file = text.append("trailer\n<< /Root 1 0 R /Size 5 >>\nstartxref\n$table\n%%EOF\n").toString().toByteArray()
        val (once, _) = written(file, Edits().adding(0, lines, red))
        assertEquals(red, highlights(once, 0).last().color)
        assertEquals(1, ownAnnotations(PdfStructure.read(ByteArraySource(once))!!).size)
    }

    @Test
    fun allOwnOnesGoAtOnceAndLeaveTheFileAsItWas() {
        fun own(file: ByteArray) = ownAnnotations(PdfStructure.read(ByteArraySource(file), "u")!!)
        for (name in annotated + listOf("kinds", "kinds-aes-256")) {
            val before = bytes(name)
            assertEquals(name, emptySet<AnnotationKey>(), own(before))
            val drawing = Drawing(AnnotationKey(1, number = 9), listOf(listOf(InkPoint(0.2, 0.2), InkPoint(0.4, 0.3))), red, 2.0)
            val (once, _) = written(before, Edits().adding(0, lines, red).adding(1, lines, 0xA5E88A).changing(drawing))
            assertEquals(name, 3, own(once).size)
            // One more that isn't saved yet, and one of the file in another color
            val changed = Edits().adding(0, lines, red).changing(Highlight(own(once).first { it.page == 0 }, lines, 0x94D2FF))
            val (none, _) = written(once, changed.clearing(own(once)))
            assertArrayEquals(name, before, none)
        }
        // What was removed doesn't come back with it
        val removed = Edits().removing(AnnotationKey(0, place = 0)).adding(0, lines, red).clearing(emptySet())
        assertEquals(setOf(AnnotationKey(0, place = 0)), removed.removed)
        assertTrue(removed.changed.isEmpty())
    }

    @Test
    fun thoseOfOthersGoWithoutATraceAndTheOwnStay() {
        for (name in annotated) {
            val (once, _) = written(bytes(name), Edits().adding(0, lines, red).adding(2, lines, 0xA5E88A))
            val (after, keeps) = written(once, Edits().removing(AnnotationKey(0, place = 0)).adding(1, lines, 0xFFADCF))
            assertEquals(name, 0, keeps)
            assertFalse(name, "secret" in everything(after))
            assertTrue(name, "kept note" in everything(after))
            assertEquals(name, listOf(0x00CC00, red), highlights(after, 0).map { it.color })
            assertEquals(name, listOf(0xFFADCF), highlights(after, 1).map { it.color })
            assertEquals(name, listOf(0xA5E88A), highlights(after, 2).map { it.color })
            // The own ones are a part of their own again
            val (none, kept) = written(after, listOf(0 to 1, 1 to 0, 2 to 0).fold(Edits()) { edits, (page, place) -> edits.removing(AnnotationKey(page, place)) })
            assertTrue(name, kept in 1..<after.size)
            assertFalse(name, redInFile in everything(none))
        }
    }

    @Test
    fun oneOfAnotherProgramChangesItsColor() {
        for (name in annotated) {
            val green = highlights(bytes(name), 0)[1]
            val (after, _) = written(bytes(name), Edits().changing(Highlight(green.key(0), green.lines, red)).removing(AnnotationKey(0, place = 0)))
            assertEquals(name, listOf(red), highlights(after, 0).map { it.color })
            assertTrue(name, "kept note" in everything(after))
        }
    }

    @Test
    fun oneOfAnotherProgramGetsOtherLines() {
        for (name in annotated) {
            val found = highlights(bytes(name), 0)
            assertEquals(name, listOf(true, true), found.map { it.hasNote })
            val (after, _) = written(bytes(name), Edits().changing(Highlight(found[1].key(0), lines, red)))
            val now = highlights(after, 0)[1]
            assertEquals(name, 2, now.lines.size)
            assertEquals(name, lines[0].right, now.lines[0].right, 0.001)
            assertEquals(name, lines[1].top, now.lines[1].top, 0.001)
            assertTrue(name, "kept note" in everything(after))
        }
    }

    @Test
    fun aWholePageOfATableIsReadBack() {
        val cells = List(1500) { PageBox((it % 10) / 10.0, (it / 10) / 150.0, (it % 10) / 10.0 + 0.08, (it / 10) / 150.0 + 0.005) }
        val (once, _) = written(bytes("annotated"), Edits().adding(1, cells, red))
        val (twice, _) = written(once, Edits().adding(1, lines, red))
        assertEquals(listOf(1500, 2), highlights(twice, 1).map { it.lines.size })
    }

    private val kinds = listOf("kinds", "kinds-aes-256")

    private val scribble = listOf(listOf(InkPoint(0.2, 0.2), InkPoint(0.25, 0.3), InkPoint(0.4, 0.21)), listOf(InkPoint(0.5, 0.5)))

    private fun found(file: ByteArray, page: Int): List<PageAnnotation> = PdfGuide(PdfStructure.read(ByteArraySource(file), "u")!!).annotations(page)

    private fun PageDrawing.on(page: Int) = Drawing(AnnotationKey(page, place), lines, color, width, opacity, isStraight = isInk)

    private fun assertNear(message: String, wanted: List<List<InkPoint>>, lines: List<List<InkPoint>>) {
        assertEquals(message, wanted.map { it.size }, lines.map { it.size })
        for ((one, other) in wanted.flatten().zip(lines.flatten())) {
            assertEquals(message, one.x, other.x, 0.0001)
            assertEquals(message, one.y, other.y, 0.0001)
        }
    }

    @Test
    fun drawingsAreReadBackAsTheyWereDrawn() {
        for (name in annotated) {
            val before = bytes(name)
            // On a page as it is, one turned and one cropped
            val edits = (0..2).fold(Edits()) { edits, page -> edits.drawing(edits.newKey(page), scribble, red) }.adding(1, lines, 0xA5E88A)
            val (after, keeps) = written(before, edits)
            assertEquals(name, before.size.toLong(), keeps)
            assertArrayEquals(name, before, after.copyOf(before.size))
            for (page in 0..2) {
                val drawing = found(after, page).filterIsInstance<PageDrawing>().single()
                assertNear("$name $page", scribble, drawing.lines)
                assertEquals(name, listOf(red, 2.0, false, true), listOf(drawing.color, drawing.width, drawing.isInk, drawing.canChange))
            }
            // Moved, with a line less and another color; then gone, and the file is what it was
            val old = found(after, 1).filterIsInstance<PageDrawing>().single().on(1)
            val (changed, _) = written(after, Edits().changing(old.copy(lines = old.lines.take(1), color = 0x43A047).movedBy(0.1, 0.1, PageBox(0.0, 0.0, 1.0, 1.0))))
            val now = found(changed, 1).filterIsInstance<PageDrawing>().single()
            assertEquals(name, 0x43A047, now.color)
            assertEquals(name, 0.3, now.lines.single().first().x, 0.0001)
            assertEquals(name, 1, highlights(changed, 1).size)
            val all = (0..2).flatMap { page -> found(after, page).filter { page > 0 || it.place >= 4 }.map { AnnotationKey(page, it.place) } }
            assertEquals(name, 4, all.size)
            assertArrayEquals(name, before, written(after, all.fold(Edits(), Edits::removing)).first)
        }
    }

    private fun Edits.drawing(key: AnnotationKey, lines: List<List<InkPoint>>, color: Int) = changing(Drawing(key, lines, color, 2.0))

    @Test
    fun readsWhatOtherProgramsDraw() {
        for (name in kinds) for (page in 0..2) {
            val (ink, under, through, stamp) = found(bytes(name), page)
            ink as PageDrawing
            assertEquals(name, listOf(0xFF0000, 3.0, true), listOf(ink.color, ink.width, ink.isInk))
            assertEquals(name, listOf(3, 2), ink.lines.map { it.size })
            assertEquals(name, listOf(PageMark.Kind.UNDERLINE to 0x0000FF, PageMark.Kind.STRIKE_OUT to 0, PageMark.Kind.STAMP to 0), listOf(under, through, stamp).map { (it as PageMark).kind to it.color })
            // Under the text on every page, also where that stands sideways
            val line = (under as PageMark).lines.single()
            val on = PdfGuide(PdfStructure.read(ByteArraySource(bytes(name)), "u")!!).pages[page]
            assertEquals(name, listOf(60.0, 697.0, 200.0, 697.0), listOf(line.from, line.to).flatMap { on.placed(it.x, it.y).toList() }.map { Math.round(it).toDouble() })
            val first = ink.lines[0][0]
            val (x, y) = listOf(0.2 to 0.5, 0.5 to 0.2, 0.14 to 380 / 700.0)[page]
            assertEquals(name, x, first.x, 0.0001)
            assertEquals(name, y, first.y, 0.0001)
        }
    }

    @Test
    fun aMovedInkOfAnotherProgramKeepsItsLook() {
        for (name in kinds) for (page in 0..2) {
            val old = found(bytes(name), page).filterIsInstance<PageDrawing>().single().on(page)
            val moved = old.movedBy(0.1, 0.05, PageBox(0.0, 0.0, 1.0, 1.0))
            val (after, _) = written(bytes(name), Edits().changing(moved))
            val now = found(after, page).filterIsInstance<PageDrawing>().single()
            assertNear("$name $page", moved.lines, now.lines)
            assertTrue(name, now.isInk)
            assertTrue(name, "secret look" in everything(after))
            // Its place went with it
            val structure = PdfStructure.read(ByteArraySource(after), "u")!!
            val on = PdfGuide(structure).pages[page]
            val entry = structure.resolve((structure.resolve((structure.resolve(on.entry) as PdfDictionary)["Annots"]) as PdfArray).items[0]) as PdfDictionary
            val rect = (entry["Rect"] as PdfArray).items.map { (it as PdfNumber).value }
            val points = now.lines.flatten().map { on.placed(it.x, it.y) }
            assertEquals(name, points.minOf { it.first } - 3.5, rect[0], 0.02)
            assertEquals(name, points.maxOf { it.second } + 3.5, rect[3], 0.02)
        }
    }

    @Test
    fun aRecoloredOrErasedInkGetsOurLook() {
        for (name in kinds) {
            val old = found(bytes(name), 0).filterIsInstance<PageDrawing>().single().on(0)
            val (after, _) = written(bytes(name), Edits().changing(old.copy(lines = old.lines.take(1), color = 0x1E88E5)))
            val now = found(after, 0).filterIsInstance<PageDrawing>().single()
            assertEquals(name, 0x1E88E5, now.color)
            assertNear(name, old.lines.take(1), now.lines)
            // The line that was erased is nowhere: neither in the list nor in the look
            fun looks(file: ByteArray) = "300 400 m 300 480 l".toRegex().findAll(everything(file)).count()
            // Nor in a copy the program has put under a name of its own, which stays for the two pages that weren't changed
            fun copies(file: ByteArray) = "private copy".toRegex().findAll(everything(file)).count()
            assertTrue(name, copies(bytes(name)) >= 3)
            assertEquals(name, copies(bytes(name)) * 2 / 3, copies(after))
            // One of the three pages' has gone
            assertTrue(name, looks(bytes(name)) >= 3)
            assertEquals(name, looks(bytes(name)) * 2 / 3, looks(after))
            assertTrue(name, "secret ink" in everything(after))
        }
    }

    @Test
    fun whatIsRemovedIsGoneWhateverItsKind() {
        for (name in kinds) {
            val edits = (0..2).flatMap { page -> (0..3).map { AnnotationKey(page, it) } }.fold(Edits(), Edits::removing)
            val (after, _) = written(bytes(name), edits)
            assertFalse(name, "secret" in everything(after))
            for (page in 0..2) assertEquals(name, 0, found(after, page).size)
        }
    }

    /** What the texts are drawn as here: a page with a font of its own, which tells whose letters it has. */
    private fun drawnText(text: String): ByteArray {
        val letters = text.filter { it in 'a'..'z' }
        val content = "% letters of $letters\nBT /F1 140 Tf 35 35 Td (x) Tj ET"
        val objects = listOf(
            "<</Type/Catalog/Pages 2 0 R>>",
            "<</Type/Pages/Kids[3 0 R]/Count 1>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 1200 400]/Contents 5 0 R/Resources<</Font<</F1 4 0 R>>>>>>",
            "<</Type/Font/Subtype/Type1/BaseFont/Letters-$letters>>",
            "<</Length ${content.length}>>\nstream\n$content\nendstream",
        )
        val file = StringBuilder("%PDF-1.4\n")
        val places = objects.mapIndexed { i, one -> file.length.also { file.append("${i + 1} 0 obj\n$one\nendobj\n") } }
        val table = file.length
        file.append("xref\n0 6\n0000000000 65535 f \n").append(places.joinToString("") { "%010d 00000 n \n".format(it) }).append("trailer\n<</Size 6/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        return file.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private val note = TextBox(AnnotationKey(0, number = 1), PageBox(0.2, 0.3, 0.4, 0.35), "Zażółć 😀 (a) \\\nsecond", 0x1E88E5, 14.0)

    private fun PageText.on(page: Int) = TextBox(AnnotationKey(page, place), box, text, shape.color, shape.size, shape.hasBackground, shape.isFixed)

    private fun texts(file: ByteArray, page: Int) = found(file, page).filterIsInstance<PageText>().map { it.on(page) }

    private fun assertNear(message: String, wanted: PageBox, box: PageBox) {
        for ((one, other) in listOf(wanted.left to box.left, wanted.top to box.top, wanted.right to box.right, wanted.bottom to box.bottom)) assertEquals(message, one, other, 0.0001)
    }

    @Test
    fun textsAreReadBackAsTheyWereWritten() {
        for (name in annotated) {
            val before = bytes(name)
            val (after, keeps) = written(before, (0..2).fold(Edits()) { edits, page -> edits.changing(note.copy(key = AnnotationKey(page, number = page + 1), hasBackground = page != 1, isFixed = page == 2)) })
            assertEquals(name, before.size.toLong(), keeps)
            assertArrayEquals(name, before, after.copyOf(before.size))
            for (page in 0..2) {
                val now = texts(after, page).single()
                assertNear("$name $page", note.box, now.box)
                assertEquals(name, note.copy(key = now.key, box = now.box, hasBackground = page != 1, isFixed = page == 2), now)
            }
            val all = (0..2).map { texts(after, it).single().key }
            assertArrayEquals(name, before, written(after, all.fold(Edits(), Edits::removing)).first)
        }
    }

    @Test
    fun theSmallestLettersAreReadBackToo() {
        // The page is 600 points wide; so small are they on one of 34, or of 5
        for (size in listOf(TextSize.SMALL.on(34.0, 100.0), TextSize.MEDIUM.on(34.0, 100.0), TextSize.SMALL.on(5.0, 5.0), TextSize.LARGE.on(14_400.0, 14_400.0))) {
            val (after, _) = written(bytes("annotated"), Edits().changing(note.copy(size = size)))
            assertEquals(size, texts(after, 0).single().size, 0.0001)
        }
    }

    @Test
    fun aTextThatWasNotChangedIsNotDrawnAgain() {
        for (name in annotated) {
            val (once, _) = written(bytes(name), Edits().changing(note))
            val old = texts(once, 0).single()
            val moved = old.movedBy(0.1, 0.1, PageBox(0.0, 0.0, 1.0, 1.0))
            // Moved, left alone while another is added, and while the file itself is written anew
            for (edits in listOf(Edits().changing(moved), Edits().adding(1, lines, red), Edits().adding(1, lines, red).removing(AnnotationKey(0, place = 0)))) {
                val (after, _) = written(once, edits) { throw AssertionError("Drawn again") }
                assertNear(name, if (edits.texts.isEmpty()) old.box else moved.box, texts(after, 0).single().box)
                assertTrue(name, "Letters-aasecond" in everything(after))
            }
        }
    }

    @Test
    fun nothingIsLeftOfAnEarlierText() {
        for (name in annotated) {
            val (once, _) = written(bytes(name), Edits().changing(note).changing(note.copy(key = AnnotationKey(0, number = 2), text = "other")))
            val (first, second) = texts(once, 0)
            assertTrue(name, "Letters-aasecond" in everything(once))
            val (after, _) = written(once, Edits().changing(first.copy(text = "new")).adding(0, lines, red))
            assertEquals(name, listOf("new", "other"), texts(after, 0).map { it.text })
            assertFalse(name, "aasecond" in everything(after))
            assertTrue(name, "Letters-other" in everything(after))
            val (less, _) = written(once, Edits().removing(second.key))
            assertFalse(name, "Letters-other" in everything(less))
            assertTrue(name, "Letters-aasecond" in everything(less))
        }
    }

    private val inFile = listOf("texts", "texts-aes-256")

    @Test
    fun readsTheTextsOfAFile() {
        for (name in inFile) for (page in 0..2) {
            val (foreign, own, stretched) = found(bytes(name), page)
            for (one in listOf(foreign, stretched)) assertEquals(name, PageMark.Kind.TEXT, (one as PageMark).kind)
            own as PageText
            assertEquals(name, "secret own", own.text)
            assertEquals(name, listOf(14.0, true, false), own.shape.run { listOf(size, hasBackground, isFixed) })
            assertEquals(name, 0x1E88E5, own.shape.color)
            val (wide, high) = listOf(600.0 to 800.0, 800.0 to 600.0, 500.0 to 700.0)[page]
            assertEquals(name, 120.0, own.box.width * wide, 0.01)
            assertEquals(name, 40.0, own.box.height * high, 0.01)
        }
    }

    @Test
    fun aTextOfTheFileItselfIsMovedChangedAndRemoved() {
        for (name in inFile) for (page in 0..2) {
            val old = texts(bytes(name), page).single()
            val moved = old.movedBy(0.05, 0.05, PageBox(0.0, 0.0, 1.0, 1.0))
            val (after, _) = written(bytes(name), Edits().changing(moved)) { throw AssertionError("Drawn again") }
            assertNear("$name $page", moved.box, texts(after, page).single().box)
            val (changed, _) = written(bytes(name), Edits().changing(old.copy(text = "new", color = red)))
            assertEquals("$name $page", listOf("new" to red), texts(changed, page).map { it.text to it.color })
            // Of three pages one has nothing of it any more, whatever its program has kept of the text
            fun count(secret: String, file: ByteArray) = secret.toRegex().findAll(everything(file)).count()
            for (secret in listOf("secret own", "secret rich")) assertTrue("$name $secret", count(secret, changed) < count(secret, bytes(name)))
            val (none, _) = written(bytes(name), (0..2).flatMap { on -> (0..2).map { AnnotationKey(on, it) } }.fold(Edits(), Edits::removing))
            assertFalse(name, "secret" in everything(none))
        }
    }

    @Test
    fun lettersOfTheSystemGoWithTheText() {
        for (name in annotated) for (page in 0..2) {
            val (after, _) = written(bytes(name), Edits().changing(note.copy(key = AnnotationKey(page, number = 1)))) { bytes("letters") }
            assertEquals(name, note.text, texts(after, page).single().text)
            assertTrue(name, "Roboto" in everything(after))
        }
    }

    @Test
    fun aDamagedFileIsLeftAlone() {
        for (name in listOf("wrong-table", "two-versions")) assertThrows(name, PdfFormatException::class.java) { written(bytes(name), Edits().adding(0, lines, red)) }
        assertThrows(PdfFormatException::class.java) { written(bytes("annotated"), Edits().adding(99, lines, red)) }
    }

    @Test
    fun aWorkingCopyOnlyDoesNotShowThem() {
        for (name in annotated) {
            val (once, _) = written(bytes(name), Edits().adding(0, lines, red))
            val structure = PdfStructure.read(ByteArraySource(once), "u")!!
            val places = highlights(once, 0).map { it.place }
            val hidden = once + ByteArrayOutputStream().also { PdfEditor(structure).hide(mapOf(0 to setOf(places.first(), places.last())), it) }.toByteArray()
            assertEquals(name, listOf(0x00CC00), highlights(hidden, 0).map { it.color })
            assertEquals(name, 3, PdfGuide(PdfStructure.read(ByteArraySource(hidden), "u")!!).pages.size)
        }
    }
}
