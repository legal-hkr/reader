package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.Taps.Tap

class TapsTest {
    private val taps = Taps(300, 100f)

    private fun tap(time: Long, x: Float = 50f, y: Float = 50f, stopped: Boolean = false): Tap {
        taps.pressed(time, x, y)
        return taps.lifted(time + 60, x, y, stopped)
    }

    @Test
    fun twoQuickTapsInOnePlaceAreADoubleTap() {
        assertEquals(Tap.FIRST, tap(1000))
        // 290 ms from lifting to pressing again
        assertEquals(Tap.DOUBLE, tap(1350, 80f, 60f))
        // The third one starts over
        assertEquals(Tap.FIRST, tap(1500, 80f, 60f))
    }

    @Test
    fun slowOrDistantTapsAreTwoTaps() {
        tap(1000)
        assertEquals(Tap.FIRST, tap(1361))
        assertEquals(Tap.FIRST, tap(1500, x = 500f))
    }

    @Test
    fun stoppingAFlingIsNoTap() {
        assertEquals(Tap.NONE, tap(1000, stopped = true))
        assertEquals(Tap.FIRST, tap(1100))
    }

    @Test
    fun theSecondTapOnALinkRepeatsTheFirst() {
        assertFalse(taps.repeats(900, 50f, 50f))
        taps.followed(1000, 50f, 50f)
        assertTrue(taps.repeats(1200, 60f, 50f))
        assertEquals(Tap.NONE, tap(1200, stopped = true))
        // Once only, and neither later nor elsewhere
        assertFalse(taps.repeats(1250, 50f, 50f))
        taps.followed(2000, 50f, 50f)
        assertFalse(taps.repeats(2400, 50f, 50f))
        taps.followed(3000, 50f, 50f)
        assertFalse(taps.repeats(3100, 500f, 50f))
        assertEquals(Tap.FIRST, tap(3100, x = 500f))
    }

    @Test
    fun aDragRightAfterATapLeavesItATap() {
        tap(1000)
        assertTrue(taps.pressed(1200, 50f, 50f))
        assertTrue(taps.interrupted())
        assertFalse(taps.interrupted())
        assertEquals(Tap.FIRST, tap(1300))
    }
}
