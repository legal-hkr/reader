package sh.hnet.reader.pages

import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How a page looks on dark paper (LOGIKA §5d, C2): white becomes [paper], black becomes [ink], and what lies between is turned over by its lightness as the eye sees it (Oklab), so that a red heading stays red. The same as what the shader of the page view does with a picture, for a single color. Colors are 0xRRGGBB; what is above that is left out.
 */
class DarkTone(paper: Int, ink: Int) {
    /** Lightness and the two axes of color, as the shader takes them. */
    val paper: DoubleArray = lab(linear(paper))
    val ink: DoubleArray = lab(linear(ink))

    /** [color] turned over, on a page whose own paper is [white]. */
    fun turned(color: Int, white: Int = WHITE): Int {
        val light = linear(color)
        val own = linear(white)
        val from = lab(DoubleArray(3) { (light[it] / own[it].coerceAtLeast(DARKEST_WHITE)).coerceAtMost(1.0) })
        // Lighter in the middle than turned over straight: gray and red print would sink into the dark paper
        val part = from[0] * sqrt(from[0])
        fun at(chroma: Double) = rgb(DoubleArray(3) { ink[it] + (paper[it] - ink[it]) * part + if (it == 0) 0.0 else from[it] * chroma })
        // As much of the color as the screen can show at this lightness
        var most = 1.0
        if (!at(1.0).isShown()) {
            var low = 0.0
            var high = 1.0
            repeat(STEPS) {
                val middle = (low + high) / 2
                if (at(middle).isShown()) low = middle else high = middle
            }
            most = low
        }
        return packed(at(most))
    }

    private fun DoubleArray.isShown(): Boolean = all { it >= -ROOM && it <= 1 + ROOM }

    companion object {
        const val WHITE = 0xFFFFFF

        /** What is left of the light of a photo, which isn't turned over. */
        const val DIMMED = 0.85f

        // Also in the shader: both have to give the same colors
        private const val STEPS = 6
        private const val ROOM = 0.001
        private const val DARKEST_WHITE = 0.05

        /** A photo's color, dimmed. */
        fun dimmed(color: Int): Int = (0..2).fold(0) { all, i -> all shl 8 or ((color shr (16 - 8 * i) and 0xFF) * DIMMED).roundToInt() }

        fun linear(color: Int): DoubleArray = DoubleArray(3) {
            val part = (color shr (16 - 8 * it) and 0xFF) / 255.0
            if (part <= 0.04045) part / 12.92 else ((part + 0.055) / 1.055).pow(2.4)
        }

        private fun packed(light: DoubleArray): Int = light.fold(0) { all, value ->
            val part = value.coerceIn(0.0, 1.0)
            all shl 8 or ((if (part <= 0.0031308) part * 12.92 else 1.055 * part.pow(1 / 2.4) - 0.055) * 255).roundToInt()
        }

        // Björn Ottosson's Oklab

        private fun lab(rgb: DoubleArray): DoubleArray {
            val (r, g, b) = rgb
            val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            return doubleArrayOf(
                0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
            )
        }

        private fun rgb(lab: DoubleArray): DoubleArray {
            val l = (lab[0] + 0.3963377774 * lab[1] + 0.2158037573 * lab[2]).pow(3)
            val m = (lab[0] - 0.1055613458 * lab[1] - 0.0638541728 * lab[2]).pow(3)
            val s = (lab[0] - 0.0894841775 * lab[1] - 1.2914855480 * lab[2]).pow(3)
            return doubleArrayOf(
                4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
            )
        }
    }
}
