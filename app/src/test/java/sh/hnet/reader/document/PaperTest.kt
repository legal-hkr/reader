package sh.hnet.reader.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaperTest {
    @Test
    fun namesTheKnownPapersEitherWayUp() {
        assertEquals(listOf("A4", "210 × 297 mm"), Paper.describe(PageSize(595, 842)))
        assertEquals(listOf("A4", "297 × 210 mm"), Paper.describe(PageSize(842, 595)))
        assertEquals(listOf("Letter", "216 × 279 mm"), Paper.describe(PageSize(612, 792)))
        assertEquals(listOf("100 × 3000 mm"), Paper.describe(PageSize(283, 8504)))
        assertEquals(listOf("A4", "210 × 297 mm"), Paper.describe(PageSize(2480, 3508, 300)))
        assertNull(Paper.describe(PageSize(0, 0)))
    }
}
