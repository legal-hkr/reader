package sh.hnet.reader.annotations

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.ByteArraySource
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.structure.PdfEditor
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfStructure
import sh.hnet.reader.structure.everything

/** On the files of [sh.hnet.reader.structure.PdfEditorTest]: on the first page a highlight with "secret" texts and a green one with a "kept" note. */
class AnnotatedDocumentTest {
    private val annotated = listOf("annotated", "annotated-streams", "annotated-rc4", "annotated-aes-128", "annotated-aes-256")
    private val lines = listOf(PageBox(0.1, 0.3, 0.8, 0.32), PageBox(0.1, 0.33, 0.4, 0.35))
    private val red = 0xE53935

    /** As it stands in the look of a highlight. */
    private val redInFile = "0.898 0.2235 0.2078"

    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/structure/$name.pdf")).use { it.readBytes() }

    private fun written(file: ByteArray, edits: Edits): Pair<ByteArray, Long> {
        val out = ByteArrayOutputStream()
        val keeps = writeAnnotated(ByteArraySource(file), "u", edits, out) { ByteArraySource(out.toByteArray()) }
        return out.toByteArray() to keeps
    }

    private fun highlights(file: ByteArray, page: Int): List<PageHighlight> = PdfGuide(PdfStructure.read(ByteArraySource(file), "u")!!).highlights(page)

    private fun PageHighlight.key(page: Int) = HighlightKey(page, place)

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

    @Test
    fun thoseOfOthersGoWithoutATraceAndTheOwnStay() {
        for (name in annotated) {
            val (once, _) = written(bytes(name), Edits().adding(0, lines, red).adding(2, lines, 0xA5E88A))
            val (after, keeps) = written(once, Edits().removing(HighlightKey(0, place = 0)).adding(1, lines, 0xFFADCF))
            assertEquals(name, 0, keeps)
            assertFalse(name, "secret" in everything(after))
            assertTrue(name, "kept note" in everything(after))
            assertEquals(name, listOf(0x00CC00, red), highlights(after, 0).map { it.color })
            assertEquals(name, listOf(0xFFADCF), highlights(after, 1).map { it.color })
            assertEquals(name, listOf(0xA5E88A), highlights(after, 2).map { it.color })
            // The own ones are a part of their own again
            val (none, kept) = written(after, listOf(0 to 1, 1 to 0, 2 to 0).fold(Edits()) { edits, (page, place) -> edits.removing(HighlightKey(page, place)) })
            assertTrue(name, kept in 1..<after.size)
            assertFalse(name, redInFile in everything(none))
        }
    }

    @Test
    fun oneOfAnotherProgramChangesItsColor() {
        for (name in annotated) {
            val green = highlights(bytes(name), 0)[1]
            val (after, _) = written(bytes(name), Edits().changing(Highlight(green.key(0), green.lines, red)).removing(HighlightKey(0, place = 0)))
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
