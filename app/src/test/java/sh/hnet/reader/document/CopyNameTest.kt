package sh.hnet.reader.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyNameTest {
    @Test
    fun theReceiverLearnsWhatTheFileIs() {
        assertEquals("Umowa 1.2.pdf", copyName("Umowa 1.2"))
        assertEquals("Umowa.pdf", copyName("Umowa.PDF"))
        assertEquals("document.pdf", copyName(""))
        assertEquals("document.pdf", copyName(".pdf"))
    }

    @Test
    fun theNameStaysInItsFolder() {
        assertEquals("_.._a_b.pdf", copyName("../../a\\b.pdf"))
        assertEquals("a_b.pdf", copyName("a\nb.pdf"))
    }

    @Test
    fun aLongNameIsCutBetweenCharacters() {
        val name = copyName("ż".repeat(150) + ".pdf")
        assertEquals("ż".repeat(100) + ".pdf", name)
        assertTrue(copyName("😀".repeat(200)).toByteArray().size <= 204)
    }
}
