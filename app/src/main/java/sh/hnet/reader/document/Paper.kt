package sh.hnet.reader.document

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A page's size as people know it: "A4, 210 × 297 mm", or only the measures. */
object Paper {
    private val KNOWN = listOf("A3" to (297 to 420), "A4" to (210 to 297), "A5" to (148 to 210), "A6" to (105 to 148), "B5" to (176 to 250), "Letter" to (216 to 279), "Legal" to (216 to 356))

    /** Null for a page without a size. [size] is in points, 72 to an inch. */
    fun describe(size: PageSize): String? {
        if (size.width <= 0 || size.height <= 0) return null
        val width = (size.width * 25.4 / 72).roundToInt()
        val height = (size.height * 25.4 / 72).roundToInt()
        val name = KNOWN.firstOrNull { (_, paper) -> abs(min(width, height) - paper.first) <= 2 && abs(max(width, height) - paper.second) <= 2 }?.first
        return listOfNotNull(name, "$width × $height mm").joinToString(", ")
    }
}
