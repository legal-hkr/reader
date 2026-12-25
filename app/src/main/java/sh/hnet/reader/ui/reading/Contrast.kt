package sh.hnet.reader.ui.reading

import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.ln

/** Which of the [candidates] is seen best over everything that lies [beneath], all given as luminances from 0 to 1: the one whose weakest contrast is the strongest. */
fun clearest(candidates: List<Float>, beneath: List<Float>): Int = candidates.indices.maxBy { index -> beneath.minOfOrNull { contrast(candidates[index], it) } ?: 0f }

/** WCAG's contrast of two luminances, from 1 to 21. */
fun contrast(one: Float, other: Float): Float = (maxOf(one, other) + 0.05f) / (minOf(one, other) + 0.05f)

/** A mark laid over print: its color, and how it is laid so that the print shows through. */
data class Mark(val color: Color, val blend: BlendMode)

/**
 * The mark for words printed on [paper]. The document has its own colors, the same in both themes, so the theme's can't be taken as they are: on light paper the mark darkens it and dark print stays as it is, on dark paper it lightens it and light print stays. Of the [roles] the one is taken that comes out nearest to a mark that is well seen and still leaves the words readable; of equal ones the first.
 */
fun markOn(paper: Color, roles: List<Color>): Mark {
    val light = contrast(paper.luminance(), 0f) >= contrast(paper.luminance(), 1f)
    val color = roles.minBy { abs(ln(contrast(laidOn(paper, it, light).luminance(), paper.luminance()) / MARK_CONTRAST)) }
    return Mark(color, if (light) BlendMode.Multiply else BlendMode.Screen)
}

/** What [BlendMode.Multiply] and [BlendMode.Screen] make of two colors. */
internal fun laidOn(paper: Color, mark: Color, light: Boolean): Color {
    fun blend(one: Float, other: Float) = if (light) one * other else 1 - (1 - one) * (1 - other)
    return Color(blend(paper.red, mark.red), blend(paper.green, mark.green), blend(paper.blue, mark.blue))
}

private const val MARK_CONTRAST = 1.7f
