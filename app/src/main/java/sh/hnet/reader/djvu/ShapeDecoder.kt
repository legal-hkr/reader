package sh.hnet.reader.djvu

/**
 * Reads shapes packed as JB2 (specification, appendix 2): each letter once, the next ones like it as differences or copies. The same for a page and for a dictionary several pages share.
 *
 * @param version Of the program that made the page: the first ones placed copies otherwise
 * @param effort What was done already; the same one for dictionaries that build on each other
 * @param shared The shapes of the dictionary the page builds on; asked for only when the page names one
 */
internal class ShapeDecoder(data: ByteArray, private val version: Int = Int.MAX_VALUE, private val effort: Effort = Effort(), private val shared: () -> List<Model>) {
    /** The area of all shapes read, the memory they take, and how many records there were: against files made to never end. */
    class Effort {
        var read = 0L
        var held = 0L
        var records = 0
    }


    private val coder = ZpDecoder(data)
    private val numbers = NumberDecoder(coder)

    private val flag = ByteArray(1)
    private val newLine = ByteArray(1)
    private val direct = ByteArray(1 shl 10)
    private val refined = ByteArray(1 shl 11)

    private var width = 0
    private var height = 0
    private var started = false

    /** Every shape so far that a later one can be like. */
    private val library = ArrayList<Model>()
    private var inherited = false
    private val blits = ArrayList<Blit>()

    /** The area of all shapes put down. */
    private var painted = 0L

    /** Only a page's own size gives it more room; a dictionary may claim any. */
    private var isPage = false

    // The specification counts places from the page's bottom left corner, from 1 on
    private var lineLeft = 0
    private var lineBottom = 0
    private var lastRight = 0

    /** The bottoms of the last three letters: their middle one is where the line stands. */
    private val bottoms = IntArray(3)
    private var turn = 0

    fun mask(): Mask {
        isPage = true
        readAll()
        if (!started) throw DjvuFormatException("Shapes without a page")
        return Mask(width, height, if (width == 0 || height == 0) emptyList() else blits)
    }

    fun dictionary(): List<Model> {
        readAll()
        return library
    }

    /** What was read before damage is kept. */
    private fun readAll() {
        try {
            @Suppress("ControlFlowWithEmptyBody")
            while (readRecord());
        } catch (e: DjvuFormatException) {
            if (!started) throw e
        }
    }

    /** Returns whether there is more. */
    private fun readRecord(): Boolean {
        if (++effort.records > MOST_RECORDS) throw DjvuFormatException("Too many shapes")
        val type = numbers.read(Number.RECORD, 0, END)
        if (!started && type != START && type != DICTIONARY_OR_RESET && type != COMMENT) throw DjvuFormatException("Shapes without a beginning")
        when (type) {
            START -> start()
            NEW, NEW_FOR_LIBRARY, NEW_FOR_PAGE -> {
                val shape = readShape(numbers.read(Number.WIDTH, 0, MOST), numbers.read(Number.HEIGHT, 0, MOST))
                put(shape, toPage = type != NEW_FOR_LIBRARY, toLibrary = type != NEW_FOR_PAGE)
            }
            LIKE, LIKE_FOR_LIBRARY, LIKE_FOR_PAGE -> {
                val model = readModel().shape
                val wide = model.width + numbers.read(Number.WIDER, -MOST - 1, MOST)
                val high = model.height + numbers.read(Number.HIGHER, -MOST - 1, MOST)
                put(readShape(wide, high, model), toPage = type != LIKE_FOR_LIBRARY, toLibrary = type != LIKE_FOR_PAGE)
            }
            COPY -> {
                val model = readModel()
                val place = if (version > LAST_OLD) locate(model.shape, model.shape.width, model.shape.height) else locate(model.shape, model.width, model.height)
                paint(model.shape, place.left, place.top)
            }
            PICTURE -> {
                val shape = readShape(numbers.read(Number.WIDTH, 0, MOST), numbers.read(Number.HEIGHT, 0, MOST))
                val left = numbers.read(Number.LEFT, 1, width)
                val top = numbers.read(Number.TOP, 1, height)
                paint(shape, left - 1, height - top)
            }
            DICTIONARY_OR_RESET -> if (started) numbers.reset() else inherit(numbers.read(Number.SHARED, 0, MOST))
            COMMENT -> {
                val length = numbers.read(Number.COMMENT_LENGTH, 0, MOST)
                spend(64L * length)
                repeat(length) { numbers.read(Number.COMMENT, 0, 255) }
            }
            else -> return false
        }
        return true
    }

