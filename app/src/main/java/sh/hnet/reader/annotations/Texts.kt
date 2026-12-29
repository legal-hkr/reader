package sh.hnet.reader.annotations

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.TEXT_UNITS

/** A page as texts are laid on it: its size in points, and the [room] they have on it. */
class TextPage(val width: Double, val height: Double, val room: PageBox = PageBox(0.0, 0.0, 1.0, 1.0)) {
    val unitsAcross: Double get() = width * TEXT_UNITS
    val unitsDown: Double get() = height * TEXT_UNITS
}

/** How much room the lines of a text take, in [TEXT_UNITS] as all that follows. */
data class TextExtent(val width: Int, val height: Int)

/** Lays out a text in letters of a size, in lines no wider than the last number says. */
typealias TextMeasure = (text: String, size: Double, width: Int) -> TextExtent

/** What stays free around the letters of a text on each side. */
fun textMargin(size: Double): Int = (size * TEXT_UNITS * MARGIN).roundToInt()

/** How wide the lines of a text are at most: as its box says when that was set by hand, else up to the edge of the page. */
fun TextBox.longestLine(page: TextPage): Int = if (isFixed) lineIn(page) else floor((page.room.right - startOn(page)) * page.unitsAcross + ROUNDING).toInt() - 2 * textMargin(size)

/** How wide the lines are in the box as it is. */
fun TextBox.lineIn(page: TextPage): Int = ((box.right - box.left) * page.unitsAcross).roundToInt().minus(2 * textMargin(size)).coerceAtLeast(1)

/** Where the box begins: so far from the edge that a few letters have room before it. */
private fun TextBox.startOn(page: TextPage): Double = if (isFixed) box.left else min(box.left, page.room.right - leastWidth(page)).coerceAtLeast(page.room.left)

private fun TextBox.leastWidth(page: TextPage): Double = ((size * TEXT_UNITS * LEAST_LETTERS).roundToInt() + 2 * textMargin(size)) / page.unitsAcross

/** The box this text needs, from the upper left corner of the one it has (LOGIKA §5i, T5): it goes up only at the bottom of the page. */
fun TextBox.laidOut(page: TextPage, measure: TextMeasure): TextBox {
    val margins = 2 * textMargin(size)
    val left = startOn(page)
    val longest = longestLine(page)
    val taken = measure(text, size, longest)
    // An empty one has to be seen as well
    val line = if (isFixed) longest else if (text.isEmpty()) (2 * size * TEXT_UNITS).roundToInt() else taken.width
    val high = (taken.height + margins) / page.unitsDown
    val top = min(box.top, page.room.bottom - high).coerceAtLeast(page.room.top)
    return copy(box = PageBox(left, top, left + (line + margins) / page.unitsAcross, top + high))
}

/** With its left or right [edge] set by hand somewhere else (LOGIKA §5i, T7). */
fun TextBox.widenedTo(edge: Double, isLeft: Boolean, page: TextPage, measure: TextMeasure): TextBox {
    val least = leastWidth(page)
    val next = if (isLeft) box.copy(left = min(edge.coerceAtLeast(page.room.left), box.right - least)) else box.copy(right = max(edge.coerceAtMost(page.room.right), box.left + least))
    return copy(box = next, isFixed = true).laidOut(page, measure)
}

/** What was typed as it is kept: without the empty end, and without signs that are none (half a character, controls), which a file can't tell. */
fun cleanText(typed: CharSequence): String {
    val text = typed.toString().replace("\r\n", "\n").replace('\r', '\n')
    return buildString(text.length) {
        text.forEachIndexed { i, sign ->
            val isWhole = when {
                sign.isHighSurrogate() -> text.getOrNull(i + 1)?.isLowSurrogate() == true
                sign.isLowSurrogate() -> text.getOrNull(i - 1)?.isHighSurrogate() == true
                else -> sign == '\n' || sign == '\t' || !sign.isISOControl()
            }
            if (isWhole) append(sign)
        }
    }.trimEnd()
}

/** The margin, as a part of the letters' size. */
private const val MARGIN = 0.25

/** No text is made narrower than so many of its letters. */
private const val LEAST_LETTERS = 3

/** So much of a unit is a matter of rounding. */
private const val ROUNDING = 0.01
