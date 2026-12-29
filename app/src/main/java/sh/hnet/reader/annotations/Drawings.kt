package sh.hnet.reader.annotations

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox

/** How large a page is on the screen, and one point of it: distances there are the same both ways, those in fractions of a page aren't. */
class PageScale(val width: Double, val height: Double, val point: Double)

/** The box around all points of the lines, without their width. */
val Drawing.bounds: PageBox
    get() {
        val points = lines.flatten()
        return PageBox(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }

/** A line as it is kept: without the points that lie closer than [least] to the one before, which add nothing but weight. */
fun List<InkPoint>.thinned(least: Double, on: PageScale): List<InkPoint> {
    val kept = ArrayList<InkPoint>()
    forEachIndexed { i, point ->
        val last = kept.lastOrNull()
        val isFar = last == null || hypot((point.x - last.x) * on.width, (point.y - last.y) * on.height) >= least
        if (isFar) kept += point.rounded()
        // The line ends where the finger did
        else if (i == lastIndex && kept.size > 1) kept[kept.lastIndex] = point.rounded()
    }
    return kept
}

private fun InkPoint.rounded() = InkPoint(round(x * FINE) / FINE, round(y * FINE) / FINE)

/** Whether another line in this [color] and [width] can go on with the drawing [key], as one with it. One with very many points is left as it is: it is read and drawn as a whole. */
fun Edits.goesOn(key: AnnotationKey, page: Int, color: Int, width: Double): Boolean =
    drawings.any { one -> one.key == key && key.page == page && one.color == color && one.width == width && one.lines.sumOf { it.size } < MANY_POINTS }

/** With a [line] more: in the drawing [key] if there is one, else as a new one. */
fun Edits.drawing(key: AnnotationKey, line: List<InkPoint>, color: Int, width: Double): Edits {
    val before = drawings.firstOrNull { it.key == key }
    return changing(before?.copy(lines = before.lines + listOf(line)) ?: Drawing(key, listOf(line), color, width))
}

/** Moved by a part of the page, but not out of what is [shown] of it. One that lies outside already goes no further. */
fun Drawing.movedBy(across: Double, down: Double, shown: PageBox): Drawing {
    val box = bounds
    val dx = across.coerceIn(min(0.0, shown.left - box.left), max(0.0, shown.right - box.right))
    val dy = down.coerceIn(min(0.0, shown.top - box.top), max(0.0, shown.bottom - box.bottom))
    return if (dx == 0.0 && dy == 0.0) this else copy(lines = lines.map { line -> line.map { InkPoint(it.x + dx, it.y + dy).rounded() } })
}

/** The same for a text. */
fun TextBox.movedBy(across: Double, down: Double, shown: PageBox): TextBox {
    val dx = across.coerceIn(min(0.0, shown.left - box.left), max(0.0, shown.right - box.right))
    val dy = down.coerceIn(min(0.0, shown.top - box.top), max(0.0, shown.bottom - box.bottom))
    return if (dx == 0.0 && dy == 0.0) this else copy(box = PageBox(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy))
}

/** Whether this is [old] as it was, only perhaps elsewhere on its page. */
fun TextBox.looksAs(old: TextBox): Boolean = copy(key = old.key, box = old.box) == old && abs(box.width - old.box.width) < SAME && abs(box.height - old.box.height) < SAME

/** By how much this is [old] moved; null when anything else about it is different. */
fun Drawing.movedFrom(old: Drawing): InkPoint? {
    if (color != old.color || width != old.width || lines.map { it.size } != old.lines.map { it.size }) return null
    val now = lines.flatten()
    val before = old.lines.flatten()
    val by = InkPoint(now.first().x - before.first().x, now.first().y - before.first().y)
    return by.takeIf { now.indices.all { i -> abs(now[i].x - before[i].x - by.x) < SAME && abs(now[i].y - before[i].y - by.y) < SAME } }
}

/**
 * Which lines of it a finger touches on its way from one point of the page to another, [room] beside them too; for all but drawings any of them stands for the whole.
 */
fun Annotation.linesUnder(from: InkPoint, to: InkPoint, room: Double, on: PageScale): Set<Int> {
    val a = from.on(on)
    val b = to.on(on)
    return when (this) {
        is Drawing -> {
            val reach = room + width * on.point / 2
            lines.indices.filterTo(HashSet()) { i ->
                val line = lines[i].map { it.on(on) }
                if (line.size == 1) distance(line[0], a, b) <= reach else (1..line.lastIndex).any { distance(line[it - 1], line[it], a, b) <= reach }
            }
        }
        is Highlight -> lines.crossed(a, b, room, on)
        is TextBox -> listOf(box).crossed(a, b, room, on)
        is ForeignMark -> boxes.crossed(a, b, room, on)
    }
}

/** With what the eraser has touched gone: [touched] lines of drawings, and all else whole. [present]: the annotations as they are now. */
fun Edits.erasing(touched: Map<AnnotationKey, Set<Int>>, present: List<Annotation>): Edits = present.fold(this) { edits, one ->
    val lines = touched[one.key]
    if (lines.isNullOrEmpty()) return@fold edits
    val rest = (one as? Drawing)?.run { copy(lines = this.lines.filterIndexed { i, _ -> i !in lines }) }
    if (rest == null || rest.lines.isEmpty()) edits.removing(one.key) else edits.changing(rest)
}

private fun InkPoint.on(page: PageScale) = InkPoint(x * page.width, y * page.height)

private fun List<PageBox>.crossed(a: InkPoint, b: InkPoint, room: Double, on: PageScale): Set<Int> =
    indices.filterTo(HashSet()) { i -> this[i].let { crosses(a, b, it.left * on.width - room, it.top * on.height - room, it.right * on.width + room, it.bottom * on.height + room) } }

/** Whether the way from [a] to [b] has any part in a box: what is left of it after each edge. */
private fun crosses(a: InkPoint, b: InkPoint, left: Double, top: Double, right: Double, bottom: Double): Boolean {
    var from = 0.0
    var until = 1.0
    fun cut(at: Double, step: Double, low: Double, high: Double) {
        if (step == 0.0) {
            if (at < low || at > high) until = -1.0
            return
        }
        val one = (low - at) / step
        val other = (high - at) / step
        from = max(from, min(one, other))
        until = min(until, max(one, other))
    }
    cut(a.x, b.x - a.x, left, right)
    cut(a.y, b.y - a.y, top, bottom)
    return from <= until
}

private fun distance(point: InkPoint, a: InkPoint, b: InkPoint): Double {
    val x = b.x - a.x
    val y = b.y - a.y
    val length = x * x + y * y
    val part = if (length == 0.0) 0.0 else (((point.x - a.x) * x + (point.y - a.y) * y) / length).coerceIn(0.0, 1.0)
    return hypot(point.x - a.x - part * x, point.y - a.y - part * y)
}

/** Between two straight pieces: none where they cross, else that of the nearest end. */
private fun distance(a: InkPoint, b: InkPoint, c: InkPoint, d: InkPoint): Double {
    fun side(from: InkPoint, to: InkPoint, point: InkPoint) = (to.x - from.x) * (point.y - from.y) - (to.y - from.y) * (point.x - from.x)
    if (side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0) return 0.0
    return minOf(distance(a, c, d), distance(b, c, d), min(distance(c, a, b), distance(d, a, b)))
}

private const val MANY_POINTS = 20_000

/** Points are kept to a millionth of the page. */
private const val FINE = 1_000_000.0

/** Less than that is a matter of rounding. */
private const val SAME = 0.00001
