package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WayBackTest {
    private val way = WayBack()

    private fun step(page: Int) = WayBack.Step(Place(page, 0.3, 0.0, 1.5), sideways = false)

    @Test
    fun onlyTheLastJumpCounts() {
        assertNull(way.last)
        way.left(step(3), landing = 40)
        way.left(step(41), landing = 90)
        assertEquals(step(41), way.last)
        way.forget()
        assertNull(way.last)
    }

    @Test
    fun isForgottenWhenTheReaderGoesOn() {
        way.left(step(3), landing = 40)
        way.readAt(42)
        way.readAt(38)
        assertEquals(step(3), way.last)
        way.readAt(43)
        assertNull(way.last)
    }
}
