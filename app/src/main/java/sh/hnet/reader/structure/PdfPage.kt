package sh.hnet.reader.structure

import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox

/** A page of the file: its [entry] in the tree, the part of its paper that is seen, and by how many quarters it is turned clockwise. Its own coordinates go up from the bottom, those of the screen down from the top, both across and down from 0 to 1. */
class PdfPage(val entry: PdfObject, val left: Double, val bottom: Double, val width: Double, val height: Double, val quarters: Int, val resources: PdfObject?) {
    /** A point of the page's own coordinates as it is seen. What a turned page doesn't get from a missing coordinate is null. */
    fun seen(x: Double?, y: Double?): Pair<Double?, Double?> {
        val right = x?.let { ((it - left) / width).coerceIn(0.0, 1.0) }
        val up = y?.let { ((it - bottom) / height).coerceIn(0.0, 1.0) }
        return when (quarters) {
            0 -> right to up?.let { 1 - it }
            1 -> up to right
            2 -> right?.let { 1 - it } to up
            else -> up?.let { 1 - it } to right?.let { 1 - it }
        }
    }

    /** A box of the page's own coordinates (left, bottom, right, top) as it is seen. */
    fun seen(box: DoubleArray): PageBox {
        val (x0, y0) = seen(box[0], box[1])
        val (x1, y1) = seen(box[2], box[3])
        return PageBox(minOf(x0!!, x1!!), minOf(y0!!, y1!!), maxOf(x0, x1), maxOf(y0, y1))
    }

    /** A point of the page's own coordinates as it is seen, also one that lies beside the page. */
    fun point(x: Double, y: Double): InkPoint {
        val right = (x - left) / width
        val up = (y - bottom) / height
        return when (quarters) {
            0 -> InkPoint(right, 1 - up)
            1 -> InkPoint(up, right)
            2 -> InkPoint(1 - right, up)
            else -> InkPoint(1 - up, 1 - right)
        }
    }

    /** Its size as it is seen, in points. */
    val seenWidth: Double get() = if (quarters % 2 == 0) width else height
    val seenHeight: Double get() = if (quarters % 2 == 0) height else width

    /** Whether any of a box isn't cropped off. */
    fun shows(box: DoubleArray): Boolean = box[0] < left + width && box[2] > left && box[1] < bottom + height && box[3] > bottom

    /** The other way round: where a point as it is seen is in the page's own coordinates. */
    fun placed(across: Double, down: Double): Pair<Double, Double> {
        val (right, up) = when (quarters) {
            0 -> across to 1 - down
            1 -> down to across
            2 -> 1 - across to down
            else -> 1 - down to 1 - across
        }
        return left + right * width to bottom + up * height
    }

    /** Left, bottom, right and top of a box that is seen. */
    fun placed(box: PageBox): DoubleArray {
        val (x0, y0) = placed(box.left, box.top)
        val (x1, y1) = placed(box.right, box.bottom)
        return doubleArrayOf(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
    }
}
