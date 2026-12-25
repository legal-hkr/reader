package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colors are those that Skia gives for the shader of the page view (Temp/Reader/test-data/ton.py). */
class DarkToneTest {
    private val tone = DarkTone(paper = 0x1B1B1B, ink = 0xE2E2E2)

    private fun assertNear(expected: Int, actual: Int) = assertTrue("%06X, not %06X".format(actual, expected), (0..16 step 8).all { kotlin.math.abs((expected shr it and 0xFF) - (actual shr it and 0xFF)) <= 1 })

    @Test
    fun paperAndInkChangePlaces() {
        assertNear(0x1B1B1B, tone.turned(0xFFFFFF))
        assertNear(0xE2E2E2, tone.turned(0x000000))
        val tinted = DarkTone(paper = 0x1D1B20, ink = 0xE6E0E9)
        assertNear(0x1D1B20, tinted.turned(0xFFFFFF))
        assertNear(0xE6E0E9, tinted.turned(0x000000))
    }

    @Test
    fun colorsStayTheirOwn() {
        assertNear(0xE00000, tone.turned(0xFF0000))
        assertNear(0x6E9CFD, tone.turned(0x0000FF))
        assertNear(0x7E7E7E, tone.turned(0x808080))
        assertNear(0x323232, tone.turned(0xE0E0E0))
    }

    @Test
    fun oldPaperIsPaper() {
        assertNear(0x1B1B1B, tone.turned(0xE6D8BC, white = 0xE6D8BC))
        assertNear(0x1B1B1B, tone.turned(0xF0E4C8, white = 0xE6D8BC))
        assertNear(0xE2E2E2, tone.turned(0x000000, white = 0xE6D8BC))
        // Whatever is given above the color doesn't count
        assertNear(0x1B1B1B, tone.turned(0xFFFFFFFF.toInt()))
    }

    @Test
    fun photosAreDimmed() = assertEquals(0xD96E00, DarkTone.dimmed(0xFFFF8100.toInt()))
}
