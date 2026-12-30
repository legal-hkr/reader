package sh.hnet.reader.djvu

/**
 * Reads the black part of a page packed as a fax does it, ITU-T T.6 (specification, 8.3.15): each row says where its colors change, measured from the changes in the row above.
 */
internal class FaxDecoder private constructor(private val data: ByteArray, private var at: Int, private val end: Int, private val width: Int) {
    private var held = 0L
    private var bits = 0

    /** Where the colors change in the row above and in this one, white first; the width closes each. */
    private var above = IntArray(width + 4) { width }
    private var row = IntArray(width + 4)

    // In the row being read: how many changes there are, the place reached, the color there, and the next change above it to the other one
    private var count = 0
    private var a = 0
    private var color = 0
    private var b = 0

    private fun look(count: Int): Int {
        while (bits < count) {
            held = held shl 8 or (if (at < end) data.unsigned(at) else 0).toLong()
            if (at++ > end + 8) throw DjvuFormatException("The rows ended too early")
            bits += 8
        }
        return (held shr bits - count).toInt() and (1 shl count) - 1
    }

    private fun skip(count: Int) {
        bits -= count
        held = held and (1L shl bits) - 1
    }

    /** How long the next part of a row is: any number of long codes, then a short one. */
    private fun length(codes: ShortArray): Int {
        var length = 0
        while (true) {
            val code = codes[look(LONGEST)].toInt()
            if (code == 0) throw DjvuFormatException("Not the length of a part of a row")
            skip(code and 15)
            val number = code shr 4
            if (number < 64) return length + number
            length += 64 * (number - 63)
            if (length > width) throw DjvuFormatException("A row too long")
        }
    }

    /** Reads up to [rows] rows, those of the color [black] being the black ones. */
    private fun shape(rows: Int, black: Int): Shape {
        val shape = Shape(width, rows)
        for (y in 0 until rows) {
            if (!readRow()) break
            var x = 0
            var color = 0
            var i = 0
            while (x < width) {
                val until = row[i++]
                if (color == black) shape.fill(x, until, y)
                x = until
                color = color xor 1
            }
            val free = above
            above = row
            row = free
        }
        return shape
    }

    /** Returns false at the end of the page. */
    private fun readRow(): Boolean {
        count = 0
        a = 0
        color = 0
        b = 0
        while (a < width) {
            val b1 = above[b]
            when {
                look(1) == 1 -> { skip(1); change(b1) }
                look(3) == 0b011 -> { skip(3); change(b1 + 1) }
                look(3) == 0b010 -> { skip(3); change(b1 - 1) }
                look(3) == 0b001 -> {
                    skip(3)
                    val first = length(if (color == 0) WHITE else BLACK)
                    val second = length(if (color == 0) BLACK else WHITE)
                    change(a + first)
                    change(a + second)
                }
                look(4) == 0b0001 -> {
                    skip(4)
                    // The color goes on under the next change above
                    a = if (b1 < width) above[b + 1] else width
                    while (above[b] <= a && above[b] < width) b += 2
                    if (a >= width) row[count++] = width
                }
                look(6) == 0b000011 -> { skip(6); change(b1 + 2) }
                look(6) == 0b000010 -> { skip(6); change(b1 - 2) }
                look(7) == 0b0000011 -> { skip(7); change(b1 + 3) }
                look(7) == 0b0000010 -> { skip(7); change(b1 - 3) }
                // The end of the page
                else -> return false
            }
            if (count > width) break
        }
        for (i in count until minOf(count + 4, row.size)) row[i] = width
        return true
    }

    private fun change(at: Int) {
        if (at < a || at > width) throw DjvuFormatException("A row that goes back")
        row[count++] = at
        a = at
        color = color xor 1
        // The changes above go by turns, so the next one to this color is a neighbor
        b = if (b > 0) b - 1 else 1
        while (above[b] <= a && above[b] < width) b += 2
    }