    private fun start() {
        if (started) throw DjvuFormatException("Shapes with two beginnings")
        width = numbers.read(Number.PAGE, 0, MOST)
        height = numbers.read(Number.PAGE, 0, MOST)
        if (width.toLong() * height > Mask.MOST_PIXELS) throw DjvuFormatException("A page of $width × $height")
        coder.decode(flag, 0)
        started = true
        lineLeft = 0
        lineBottom = height
        bottoms.fill(height)
    }

    private fun inherit(count: Int) {
        val shapes = shared()
        if (inherited || count > shapes.size) throw DjvuFormatException("The shared shapes are missing")
        library += shapes.subList(0, count)
        inherited = true
    }

    private fun readModel(): Model {
        if (library.isEmpty()) throw DjvuFormatException("A shape like none")
        return library[numbers.read(Number.MODEL, 0, library.size - 1)]
    }

    private fun put(shape: Shape, toPage: Boolean, toLibrary: Boolean) {
        if (toPage) locate(shape, shape.width, shape.height).let { paint(it.shape, it.left, it.top) }
        // The places of later shapes count on the empty edges being gone
        if (toLibrary) library += Model(trimmed(shape), shape.width, shape.height)
    }

    private fun paint(shape: Shape, left: Int, top: Int) {
        if (!isPage) return
        painted += shape.width.toLong() * shape.height
        if (painted > maxOf(LEAST, 8L * width * height)) throw DjvuFormatException("Too much on one page")
        blits += Blit(shape, left, top)
    }

    /** Reads where a shape, taken for [wide] × [high], stands: after the last one in its line, or at the beginning of a line, below that of the last one. */
    private fun locate(shape: Shape, wide: Int, high: Int): Blit {
        val left: Int
        val bottom: Int
        if (coder.decode(newLine, 0) != 0) {
            left = lineLeft + numbers.read(Number.LINE_LEFT, -MOST - 1, MOST)
            val top = lineBottom + numbers.read(Number.LINE_TOP, -MOST - 1, MOST)
            bottom = top - high + 1
            lineLeft = left
            lineBottom = bottom
            bottoms.fill(bottom)
            turn = 0
        } else {
            left = lastRight + numbers.read(Number.NEXT_LEFT, -MOST - 1, MOST)
            bottom = middle() + numbers.read(Number.NEXT_BOTTOM, -MOST - 1, MOST)
            bottoms[turn] = bottom
            turn = if (turn == 2) 0 else turn + 1
        }
        if (left !in -MOST..2 * MOST || bottom !in -MOST..2 * MOST) throw DjvuFormatException("A shape far from the page")
        lastRight = left + wide - 1
        return Blit(shape, left - 1, height - (bottom + shape.height - 1))
    }

    private fun middle(): Int {
        val (a, b, c) = bottoms
        return maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }

    /** Reads a shape's pixels row by row, each with the ten already read above and before it, or with four of them and seven of a [model] laid over it center on center. */
    private fun readShape(wide: Int, high: Int, model: Shape? = null): Shape {
        if (wide !in 0..MOST || high !in 0..MOST) throw DjvuFormatException("A shape of $wide × $high")
        spend(wide.toLong() * high)
        effort.held += Shape.bytes(wide, high)
        if (effort.held > MOST_HELD) throw DjvuFormatException("Too many shapes to keep")
        val shape = Shape(wide, high)
        if (shape.bits.isEmpty()) return shape
        // A row with two empty pixels before it and three after
        var above2 = ByteArray(wide + 5)
        var above = ByteArray(wide + 5)
        var row = ByteArray(wide + 5)
        val over = model?.let { Overlay(it, wide, high) }
        for (y in 0 until high) {
            if (over == null) readRow(above2, above, row, wide) else over.readRow(above, row, y)
            pack(row, shape, y)
            val free = above2
            above2 = above
            above = row
            row = free
        }
        return shape
    }

    /** Counts the [pixels] still to be read. */
    private fun spend(pixels: Long) {
        effort.read += pixels
        if (effort.read > maxOf(LEAST, if (isPage) 2L * width * height else 0)) throw DjvuFormatException("Too much to read for one page")
    }

    private fun readRow(above2: ByteArray, above: ByteArray, row: ByteArray, wide: Int) {
        var top = (above2[1].toInt() shl 2) or (above2[2].toInt() shl 1) or above2[3].toInt()
        var middle = (above[2].toInt() shl 2) or (above[3].toInt() shl 1) or above[4].toInt()
        var before = 0
        for (x in 2 until wide + 2) {
            val bit = coder.decode(direct, (top shl 7) or (middle shl 2) or before)
            row[x] = bit.toByte()
            top = (top shl 1 and 7) or above2[x + 2]
            middle = (middle shl 1 and 31) or above[x + 3]
            before = (before shl 1 and 3) or bit
        }
    }

