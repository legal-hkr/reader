package sh.hnet.reader.structure

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.document.OpenProblem
import sh.hnet.reader.structure.PdfStructure.Protection

/** The files in resources/structure are made by pikepdf: one empty page, a Polish title and author, in every way of writing the table of objects and of protecting a file. */
class PdfStructureTest {
    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/structure/$name.pdf")).use { it.readBytes() }

    private fun read(name: String, password: String? = null) = PdfStructure.read(ByteArraySource(bytes(name)), password)!!

    private val full = DocumentInfo("Zażółć gęślą jaźń (próba)", "Dział „Test”", Instant.parse("2026-03-03T10:20:00Z"), Instant.parse("2026-04-17T09:05:00Z"))

    @Test
    fun readsEveryKindOfTable() {
        for (name in listOf("plain", "streams", "shifted-header", "wrong-table")) {
            val structure = read(name)
            assertEquals(name, full, structure.info(ZoneOffset.UTC))
            assertEquals(name, Protection.NONE, structure.protection)
            assertTrue(structure.mayPrint)
        }
    }

    @Test
    fun theNewestVersionOfAnObjectCounts() {
        // Two object streams with the same object, and no table
        assertEquals("Nowy", read("two-versions").info().title)
        assertEquals(DocumentInfo(title = "Nowy tytuł (2)"), read("updated").info(ZoneOffset.UTC))
    }

    @Test
    fun readsProtectedFilesWithEitherPassword() {
        for (name in listOf("rc4-40", "rc4-128", "aes-128", "aes-256")) {
            val user = read(name, "haslo")
            assertEquals(name, Protection.OPEN, user.protection)
            assertEquals(name, full, user.info(ZoneOffset.UTC))
            assertFalse(name, user.mayPrint)
            val owner = read(name, "wlasciciel")
            assertEquals(name, full, owner.info(ZoneOffset.UTC))
            assertTrue(name, owner.mayPrint)
        }
    }

    @Test
    fun withoutThePasswordThereIsNothingToRead() {
        for (name in listOf("rc4-40", "rc4-128", "aes-128", "aes-256")) for (password in listOf(null, "zle")) {
            val structure = read(name, password)
            assertEquals(name, Protection.CLOSED, structure.protection)
            assertEquals(name, DocumentInfo(), structure.info())
        }
    }

    @Test
    fun aFileOnlyRestrictedNeedsNoPassword() {
        for (name in listOf("aes-128-open", "aes-128-no-table", "aes-128-wrong-table")) {
            val structure = read(name)
            assertEquals(name, Protection.OPEN, structure.protection)
            assertEquals(name, full, structure.info(ZoneOffset.UTC))
            assertFalse(name, structure.mayPrint)
        }
    }

    @Test
    fun anOwnersPasswordWithAShortKey() {
        for (password in listOf("haslo", "wlasciciel")) assertEquals("Klucz 40", read("rc4-40-revision-3", password).info().title)
        assertEquals(Protection.CLOSED, read("rc4-40-revision-3", "zle").protection)
    }

    /** The stream's length is an object inside the stream. */
    @Test
    fun aStreamDescribedInsideItselfEnds() {
        assertEquals("W kole", read("circular").info().title)
    }

    @Test
    fun saysWhatIsWrongWithAFile() {
        fun problem(bytes: ByteArray) = OpenProblem.ofContent(ByteArraySource(bytes))
        assertEquals(OpenProblem.EMPTY, problem(ByteArray(0)))
        assertEquals(OpenProblem.NOT_SUPPORTED, problem("Only a note".toByteArray()))
        assertEquals(OpenProblem.DAMAGED, problem("%PDF-1.7\n1 0 obj\n<<".toByteArray()))
        assertEquals(OpenProblem.PROTECTION_UNKNOWN, problem(bytes("unknown-protection")))
    }

    @Test
    fun aFileCutOrSpoiltAnywhereNeverThrows() {
        for (name in listOf("plain", "streams", "aes-256")) {
            val bytes = bytes(name)
            for (length in 0 until bytes.size step 7) PdfStructure.read(ByteArraySource(bytes.copyOf(length)), "haslo")?.info()
            for (at in bytes.indices step 3) PdfStructure.read(ByteArraySource(bytes.copyOf().also { it[at] = (it[at] + 1).toByte() }), "haslo")?.info()
        }
    }

    @Test
    fun aTableThatPointsAtItselfEnds() {
        val text = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Title 1 0 R >>\nendobj\n2 0 obj\n2 0 R\nendobj\nxref\n0 1\n0000000000 65535 f \ntrailer\n<< /Root 1 0 R /Info 2 0 R /Prev 77 >>\nstartxref\n77\n%%EOF"
        assertNotNull(PdfStructure.read(ByteArraySource(text.toByteArray())))
    }

    @Test
    fun textsInTheirEncodings() {
        assertEquals("Żółw", PdfTexts.text(byteArrayOf(-2, -1) + "Żółw".toByteArray(Charsets.UTF_16BE)))
        assertEquals("Żółw", PdfTexts.text(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Żółw".toByteArray()))
        // PDF's own one-byte encoding
        assertEquals("Łódz", PdfTexts.text(byteArrayOf(0x95.toByte(), 0xF3.toByte(), 'd'.code.toByte(), 'z'.code.toByte())))
        assertNull(PdfTexts.text("  \n".toByteArray()))
    }

    @Test
    fun datesWithAndWithoutTheirParts() {
        assertEquals(Instant.parse("2026-03-03T10:20:00Z"), PdfTexts.date("D:20260303112000+01'00'", ZoneOffset.UTC))
        assertEquals(Instant.parse("2026-03-03T16:50:00Z"), PdfTexts.date("D:20260303112000-05'30", ZoneOffset.UTC))
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), PdfTexts.date("2026", ZoneOffset.UTC))
        assertEquals(Instant.parse("2026-03-03T09:20:00Z"), PdfTexts.date("D:20260303112000", ZoneOffset.ofHours(2)))
        assertEquals(Instant.parse("2026-03-03T10:20:00Z"), PdfTexts.date("D:20260303102000Z00'00'", ZoneOffset.ofHours(2)))
        assertEquals(Instant.parse("2026-03-03T09:20:00Z"), PdfTexts.date("2026-03-03T11:20:00", ZoneOffset.ofHours(2)))
        assertEquals(Instant.parse("2026-03-03T10:20:00Z"), PdfTexts.date("2026-03-03T11:20:00.5+01:00", ZoneOffset.UTC))
        assertEquals(Instant.parse("2026-03-03T00:00:00Z"), PdfTexts.date("2026-03-03", ZoneOffset.UTC))
        assertNull(PdfTexts.date("2026 (spring)", ZoneOffset.UTC))
        assertNull(PdfTexts.date("D:20261303", ZoneOffset.UTC))
        assertNull(PdfTexts.date("yesterday", ZoneOffset.UTC))
    }
}
