package sh.hnet.reader.annotations

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import sh.hnet.reader.pages.PageBox

/**
 * With a stroke of the highlighter over [lines] of a [page]. No place is highlighted twice: over highlights of the same [color] it makes one of them and itself, those of another color give way where it lies. A highlight with a note is never lost: covered whole, it takes the stroke's color.
 *
 * @param present The highlights of the page that can be changed, as they are now
 */
fun Edits.marking(page: Int, lines: List<PageBox>, color: Int, present: List<Highlight>): Edits {
    if (lines.isEmpty()) return this
    var edits = this
    val joined = ArrayList<Highlight>()
    for (one in present) {
        if (one.color.isLike(color)) {
            if (one.lines.any { line -> lines.any { it.meets(line) } }) joined += one
            continue
        }
        val rest = one.lines.without(lines)
        when {
            rest == one.lines -> Unit
            rest.isNotEmpty() -> edits = edits.changing(one.copy(lines = rest))
            one.hasNote -> joined += one
            else -> edits = edits.removing(one.key)
        }
    }
    // The one that goes on as all of them: best one with a note, else one of the file
    val kept = joined.firstOrNull { it.hasNote } ?: joined.firstOrNull { it.key.place != null } ?: joined.firstOrNull() ?: return edits.adding(page, lines, color)
    var whole = kept.lines
    for (one in joined) {
        if (one === kept) continue
        if (one.hasNote) {
            // Only one note has room in a highlight: this one stays by itself, beside the stroke
            if (!one.color.isLike(color)) edits = edits.changing(one.copy(color = color))
        } else {
            whole = whole.joinedWith(one.lines)
            edits = edits.removing(one.key)
        }
    }
    whole = whole.joinedWith(lines)
    val others = joined.filter { it !== kept && it.hasNote }.flatMap { it.lines }
    val now = kept.copy(lines = whole.without(others).ifEmpty { whole }, color = if (kept.color.isLike(color)) kept.color else color)
    return if (now == kept) edits else edits.changing(now)
}

/** What is left of these lines where [others] don't lie on them. */
fun List<PageBox>.without(others: List<PageBox>): List<PageBox> = flatMap { line ->
    others.filter { it.isInLineWith(line) }.fold(listOf(line)) { parts, other ->
        parts.flatMap { part ->
            // Hardly touched, or beside it
            if (min(part.right, other.right) - max(part.left, other.left) < LEAST) listOf(part)
            else listOf(part.copy(right = min(part.right, other.left)), part.copy(left = max(part.left, other.right))).filter { it.right - it.left >= LEAST }
        }
    }
}

/** With [more], where each line takes in what it meets and keeps its height. */
private fun List<PageBox>.joinedWith(more: List<PageBox>): List<PageBox> = more.fold(this) { lines, line ->
    val met = lines.filter { it.meets(line) }
    val first = met.firstOrNull() ?: return@fold lines + line
    val whole = first.copy(left = min(line.left, met.minOf { it.left }), right = max(line.right, met.maxOf { it.right }))
    lines.mapNotNull { if (it === first) whole else it.takeIf { one -> met.none { it === one } } }
}

private fun PageBox.meets(other: PageBox) = isInLineWith(other) && min(right, other.right) - max(left, other.left) > -LEAST

/** Neighboring lines may overlap a little, and on a page without text nobody marks the same line twice at quite the same height. */
private fun PageBox.isInLineWith(other: PageBox) = min(bottom, other.bottom) - max(top, other.top) >= max(bottom - top, other.bottom - other.top) / 2

/** Other programs round the parts of a color in their own way. */
private fun Int.isLike(other: Int) = listOf(16, 8, 0).all { abs((this shr it and 0xFF) - (other shr it and 0xFF)) <= SAME_PART }

private const val SAME_PART = 4

/** Of the page's width: less than a letter. */
private const val LEAST = 0.002
