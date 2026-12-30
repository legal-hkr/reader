package sh.hnet.reader.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyNameTest {
    @Test
    fun theReceiverLearnsWhatTheFileIs() {
        assertEquals("Umowa 1.2.pdf", copyName("Umowa 1.2", DocumentFormat.PDF))
        assertEquals("Umowa.pdf", copyName("Umowa.PDF", DocumentFormat.PDF))
        assertEquals("document.pdf", copyName("", DocumentFormat.PDF))
        assertEquals("document.pdf", copyName(".pdf", DocumentFormat.PDF))
        assertEquals("Bajtek 1985.01.djvu", copyName("Bajtek 1985.01", DocumentFormat.DJVU))
        assertEquals("Bajtek.djvu", copyName("Bajtek.djv", DocumentFormat.DJVU))
        // A DjVu that was named otherwise
        assertEquals("Bajtek.pdf.djvu", copyName("Bajtek.pdf", DocumentFormat.DJVU))
    }

    @Test
    fun theNameStaysInItsFolder() {
        assertEquals("_.._a_b.pdf", copyName("../../a\\b.pdf", DocumentFormat.PDF))
        assertEquals("a_b.pdf", copyName("a\nb.pdf", DocumentFormat.PDF))
    }

    @Test
    fun aLongNameIsCutBetweenCharacters() {
        val name = copyName("ż".repeat(150) + ".pdf", DocumentFormat.PDF)
        assertEquals("ż".repeat(100) + ".pdf", name)
        assertTrue(copyName("😀".repeat(200), DocumentFormat.PDF).toByteArray().size <= 204)
    }
}
