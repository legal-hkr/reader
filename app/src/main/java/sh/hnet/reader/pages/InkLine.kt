package sh.hnet.reader.pages

import kotlinx.serialization.Serializable

/** A point of a page, in fractions of its width and height as it is seen. */
@Serializable
data class InkPoint(val x: Double, val y: Double)

/** Follows a line drawn by hand the way it is drawn, on the screen and in the file. A smooth one goes through the middles between its points, bent by the points themselves; another program's [isStraight], from point to point, as it may be a figure with corners. A line of one point is a dot. */
inline fun List<InkPoint>.follow(isStraight: Boolean, begin: (InkPoint) -> Unit, bend: (by: InkPoint, to: InkPoint) -> Unit, straight: (InkPoint) -> Unit) {
    if (isEmpty()) return
    begin(first())
    for (i in 1 until lastIndex) if (isStraight) straight(this[i]) else bend(this[i], InkPoint((this[i].x + this[i + 1].x) / 2, (this[i].y + this[i + 1].y) / 2))
    straight(last())
}
