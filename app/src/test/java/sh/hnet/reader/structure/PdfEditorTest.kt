package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.PageBox

/** The annotated files in resources/structure are made by Temp/Reader/test-data/adnotacje.py: a highlight with "secret" texts and a green one with a "kept" note. */
class PdfEditorTest {
    private val annotated = listOf("annotated", "annotated-streams", "annotated-rc4", "annotated-aes-128", "annotated-aes-256")

    private val line = PageBox(0.1, 0.06, 0.4, 0.08)

    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/structure/$name.pdf")).use { it.readBytes() }

    private fun read(bytes: ByteArray, password: String = "u") = PdfStructure.read(ByteArraySource(bytes), password)!!

    private fun added(structure: PdfStructure, page: Int, color: Int = 0xFFE04D) = highlight(page, PdfGuide(structure).pages[page], listOf(line), color)

    private fun with(bytes: ByteArray, vararg pages: Int, color: Int = 0xFFE04D): ByteArray {
        val structure = read(bytes)
        return bytes + ByteArrayOutputStream().also { out -> PdfEditor(structure).append(pages.map { added(structure, it, color) }, out) }.toByteArray()
    }

    private fun without(bytes: ByteArray, page: Int, vararg places: Int): ByteArray =
        ByteArrayOutputStream().also { PdfEditor(read(bytes)).rewrite(mapOf(page to places.toSet()), it) }.toByteArray()

    private fun annotations(bytes: ByteArray, page: Int): List<PdfDictionary> {
        val structure = read(bytes)
        val list = structure.resolve((structure.resolve(PdfGuide(structure).pages[page].entry) as PdfDictionary)["Annots"]) as? PdfArray ?: return emptyList()
        return list.items.map { structure.resolve(it) as PdfDictionary }
    }

    private val PdfDictionary.kind get() = (this["Subtype"] as PdfName).value

    @Test
    fun addsWithoutTouchingTheFile() {
        for (name in annotated + listOf("plain", "streams", "shifted-header", "updated", "guide")) {
            val before = bytes(name)
            val after = with(before, 0)
            assertArrayEquals(name, before, after.copyOf(before.size))
            val structure = read(after)
            assertTrue(name, structure.isSound)
            assertEquals(name, before.size.toLong(), structure.ownPartFrom)
            assertEquals(name, annotations(before, 0).size + 1, annotations(after, 0).size)
            assertEquals(name, "Highlight", annotations(after, 0).last().kind)
            assertEquals(name, read(before).info(), structure.info())
        }
    }

    @Test
    fun ownAnnotationsAreAlwaysOnePart() {
        for (name in annotated) {
            val before = bytes(name)
            val once = with(before, 0, 1, 2, color = 0x123456)
            for (page in 0..2) assertEquals(name, annotations(before, page).size + 1, annotations(once, page).size)
            // Changed: the part is made anew from the file as it was
            val from = read(once).ownPartFrom!!
            val base = once.copyOf(from.toInt())
            val twice = with(base, 1)
            assertEquals(name, annotations(before, 0).size, annotations(twice, 0).size)
            assertEquals(name, 1, annotations(twice, 1).size)
            // All removed: the very file it was
            assertArrayEquals(name, before, base)
        }
    }

    @Test
    fun knowsItsPartOnlyWhileNobodyWroteAfterIt() {
        val once = with(bytes("annotated"), 0)
        assertNull(read(bytes("annotated")).ownPartFrom)
        assertNull(read(once + "\n".toByteArray()).ownPartFrom)
        // As another program would add to it, taking the trailer's entries over
        val structure = read(once)
        val text = String(once, Charsets.ISO_8859_1)
        val mark = Regex("/HNet_Reader \\[.*?]").find(text)!!.value
        val more = "xref\n0 0\ntrailer\n<< /Size ${structure.nextNumber} /Root ${String(structure.trailerEntry("Root")!!)} /Prev ${structure.tableAt} $mark >>\nstartxref\n${once.size}\n%%EOF\n"
        assertNull(read(once + more.toByteArray()).ownPartFrom)
    }

    @Test
    fun whatIsRemovedIsGoneFromTheFile() {
        for (name in annotated) {
            val before = bytes(name)
            for (secret in listOf("secret note", "secret author", "secret window", "secret answer", "secret look")) assertTrue("$name $secret", secret in everything(before))
            val after = without(before, 0, 0)
            assertFalse(name, "secret" in everything(after))
            assertTrue(name, "kept note" in everything(after))
            assertEquals(name, listOf("Highlight"), annotations(after, 0).map { it.kind })
            val structure = read(after)
            assertTrue(name, structure.isSound)
            assertNull(name, structure.ownPartFrom)
            assertEquals(name, 3, PdfGuide(structure).pages.size)
            assertEquals(name, structure.protection, read(before).protection)
            // And it can be written to again
            assertEquals(name, 2, annotations(with(after, 0), 0).size)
        }
    }