    private infix fun Int.or(byte: Byte): Int = this or byte.toInt()

    /** The model's pixels under those of a shape of [wide] × [high]. */
    private inner class Overlay(private val model: Shape, private val wide: Int, high: Int) {
        // The middle is the left one of two, and the lower one, which rows from the top down see the other way round
        private val right = (model.width - 1 shr 1) - (wide - 1 shr 1)
        private val down = model.height / 2 - high / 2

        private var over = ByteArray(wide + 5)
        private var under = ByteArray(wide + 5)
        private var below = ByteArray(wide + 5)
        private var begun = false

        /** Row [y] of the model as the shape sees it. */
        private fun load(y: Int, into: ByteArray) {
            into.fill(0)
            val at = y + down
            if (at !in 0 until model.height) return
            for (x in maxOf(-1, -right)..minOf(wide, model.width - 1 - right)) if (model[x + right, at]) into[x + 2] = 1
        }

        fun readRow(above: ByteArray, row: ByteArray, y: Int) {
            if (!begun) {
                load(-1, under)
                load(0, below)
                begun = true
            }
            val free = over
            over = under
            under = below
            below = free
            load(y + 1, below)
            var top = (above[1].toInt() shl 2) or (above[2].toInt() shl 1) or above[3].toInt()
            var middle = (under[1].toInt() shl 1) or under[2].toInt()
            var bottom = (below[1].toInt() shl 1) or below[2].toInt()
            var before = 0
            for (x in 2 until wide + 2) {
                middle = (middle shl 1 and 7) or under[x + 1]
                bottom = (bottom shl 1 and 7) or below[x + 1]
                val bit = coder.decode(refined, (top shl 8) or (before shl 7) or (over[x].toInt() shl 6) or (middle shl 3) or bottom)
                row[x] = bit.toByte()
                before = bit
                top = (top shl 1 and 7) or above[x + 2]
            }
        }
    }

    private fun pack(row: ByteArray, shape: Shape, y: Int) {
        var at = y * shape.stride
        var word = 0
        for (x in 0 until shape.width) {
            word = word shl 1 or row[x + 2].toInt()
            if (x and 31 == 31) shape.bits[at++] = word
        }
        val rest = shape.width and 31
        if (rest != 0) shape.bits[at] = word shl 32 - rest
    }

    private companion object {
        const val START = 0
        const val NEW = 1
        const val NEW_FOR_LIBRARY = 2
        const val NEW_FOR_PAGE = 3
        const val LIKE = 4
        const val LIKE_FOR_LIBRARY = 5
        const val LIKE_FOR_PAGE = 6
        const val COPY = 7
        const val PICTURE = 8
        const val DICTIONARY_OR_RESET = 9
        const val COMMENT = 10
        const val END = 11

        /** The largest number there is; the smallest is one further from zero. */
        const val MOST = 262142

        /** The last version that placed a copy as if it still had its empty edges. */
        const val LAST_OLD = 18

        /** Pixels a page may have in its shapes however small it is; a large one may have a few times its own area. */
        const val LEAST = 50_000_000L

        /** Bytes of all shapes. */
        const val MOST_HELD = 64L shl 20
        const val MOST_RECORDS = 1 shl 20
    }
}

/** A shape without its empty edges. */
private fun trimmed(shape: Shape): Shape {
    // It may still claim to be as high as can be
    if (shape.bits.isEmpty()) return Shape(0, 0)
    var left = shape.width
    var right = -1
    var top = -1
    var bottom = -1
    for (y in 0 until shape.height) {
        for (word in 0 until shape.stride) {
            val bits = shape.bits[y * shape.stride + word]
            if (bits == 0) continue
            if (top < 0) top = y
            bottom = y
            left = minOf(left, word * 32 + bits.countLeadingZeroBits())
            right = maxOf(right, word * 32 + 31 - bits.countTrailingZeroBits())
        }
    }
    if (right < 0) return Shape(0, 0)
    if (left == 0 && top == 0 && right == shape.width - 1 && bottom == shape.height - 1) return shape
    val trimmed = Shape(right - left + 1, bottom - top + 1)
    for (y in 0 until trimmed.height) {
        for (word in 0 until trimmed.stride) {
            val from = (y + top) * shape.stride + (left shr 5) + word
            val rowEnd = (y + top + 1) * shape.stride
            val shift = left and 31
            var bits = shape.bits[from] shl shift
            if (shift != 0 && from + 1 < rowEnd) bits = bits or (shape.bits[from + 1] ushr 32 - shift)
            trimmed.bits[y * trimmed.stride + word] = bits
        }
    }
    return trimmed
}