    companion object {
        private const val LONGEST = 13
        private const val STRIPE = 256

        fun read(chunk: ByteArray): Mask {
            if (chunk.size < 8 || chunk[0] != 'M'.code.toByte() || chunk[1] != 'M'.code.toByte() || chunk[2] != 'R'.code.toByte()) throw DjvuFormatException("Not the rows of a fax")
            val flags = chunk.unsigned(3)
            val width = chunk.unsigned16(4)
            val height = chunk.unsigned16(6)
            if (width == 0 || height == 0 || width.toLong() * height > Mask.MOST_PIXELS) throw DjvuFormatException("A page of $width × $height")
            val black = if (flags and 1 != 0) 0 else 1
            val blits = ArrayList<Blit>()
            try {
                if (flags and 2 == 0) {
                    val decoder = FaxDecoder(chunk, 8, chunk.size, width)
                    for (top in 0 until height step STRIPE) blits += Blit(decoder.shape(minOf(STRIPE, height - top), black), 0, top)
                } else {
                    if (chunk.size < 10) throw DjvuFormatException("The rows ended too early")
                    val rows = chunk.unsigned16(8)
                    if (rows == 0) throw DjvuFormatException("Stripes without rows")
                    var at = 10
                    for (top in 0 until height step rows) {
                        if (at + 4 > chunk.size) break
                        val size = chunk.unsigned32(at)
                        at += 4
                        val end = minOf(at + size, chunk.size.toLong()).toInt()
                        val decoder = FaxDecoder(chunk, at, end, width)
                        blits += Blit(decoder.shape(minOf(rows, height - top), black), 0, top)
                        at = end
                    }
                }
            } catch (e: DjvuFormatException) {
                if (blits.isEmpty()) throw e
            }
            return Mask(width, height, blits)
        }

        /** For each 13 bits the code they begin with: its length in the lowest four, above them how long a part of a row it stands for, the long ones numbered on after the 64 short ones. */
        private fun codes(own: String): ShortArray {
            val codes = ShortArray(1 shl LONGEST)
            (own.trim() + " " + LONG.trim()).split(Regex("\\s+")).forEachIndexed { index, code ->
                val free = LONGEST - code.length
                val from = code.toInt(2) shl free
                for (i in from until from + (1 shl free)) codes[i] = (index shl 4 or code.length).toShort()
            }
            return codes
        }

        private val LONG = """
            00000001000 00000001100 00000001101 000000010010 000000010011 000000010100 000000010101 000000010110 000000010111 000000011100 000000011101 000000011110 000000011111
        """

        private val WHITE = codes(
            """
            00110101 000111 0111 1000 1011 1100 1110 1111 10011 10100 00111 01000 001000 000011 110100 110101
            101010 101011 0100111 0001100 0001000 0010111 0000011 0000100 0101000 0101011 0010011 0100100 0011000 00000010 00000011 00011010
            00011011 00010010 00010011 00010100 00010101 00010110 00010111 00101000 00101001 00101010 00101011 00101100 00101101 00000100 00000101 00001010
            00001011 01010010 01010011 01010100 01010101 00100100 00100101 01011000 01011001 01011010 01011011 01001010 01001011 00110010 00110011 00110100
            11011 10010 010111 0110111 00110110 00110111 01100100 01100101 01101000 01100111 011001100 011001101 011010010 011010011 011010100 011010101
            011010110 011010111 011011000 011011001 011011010 011011011 010011000 010011001 010011010 011000 010011011
            """,
        )

        private val BLACK = codes(
            """
            0000110111 010 11 10 011 0011 0010 00011 000101 000100 0000100 0000101 0000111 00000100 00000111 000011000
            0000010111 0000011000 0000001000 00001100111 00001101000 00001101100 00000110111 00000101000 00000010111 00000011000 000011001010 000011001011 000011001100 000011001101 000001101000 000001101001
            000001101010 000001101011 000011010010 000011010011 000011010100 000011010101 000011010110 000011010111 000001101100 000001101101 000011011010 000011011011 000001010100 000001010101 000001010110 000001010111
            000001100100 000001100101 000001010010 000001010011 000000100100 000000110111 000000111000 000000100111 000000101000 000001011000 000001011001 000000101011 000000101100 000001011010 000001100110 000001100111
            0000001111 000011001000 000011001001 000001011011 000000110011 000000110100 000000110101 0000001101100 0000001101101 0000001001010 0000001001011 0000001001100 0000001001101 0000001110010 0000001110011 0000001110100
            0000001110101 0000001110110 0000001110111 0000001010010 0000001010011 0000001010100 0000001010101 0000001011010 0000001011011 0000001100100 0000001100101
            """,
        )
    }
}