    @Test
    fun theSearchFindsWhatIsOnlyHidden() {
        // The control: a page that only no longer names its annotations, as most programs leave it
        for (name in annotated) {
            val before = bytes(name)
            val structure = read(before)
            val page = (PdfGuide(structure).pages[0].entry as PdfReference).number
            val out = ByteArrayOutputStream()
            val output = PdfOutput(out, before.size.toLong(), structure.nextNumber, structure.hasTableStream, structure.protectedBy)
            output.add(page, PdfDictionary((structure.resolve(PdfReference(page, 0)) as PdfDictionary).entries - "Annots"))
            output.finish(listOf("Root", "Encrypt", "ID").mapNotNull { key -> structure.trailerEntry(key)?.let { key to it } }.toMap(), previous = structure.tableAt)
            val hidden = before + out.toByteArray()
            assertEquals(name, 0, annotations(hidden, 0).size)
            assertTrue(name, "secret note" in everything(hidden))
        }
    }

    @Test
    fun aRemovedColorIsGoneFromItsPart() {
        val red = with(bytes("annotated"), 0, color = 0xE53935)
        assertTrue("0.898 0.2235 0.2078" in everything(red))
        val base = red.copyOf(read(red).ownPartFrom!!.toInt())
        assertFalse("0.898 0.2235 0.2078" in everything(with(base, 0, color = 0x43A047)))
    }

    @Test
    fun aHighlightOfAnotherProgramChangesOnlyItsColor() {
        for (name in annotated) {
            val before = bytes(name)
            val structure = read(before)
            val guide = PdfGuide(structure)
            val (first, second) = guide.highlights(0)
            assertEquals(name, listOf(0, 1), listOf(first.place, second.place))
            assertEquals(name, 0x00CC00, second.color)
            val changed = mapOf(0 to mapOf(1 to highlight(0, guide.pages[0], second.lines, 0x94D2FF)))
            val after = ByteArrayOutputStream().also { PdfEditor(structure).rewrite(emptyMap(), it, changed) }.toByteArray()
            val now = PdfGuide(read(after)).highlights(0)
            assertEquals(name, listOf(first.color, 0x94D2FF), now.map { it.color })
            assertEquals(name, "kept note", String((annotations(after, 0)[1]["Contents"] as PdfString).bytes))
            assertTrue(name, annotations(after, 0)[1]["AP"] is PdfDictionary)
            val (own, was) = now[1].lines.single() to second.lines.single()
            for ((a, b) in listOf(own.left to was.left, own.top to was.top, own.right to was.right, own.bottom to was.bottom)) assertEquals(name, b, a, 1e-6)
        }
    }

    private fun file(objects: Map<Int, String>, size: Int = objects.keys.max() + 1): ByteArray {
        val out = StringBuilder("%PDF-1.7\n")
        val places = objects.mapValues { (number, body) -> out.length.also { out.append("$number 0 obj\n$body\n") } }
        val at = out.length
        out.append("xref\n0 1\n0000000000 65535 f \n")
        for ((number, place) in places) out.append("$number 1\n%010d 00000 n \n".format(place))
        return out.append("trailer\n<< /Size $size /Root 1 0 R >>\nstartxref\n$at\n%%EOF\n").toString().toByteArray(Charsets.ISO_8859_1)
    }

    private val catalog = 1 to "<< /Type /Catalog /Pages 2 0 R >>\nendobj"

    private fun highlighted(note: String, more: String = "") = "<< /Type /Annot /Subtype /Highlight /Rect [60 700 160 720] /Contents ($note) $more>>"

