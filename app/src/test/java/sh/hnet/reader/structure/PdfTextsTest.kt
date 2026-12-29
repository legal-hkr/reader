package sh.hnet.reader.structure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfTextsTest {
    private fun bytes(vararg start: Int, text: ByteArray) = start.map { it.toByte() }.toByteArray() + text

    @Test
    fun linesAreReadInEveryEncodingAProgramMayWrite() {
        val text = "  Zażółć 😀\n\n(a) \\ "
        assertEquals(text, PdfTexts.lines(PdfTexts.written(text).bytes))
        assertEquals(text, PdfTexts.lines(bytes(0xFF, 0xFE, text = text.replace("\n", "\r\n").toByteArray(Charsets.UTF_16LE))))
        assertEquals(text, PdfTexts.lines(bytes(0xEF, 0xBB, 0xBF, text = text.toByteArray())))
        assertEquals("łŁ\n€", PdfTexts.lines(bytes(0x9B, 0x95, 0x0D, 0xA0, text = ByteArray(0))))
    }

    @Test
    fun aTitleIsOneLine() {
        assertEquals("a b", PdfTexts.text(PdfTexts.written(" a\n b ").bytes))
        assertNull(PdfTexts.text(PdfTexts.written(" \n ").bytes))
    }
}
