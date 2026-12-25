package sh.hnet.reader.pages

/** A point of the document that something leads to: [down] of the height of [page] and [across] its width, both from 0 to 1 as the page is seen. [across] is null when it isn't said. */
data class Spot(val page: Int, val down: Double = 0.0, val across: Double? = null) {
    /** Orders the points by where they are in the document. */
    val position: Double get() = page + down.coerceIn(0.0, 1.0)
}
