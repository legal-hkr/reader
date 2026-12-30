package sh.hnet.reader.djvu

/** A letter or another black shape: a bit for each pixel, the rows from the top down, each begun in a word of its own. The highest bit is the leftmost pixel. */
internal class Shape(val width: Int, val height: Int) {
    /** Words in a row. */
    val stride: Int = (width + 31) / 32
    val bits = IntArray(stride * height)

    /** About how much memory it takes. */
    val bytes: Long get() = bytes(width, height)

    operator fun get(x: Int, y: Int): Boolean = bits[y * stride + (x shr 5)] shl (x and 31) < 0

    /** Makes the pixels of row [y] from [from] to before [until] black. */
    fun fill(from: Int, until: Int, y: Int) {
        if (until <= from) return
        val first = y * stride + (from shr 5)
        val last = y * stride + (until - 1 shr 5)
        val head = -1 ushr (from and 31)
        val tail = -1 shl 31 - (until - 1 and 31)
        if (first == last) {
            bits[first] = bits[first] or (head and tail)
        } else {
            bits[first] = bits[first] or head
            for (i in first + 1 until last) bits[i] = -1
            bits[last] = bits[last] or tail
        }
    }

    companion object {
        fun bytes(width: Int, height: Int): Long = 64 + 4L * ((width + 31) / 32) * height
    }
}

/** A shape's place on the page, from the page's top left corner. */
internal class Blit(val shape: Shape, val left: Int, val top: Int)

/** A shape later ones can be like, without its empty edges; [width] and [height] are from before they were cut off. */
internal class Model(val shape: Shape, val width: Int, val height: Int)

/** The black part of a page: its shapes in the order they were put down, which is also the order of their colors. */
internal class Mask(val width: Int, val height: Int, val blits: List<Blit>) {
    /** About how much memory it takes: a shape may stand in many places. */
    val bytes: Long get() = blits.size * 24L + blits.mapTo(HashSet()) { it.shape }.sumOf { it.bytes }

    companion object {
        /** An A0 sheet at 400 dots per inch has 250 million. */
        const val MOST_PIXELS = 400_000_000L
    }
}