    @Test
    fun aPageThatStandsTwiceKeepsEveryChange() {
        val twice = file(mapOf(catalog, 2 to "<< /Type /Pages /Count 2 /Kids [3 0 R 3 0 R] >>\nendobj", 3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Annots [${highlighted("one")} ${highlighted("two")} ${highlighted("three")}] >>\nendobj"))
        assertEquals(5, annotations(with(twice, 0, 1), 0).size)
        val after = ByteArrayOutputStream().also { PdfEditor(read(twice)).rewrite(mapOf(0 to setOf(0), 1 to setOf(2)), it) }.toByteArray()
        assertEquals(1, annotations(after, 1).size)
        assertFalse("(one)" in String(after) || "(three)" in String(after))
        assertThrows(PdfFormatException::class.java) { PdfEditor(read(twice)).rewrite(emptyMap(), ByteArrayOutputStream(), mapOf(0 to mapOf(0 to added(read(twice), 0)))) }
    }

    @Test
    fun aStreamWithoutACertainEndIsNotCopied() {
        val pages = 2 to "<< /Type /Pages /Count 1 /Kids [3 0 R] >>\nendobj"
        val page = 3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 5 0 R /Annots [4 0 R] >>\nendobj"
        val note = 4 to "${highlighted("secret", "/Popup 6 0 R ")}\nendobj"
        // The window isn't in the page's list, but something else leads to it
        val window = 6 to "<< /Type /Annot /Subtype /Popup /Rect [0 0 9 9] /Contents (secret window) >>\nendobj"
        val root = 1 to "<< /Type /Catalog /Pages 2 0 R /StructTreeRoot << /K 6 0 R >> >>\nendobj"
        fun rewritten(stream: String) = String(ByteArrayOutputStream().also { PdfEditor(read(file(mapOf(root, pages, page, 5 to stream, note, window)))).rewrite(mapOf(0 to setOf(0)), it) }.toByteArray())
        assertFalse("secret" in rewritten("<< /Length 4 >>\nstream\nq Q \nendstream\nendobj"))
        // The word is a part of what it holds, and the real one touches the next
        assertTrue("q endstream Q % rest" in rewritten("<< /Length 20 >>\nstream\nq endstream Q % rest\nendstreamendobj"))
        // Said to end where it doesn't, or never closed: whatever follows would go with it
        for (stream in listOf("<< /Length 2 >>\nstream\nq Q 1 w\nendstream\nendobj", "<< /Length 3 >>\nstream\nq Q\nendobj")) assertThrows(PdfFormatException::class.java) { rewritten(stream) }
    }

    @Test
    fun aFileThatSaysItHasTooManyObjectsIsLeftAlone() {
        val objects = mapOf(catalog, 2 to "<< /Type /Pages /Count 1 /Kids [3 0 R] >>\nendobj", 3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>\nendobj")
        for (size in listOf(Int.MAX_VALUE, 9_000_000)) assertThrows(PdfFormatException::class.java) { with(file(objects, size), 0) }
        val large = file(objects, 2_000_000)
        assertEquals(1, annotations(with(large, 0), 0).size)
        // Written anew it has only what is there
        assertTrue(ByteArrayOutputStream().also { PdfEditor(read(large)).rewrite(emptyMap(), it) }.size() < 1000)
    }

    @Test
    fun theOwnPartIsFoundAlsoWhenTheBeginningHasMoved() {
        for (name in listOf("annotated", "annotated-streams", "shifted-header")) {
            val before = bytes(name)
            val after = with(before, 0)
            val junk = ByteArray(40) { '\n'.code.toByte() }
            assertEquals(name, before.size + 40L, read(junk + after).ownPartFrom)
            // A mark that leads into the middle of something
            val mark = Regex("/HNet_Reader \\[(\\d+)").find(String(after, Charsets.ISO_8859_1))!!.groups[1]!!
            val wrong = after.copyOf().also { it[mark.range.first] = (if (it[mark.range.first] == '1'.code.toByte()) '2' else '1').code.toByte() }
            assertNull(name, read(wrong).ownPartFrom)
        }
    }

    @Test
    fun goesAroundTheCornersOfATurnedOrCroppedPage() {
        val structure = read(bytes("annotated"))
        for ((index, page) in PdfGuide(structure).pages.withIndex()) {
            val back = page.seen(page.placed(line))
            for ((now, was) in listOf(back.left to line.left, back.top to line.top, back.right to line.right, back.bottom to line.bottom)) assertEquals("page $index", was, now, 1e-9)
        }
    }

    @Test
    fun aDamagedFileIsLeftAlone() {
        for (name in listOf("wrong-table", "two-versions", "aes-128-no-table")) {
            val before = bytes(name)
            val structure = read(before, if (name.startsWith("aes")) "haslo" else "")
            assertThrows(name, PdfFormatException::class.java) { PdfEditor(structure).append(emptyList(), ByteArrayOutputStream()) }
            assertThrows(name, PdfFormatException::class.java) { PdfEditor(structure).rewrite(emptyMap(), ByteArrayOutputStream()) }
        }
    }
}
