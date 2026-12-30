package sh.hnet.reader.djvu

/** Opaque black: what a letter is when the file doesn't say, and what makes any color opaque. */
internal const val BLACK = 0xFF shl 24

/** The colors of a page's shapes (specification, 8.3.10): which of the [colors], opaque 0xFFRRGGBB, each shape has, in the order of the shapes. */
internal class Palette(private val colors: IntArray, private val indexes: IntArray) {
    /** Black when the file doesn't say. */
    fun color(shape: Int): Int = colors.getOrElse(indexes.getOrElse(shape) { 0 }) { BLACK }

    fun map(change: (Int) -> Int) = Palette(IntArray(colors.size) { change(colors[it]) }, indexes)

    companion object {
        fun read(chunk: ByteArray): Palette {
            if (chunk.size < 3) throw DjvuFormatException("An empty palette")
            val count = chunk.unsigned16(1)
            val after = 3 + 3 * count
            if (chunk.size < after) throw DjvuFormatException("The palette ended too early")
            val colors = IntArray(count) { BLACK or (chunk.unsigned(5 + 3 * it) shl 16) or (chunk.unsigned(4 + 3 * it) shl 8) or chunk.unsigned(3 + 3 * it) }
            if (chunk.unsigned(0) and 0x80 == 0 || chunk.size < after + 3) return Palette(colors, IntArray(0))
            val shapes = chunk.unsigned(after) shl 16 or (chunk.unsigned(after + 1) shl 8) or chunk.unsigned(after + 2)
            val packed = Bzz.unpack(chunk, after + 3, most = 2 * shapes)
            return Palette(colors, IntArray(packed.size / 2) { packed.unsigned16(2 * it) })
        }
    }
}
