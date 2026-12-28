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
    fun theZoomGoesWithTheWidthOfThePages() {
        way.dropZoom()
        way.left(step(3), landing = 40)
        way.dropZoom()
        assertEquals(Place(3, 0.3, 0.0, 1.0), way.last?.place)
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

    @Test
    fun triesFromTheStripAreOneJump() {
        way.tried(step(3), landing = 40)
        // Read on for a while, then tried again
        way.readAt(50)
        way.tried(step(50), landing = 90)
        assertEquals(step(3), way.last)
        way.readAt(95)
        way.triesOver(95)
        way.readAt(97)
        assertEquals(step(3), way.last)
        way.readAt(98)
        assertNull(way.last)
        // The next search is another jump
        way.tried(step(98), landing = 10)
        way.triesOver(10)
        way.tried(step(10), landing = 20)
        assertEquals(step(10), way.last)
    }

    @Test
    fun aLinkFollowedBetweenTriesIsTheLastJump() {
        way.tried(step(3), landing = 40)
        way.left(step(40), landing = 60)
        assertEquals(step(40), way.last)
        way.tried(step(60), landing = 70)
        assertEquals(step(60), way.last)
        // Closing the strip without having tried anything changes nothing
        way.triesOver(70)
        way.left(step(70), landing = 5)
        way.triesOver(9)
        way.readAt(9)
        assertNull(way.last)
    }
}
