package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JumpTest {
    private val frame = Frame(1280, 2856, 300, 400, 24.0)
    private val document = PageLayout.of(500, 1.4142)
    private val start = Viewport.at(document, frame, Place(20, 0.4, 0.0, 1.0))

    private fun top(page: Int) = Viewport.at(document, frame, start.topOf(page)).y

    @Test
    fun withinAScreenItScrollsAllTheWay() {
        for (page in listOf(20, 21)) {
            val jump = Jump(start, page)
            assertFalse(jump.isFar)
            assertEquals(start.y, jump.at(document, 0.0).y, 1e-6)
            assertEquals((start.y + top(page)) / 2, jump.at(document, 0.5).y, 1e-6)
            assertEquals(top(page), jump.at(document, 1.0).y, 1e-6)
        }
    }

    @Test
    fun furtherItComesInFromTheSideItCameFrom() {
        val reach = frame.height / 3.0
        for (page in listOf(30, 300, 498)) {
            val jump = Jump(start, page)
            assertTrue(jump.isFar)
            assertEquals(top(page) - reach, jump.at(document, 0.0).y, 1e-6)
            assertEquals(top(page), jump.at(document, 1.0).y, 1e-6)
        }
        val back = Jump(start, 0)
        assertEquals(reach, back.at(document, 0.0).y, 1e-6)
        assertEquals(0.0, back.at(document, 1.0).y, 0.0)
    }

    @Test
    fun endsAtThePageWhenSizesAreReadOnTheWay() {
        val later = document.with(mapOf(5 to 3.0, 298 to 0.5, 299 to 0.7, 300 to 1.0))
        assertEquals(frame.top + frame.gap, Jump(start, 300).at(later, 1.0).rect(300).top.toDouble(), 1.0)
    }
}
