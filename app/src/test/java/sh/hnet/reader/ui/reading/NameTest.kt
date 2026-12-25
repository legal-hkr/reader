package sh.hnet.reader.ui.reading

import org.junit.Assert.assertEquals
import org.junit.Test

class NameTest {
    @Test
    fun onlyTheExtensionGoes() {
        assertEquals("Report 1.2", ReadingViewModel.withoutExtension("Report 1.2.pdf"))
        assertEquals("Report 1.2", ReadingViewModel.withoutExtension("Report 1.2"))
        assertEquals("Faktura nr. 5", ReadingViewModel.withoutExtension("Faktura nr. 5.PDF"))
        assertEquals(".pdf", ReadingViewModel.withoutExtension(".pdf"))
    }
}
