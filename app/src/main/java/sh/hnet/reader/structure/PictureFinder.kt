package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream

/**
 * Finds where pictures lie on a page (LOGIKA §5d, C4). Follows the page's drawing orders only as far as that needs: the coordinates, the clip, pictures and the forms that hold more orders. Boxes are left, bottom, right and top in the page's own coordinates; a clip that isn't a rectangle counts as the one around it.
 *
 * @param resolve The object behind a reference
 * @param read What the stream behind a reference holds, when it is no longer than the given number of bytes
 */
internal class PictureFinder(private val resolve: (PdfObject?) -> PdfObject?, private val read: (PdfObject?, Long) -> ByteArray?) {
    private class State(val matrix: DoubleArray, val clip: DoubleArray?)

    private val found = ArrayList<DoubleArray>()
    private var left = MOST_BYTES

    /** @param contents A stream, or an array of streams that count as one */
    fun find(contents: PdfObject?, resources: PdfObject?): List<DoubleArray> {
        val parts = (resolve(contents) as? PdfArray)?.items?.take(MOST_STREAMS) ?: listOf(contents)
        val bytes = ByteArrayOutputStream()
        for (part in parts) content(part)?.let {
            bytes.write(it)
            bytes.write(' '.code)
        }
        follow(bytes.toByteArray(), resolve(resources) as? PdfDictionary, State(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0), null), 0)
        return found
    }

    private fun content(stream: PdfObject?): ByteArray? {
        if (left <= 0) return null
        val bytes = read(stream, left)
        // One that is too long was unpacked for nothing, and may be asked for again and again
        left -= bytes?.size ?: LOST_BYTES
        return bytes
    }

    private fun follow(bytes: ByteArray, resources: PdfDictionary?, start: State, depth: Int) {
        val orders = Orders(bytes)
        val kept = ArrayDeque<State>()
        var state = start
        var path: DoubleArray? = null
        var clips = false
        // The order before was the beginning of a picture written right here
        var inline = false
        var isMask = false

        fun draw(vararg points: Double) {
            for (i in points.indices step 2) path = path.with(state.matrix, points[i], points[i + 1])
        }

        while (found.size < MOST_PICTURES) {
            val order = orders.next() ?: return
            val n = orders.numbers
            when (order) {
                "q" -> if (kept.size < MOST_KEPT) kept.addLast(state)
                "Q" -> kept.removeLastOrNull()?.let { state = it }
                "cm" -> state = State(n.copyOf().times(state.matrix), state.clip)
                "m", "l" -> draw(n[4], n[5])
                "c" -> draw(n[0], n[1], n[2], n[3], n[4], n[5])
                "v", "y" -> draw(n[2], n[3], n[4], n[5])
                "re" -> draw(n[2], n[3], n[2] + n[4], n[3], n[2], n[3] + n[5], n[2] + n[4], n[3] + n[5])
                "W", "W*" -> clips = true
                "n", "S", "s", "f", "F", "f*", "B", "B*", "b", "b*" -> {
                    if (clips) path?.let { state = State(state.matrix, it.within(state.clip)) }
                    path = null
                    clips = false
                }
                "BI" -> {
                    inline = true
                    isMask = false
                }
                "true" -> if (inline && orders.name in INLINE_MASK) isMask = true
                "ID" -> if (inline) {
                    inline = false
                    if (!isMask) add(state)
                    orders.skipPicture()
                }
                "Do" -> {
                    val entry = (resolve(resources?.get("XObject")) as? PdfDictionary)?.get(orders.name)
                    val drawn = (resolve(entry) as? PdfStream)?.dictionary
                    when ((resolve(drawn?.get("Subtype")) as? PdfName)?.value) {
                        // A mask is printed in the ink of the page: a drawing, a letter
                        "Image" -> if ((resolve(drawn?.get("ImageMask")) as? PdfBoolean)?.value != true) add(state)
                        "Form" -> if (depth < MOST_DEPTH) {
                            val matrix = numbers(drawn?.get("Matrix"), 6)?.times(state.matrix) ?: state.matrix
                            val edges = numbers(drawn?.get("BBox"), 4)?.let { (x0, y0, x1, y1) -> null.with(matrix, x0, y0).with(matrix, x1, y0).with(matrix, x0, y1).with(matrix, x1, y1) }
                            content(entry)?.let { follow(it, resolve(drawn?.get("Resources")) as? PdfDictionary ?: resources, State(matrix, edges?.within(state.clip) ?: state.clip), depth + 1) }
                        }
                    }
                }
            }
            orders.clear()
        }
    }

    /** A picture is always one unit wide and high. */
    private fun add(state: State) {
        val box = null.with(state.matrix, 0.0, 0.0).with(state.matrix, 1.0, 0.0).with(state.matrix, 0.0, 1.0).with(state.matrix, 1.0, 1.0).within(state.clip)
        if (box[2] > box[0] && box[3] > box[1]) found += box
    }

    private fun numbers(value: PdfObject?, count: Int): DoubleArray? =
        (resolve(value) as? PdfArray)?.items?.mapNotNull { (resolve(it) as? PdfNumber)?.value }?.takeIf { it.size == count }?.toDoubleArray()

    /** The box around this one and a point. */
    private fun DoubleArray?.with(matrix: DoubleArray, x: Double, y: Double): DoubleArray {
        val across = matrix[0] * x + matrix[2] * y + matrix[4]
        val up = matrix[1] * x + matrix[3] * y + matrix[5]
        return if (this == null) doubleArrayOf(across, up, across, up) else doubleArrayOf(minOf(this[0], across), minOf(this[1], up), maxOf(this[2], across), maxOf(this[3], up))
    }

    private fun DoubleArray.within(clip: DoubleArray?): DoubleArray = if (clip == null) this else doubleArrayOf(maxOf(this[0], clip[0]), maxOf(this[1], clip[1]), minOf(this[2], clip[2]), minOf(this[3], clip[3]))

    /** First this one, then [other]. */
    private operator fun DoubleArray.times(other: DoubleArray) = doubleArrayOf(
        this[0] * other[0] + this[1] * other[2],
        this[0] * other[1] + this[1] * other[3],
        this[2] * other[0] + this[3] * other[2],
        this[2] * other[1] + this[3] * other[3],
        this[4] * other[0] + this[5] * other[2] + other[4],
        this[4] * other[1] + this[5] * other[3] + other[5],
    )

    /** The orders one by one, with what stands before each: its last six [numbers], the last one at the end, and its last [name]. */
    private class Orders(private val bytes: ByteArray) {
        val numbers = DoubleArray(6)
        var name = ""
            private set
        private var at = 0

        fun clear() = numbers.fill(0.0)

        fun next(): String? {
            while (at < bytes.size) {
                val byte = byte(at)
                when {
                    PdfParser.isSpace(byte) -> at++
                    byte == '%'.code -> skipTo('\n', '\r')
                    byte == '('.code -> skipText()
                    byte == '<'.code -> if (byte(at + 1) == '<'.code) at += 2 else skipTo('>')
                    byte == '/'.code -> {
                        at++
                        name = nameOf(word())
                    }
                    PdfParser.isDelimiter(byte) -> at++
                    byte in '0'.code..'9'.code || byte == '-'.code || byte == '+'.code || byte == '.'.code -> {
                        numbers.copyInto(numbers, 0, 1)
                        numbers[5] = number()
                    }
                    else -> return word()
                }
            }
            return null
        }

        private fun byte(at: Int): Int = if (at < bytes.size) bytes[at].toInt() and 0xFF else -1

        private fun word(): String {
            val start = at
            while (at < bytes.size && !PdfParser.isSpace(byte(at)) && !PdfParser.isDelimiter(byte(at))) at++
            return String(bytes, start, at - start, Charsets.UTF_8)
        }

        /** "#20" in a name is a space. */
        private fun nameOf(word: String): String = if ('#' in word) ESCAPE.replace(word) { it.groupValues[1].toInt(16).toChar().toString() } else word

        private fun number(): Double {
            var minus = false
            var value = 0.0
            var part = 0.0
            while (at < bytes.size) {
                val byte = byte(at)
                when {
                    byte in '0'.code..'9'.code -> if (part == 0.0) value = value * 10 + (byte - '0'.code) else {
                        value += (byte - '0'.code) * part
                        part /= 10
                    }
                    byte == '-'.code -> minus = true
                    byte == '.'.code -> part = 0.1
                    byte != '+'.code -> break
                }
                at++
            }
            return if (minus) -value else value
        }

        private fun skipTo(vararg ends: Char) {
            while (at < bytes.size && byte(at).toChar() !in ends) at++
            at++
        }

        private fun skipText() {
            var open = 0
            while (at < bytes.size) {
                when (byte(at++).toChar()) {
                    '\\' -> at++
                    '(' -> open++
                    ')' -> if (--open == 0) return
                    else -> Unit
                }
            }
        }

        /** Over the bytes of a picture written among the orders: up to an "EI" that more orders follow, as the bytes can hold one too; up to the first one when none is followed so. */
        fun skipPicture() {
            at++
            var first = bytes.size
            while (at < bytes.size) {
                // ">" ends the bytes when they are written as text
                val ends = byte(at) == 'E'.code && byte(at + 1) == 'I'.code && (PdfParser.isSpace(byte(at - 1)) || byte(at - 1) == '>'.code) && (at + 2 == bytes.size || PdfParser.isSpace(byte(at + 2)))
                if (ends) {
                    if (areOrders(at + 2)) {
                        at += 2
                        return
                    }
                    if (first == bytes.size) first = at + 2
                }
                at++
            }
            at = first
        }

        /** Whether what follows can be read; within a text there may be any bytes. */
        private fun areOrders(start: Int): Boolean {
            for (i in start until minOf(start + LOOKED_AT, bytes.size)) {
                val byte = byte(i)
                if (byte == '('.code) return true
                if (byte !in 32..126 && (byte == 0 || !PdfParser.isSpace(byte))) return false
            }
            return true
        }
    }

    private companion object {
        /** Unpacked; a drawing with more orders than this takes too long for what it is worth. */
        const val MOST_BYTES = 8L shl 20
        const val LOST_BYTES = 128 shl 10
        const val MOST_STREAMS = 10_000
        const val MOST_PICTURES = 1_000
        const val MOST_DEPTH = 8
        const val MOST_KEPT = 256
        const val LOOKED_AT = 12
        val INLINE_MASK = setOf("IM", "ImageMask")
        val ESCAPE = Regex("#([0-9A-Fa-f]{2})")
    }
}
