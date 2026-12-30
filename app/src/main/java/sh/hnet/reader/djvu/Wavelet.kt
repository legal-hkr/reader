package sh.hnet.reader.djvu

import sh.hnet.reader.pages.Pixels

/**
 * A picture packed with the IW44 wavelets (specification, appendix 1): a page's background, the colors of its letters or a thumbnail. The chunks come one after another, each makes the picture finer, and after any of them there is a picture to take.
 */
internal class Wavelet(first: ByteArray) {
    val width: Int
    val height: Int

    private val planes: List<Plane>

    /** Whether the colors are kept at half the size, as the program that packed them may choose. */
    private val halfColors: Boolean

    /** How many slices more the colors, which begin later than the brightness, wait. */
    private var delay: Int
    private var serial = 0

    /** Whether the data ended before the picture: what there is of it can be shown, but nothing can be added. */
    private var damaged = false

    /** About how much memory it takes. */
    val bytes: Long get() = planes.sumOf { it.bytes }

    init {
        // Before version 1.2 the ninth byte, about the colors, wasn't there
        val isOldest = first.size > 3 && first.unsigned(3) < 2
        val head = if (isOldest) 8 else 9
        if (first.size < head || first[0].toInt() != 0) throw DjvuFormatException("A picture without its beginning")
        val version = first.unsigned(2)
        if (version and 0x7F != 1) throw DjvuFormatException("A picture of version ${version and 0x7F}")
        val gray = version and 0x80 != 0
        width = first.unsigned16(4)
        height = first.unsigned16(6)
        if (width == 0 || height == 0) throw DjvuFormatException("An empty picture")
        if (width.toLong() * height > MOST_PIXELS) throw DjvuFormatException("A picture of $width × $height")
        halfColors = !isOldest && first.unsigned(8) and 0x80 == 0
        delay = if (isOldest) 0 else first.unsigned(8) and 0x7F
        planes = List(if (gray) 1 else 3) { Plane(width, height) }
        read(first, head)
    }

    /** Makes the picture finer with the next chunk; one that isn't the next is left out. */
    fun add(chunk: ByteArray) {
        if (damaged || chunk.size < 2 || chunk.unsigned(0) != serial) return
        read(chunk, 2)
    }

    private fun read(chunk: ByteArray, from: Int) {
        serial++
        try {
            val coder = ZpDecoder(chunk, from)
            repeat(chunk.unsigned(1)) {
                planes[0].readSlice(coder)
                if (delay > 0) delay-- else for (i in 1 until planes.size) planes[i].readSlice(coder)
            }
        } catch (_: DjvuFormatException) {
            damaged = true
        }
    }

    /** The picture as far as it is known, [reduction] (a power of two up to 32) times smaller each way. */
    fun pixels(reduction: Int, together: Together): Pixels {
        val halved = halfColors && reduction == 1
        val levels = together.run(planes.mapIndexed { i, plane -> { plane.rebuild(if (halved && i > 0) 2 else reduction) } })
        val brightness = levels[0]
        val wide = (width + reduction - 1) / reduction
        val high = (height + reduction - 1) / reduction
        val pixels = IntArray(wide * high)
        if (planes.size == 1) {
            for (y in 0 until high) {
                val from = (high - 1 - y) * wide
                for (x in 0 until wide) pixels[y * wide + x] = (127 - level(brightness[from + x])) * 0x10101 or BLACK
            }
            return Pixels(wide, high, pixels)
        }
        val blue = levels[1]
        val red = levels[2]
        val colorsWide = if (halved) (width + 1) / 2 else wide
        for (y in 0 until high) {
            val row = high - 1 - y
            val from = row * wide
            val colorsFrom = (if (halved) row / 2 else row) * colorsWide
            for (x in 0 until wide) {
                val light = level(brightness[from + x]) + 128
                val at = colorsFrom + if (halved) x shr 1 else x
                val b = level(blue[at])
                val r = level(red[at])
                val r32 = r + (r shr 1)
                val green = light - (b shr 2)
                pixels[y * wide + x] = BLACK or (byte(light + r32) shl 16) or (byte(green - (r32 shr 1)) shl 8) or byte(green + (b shl 1))
            }
        }
        return Pixels(wide, high, pixels)
    }

    private fun level(value: Short): Int {
        val level = value + 32 shr 6
        return if (level < -128) -128 else if (level > 127) 127 else level
    }

    private fun byte(value: Int): Int = if (value < 0) 0 else if (value > 255) 255 else value

    /** One component of the color: a number for each pixel, in blocks of 32 × 32, put together from waves of ten bands. */
    private class Plane(private val width: Int, private val height: Int) {
        private val blocksWide = (width + 31) / 32
        private val blocks = blocksWide * ((height + 31) / 32)

        /** Where in [pool] each bucket of 16 numbers lies, a block having 64 of them; -1 while they are all zero, as most of them stay. */
        private val places = IntArray(blocks * 64) { -1 }
        private val pool = ArrayList<ShortArray>()
        private var taken = 0

        val bytes: Long get() = 2L * SEGMENT * pool.size + 5L * places.size

        /** How many numbers of each bucket are no longer zero. */
        private val filled = ByteArray(blocks * 64)

        private val contexts = ByteArray(98)
        private val steps = STEPS.copyOf()
        private var band = 0

        private val coding = BooleanArray(16)
        private val before = IntArray(16)

        fun readSlice(coder: ZpDecoder) {
            if (band == 0) {
                if ((0..6).any { steps[it] in 1 until 0x8000 }) for (block in 0 until blocks) readFirst(coder, block * 64)
                for (i in 0..6) steps[i] = steps[i] shr 1
            } else {
                val step = steps[band + 6]
                if (step in 1 until 0x8000) for (block in 0 until blocks) readBand(coder, block * 64, step)
                steps[band + 6] = step shr 1
            }
            band = if (band == 9) 0 else band + 1
        }

        /** The numbers of the bucket at [index], made when there are none. */
        private fun made(index: Int): Int {
            if (places[index] < 0) {
                if (taken and SEGMENT - 1 == 0) pool += ShortArray(SEGMENT)
                places[index] = taken
                taken += 16
            }
            return places[index]
        }

        /** The first band is one bucket, and its numbers have steps of their own. */
        private fun readFirst(coder: ZpDecoder, index: Int) {
            val place = made(index)
            val numbers = pool[place shr SEGMENT_BITS]
            val from = place and SEGMENT - 1
            var known = 0
            var open = 0
            for (i in 0..15) {
                if (steps[FIRST_STEPS[i]] !in 1 until 0x8000) continue
                if (numbers[from + i].toInt() != 0) known = known or (1 shl i) else open++
            }
            if (open > 0 && coder.decode(contexts, BUCKETS + if (known != 0) 4 else 0) != 0) {
                for (i in 0..15) {
                    val step = steps[FIRST_STEPS[i]]
                    if (step !in 1 until 0x8000 || known shr i and 1 != 0) continue
                    open = readNew(coder, numbers, from + i, step, open, known != 0)
                    if (numbers[from + i].toInt() != 0) filled[index]++
                }
            }
            for (i in 0..15) if (known shr i and 1 != 0) refine(coder, numbers, from + i, steps[FIRST_STEPS[i]])
        }

        private fun readBand(coder: ZpDecoder, block: Int, step: Int) {
            val firstBucket = FIRST_BUCKETS[band]
            val count = FIRST_BUCKETS[band + 1] - firstBucket
            val first = block + firstBucket
            var active = false
            var open = false
            for (i in 0 until count) {
                val numbers = filled[first + i].toInt()
                if (numbers > 0) active = true
                if (numbers < 16) open = true
            }
            if (open && (count < 16 || active || coder.decode(contexts, ROOT) != 0)) {
                val base = BUCKETS + 8 * band + if (active) 4 else 0
                for (i in 0 until count) {
                    coding[i] = filled[first + i] < 16 && coder.decode(contexts, base + parents(block, firstBucket + i)) != 0
                    if (active) before[i] = known(first + i)
                }
                for (i in 0 until count) if (coding[i]) readBucket(coder, first + i, step)
            } else if (active) {
                for (i in 0 until count) before[i] = known(first + i)
            }
            if (active) {
                for (i in 0 until count) {
                    var known = before[i]
                    if (known == 0) continue
                    val place = places[first + i]
                    while (known != 0) {
                        val bit = known.countTrailingZeroBits()
                        refine(coder, pool[place shr SEGMENT_BITS], (place and SEGMENT - 1) + bit, step)
                        known = known and known - 1
                    }
                }
            }
        }

        /** Which numbers of a bucket are no longer zero. */
        private fun known(index: Int): Int {
            if (filled[index].toInt() == 0) return 0
            val numbers = pool[places[index] shr SEGMENT_BITS]
            val from = places[index] and SEGMENT - 1
            var known = 0
            for (i in 0..15) if (numbers[from + i].toInt() != 0) known = known or (1 shl i)
            return known
        }

        /** How many of the four numbers that stand for the same place one size up aren't zero, three at the most. */
        private fun parents(block: Int, bucket: Int): Int {
            val parent = block + (bucket shr 2)
            if (filled[parent].toInt() == 0) return 0
            val numbers = pool[places[parent] shr SEGMENT_BITS]
            val from = (places[parent] and SEGMENT - 1) + (bucket and 3) * 4
            var count = 0
            for (i in from until from + 4) if (numbers[i].toInt() != 0) count++
            return if (count > 3) 3 else count
        }

        private fun readBucket(coder: ZpDecoder, index: Int, step: Int) {
            val active = filled[index] > 0
            val place = made(index)
            val numbers = pool[place shr SEGMENT_BITS]
            val from = place and SEGMENT - 1
            var open = 16 - filled[index]
            for (i in from until from + 16) {
                if (numbers[i].toInt() != 0) continue
                open = readNew(coder, numbers, i, step, open, active)
                if (numbers[i].toInt() != 0) filled[index]++
            }
        }

        /** A number still zero: whether it stays so, and its sign when it doesn't. Returns how many more to expect. */
        private fun readNew(coder: ZpDecoder, numbers: ShortArray, at: Int, step: Int, open: Int, active: Boolean): Int {
            if (coder.decode(contexts, NEW + (if (active) 8 else 0) + if (open > 7) 7 else open) == 0) return if (open > 0) open - 1 else 0
            val half = step shr 1
            val value = step + half - (half shr 2)
            numbers[at] = (if (coder.decodeSign() != 0) -value else value).toShort()
            return 0
        }

        /** One bit more of a number already known not to be zero. */
        private fun refine(coder: ZpDecoder, numbers: ShortArray, at: Int, step: Int) {
            val number = numbers[at].toInt()
            var value = if (number < 0) -number else number
            val up = if (value <= 3 * step) {
                value += step shr 2
                coder.decode(contexts, MORE) != 0
            } else {
                coder.decodeSign() != 0
            }
            value += if (up) step shr 1 else (step shr 1) - step
            numbers[at] = (if (number < 0) -value else value).toShort()
        }

        /** The waves put together: rows from the bottom up, 64 times the level. */
        fun rebuild(reduction: Int): ShortArray {
            val wide = (width + reduction - 1) / reduction
            val high = (height + reduction - 1) / reduction
            val side = 32 / reduction
            val plane = ShortArray(wide * high)
            val used = 64 / (reduction * reduction)
            for (block in 0 until blocks) {
                val left = block % blocksWide * side
                val bottom = block / blocksWide * side
                for (bucket in 0 until maxOf(used, 1)) {
                    val index = block * 64 + bucket
                    if (filled[index].toInt() == 0) continue
                    val numbers = pool[places[index] shr SEGMENT_BITS]
                    val from = places[index] and SEGMENT - 1
                    for (i in 0..15) {
                        val number = numbers[from + i]
                        if (number.toInt() == 0) continue
                        val spot = SPOTS[bucket * 16 + i]
                        if (spot and reduction - 1 != 0 || (spot shr 5) and reduction - 1 != 0) continue
                        val x = left + (spot and 31) / reduction
                        val y = bottom + (spot shr 5) / reduction
                        if (x < wide && y < high) plane[y * wide + x] = number
                    }
                }
            }
            var scale = 16 / reduction
            while (scale > 0) {
                Lifting.columns(plane, wide, high, scale)
                Lifting.rows(plane, wide, high, scale)
                scale = scale shr 1
            }
            return plane
        }
    }

    private companion object {
        /** About a page of 600 dots per inch, all of it a photograph. */
        const val MOST_PIXELS = 40_000_000L

        const val SEGMENT_BITS = 14
        const val SEGMENT = 1 shl SEGMENT_BITS

        const val ROOT = 0
        const val MORE = 1
        const val NEW = 2
        const val BUCKETS = 18

        /** The first bucket of each of the ten bands. */
        val FIRST_BUCKETS = intArrayOf(0, 1, 2, 3, 4, 8, 12, 16, 32, 48, 64)

        /** How coarse the numbers are at first: seven sizes for the first band, then one for each. */
        val STEPS = intArrayOf(0x4000, 0x8000, 0x8000, 0x10000, 0x10000, 0x10000, 0x20000, 0x20000, 0x20000, 0x40000, 0x40000, 0x40000, 0x80000, 0x40000, 0x40000, 0x80000)

        /** Which of the first seven sizes each number of the first band has. */
        val FIRST_STEPS = intArrayOf(0, 1, 2, 3, 4, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6)

        /** Where in its block each of the 1024 numbers lies: 32 times the row, and the column. The bits of both are its own ones, every other and backwards. */
        val SPOTS = IntArray(1024) { index ->
            var column = 0
            var row = 0
            for (bit in 0..4) {
                column = column or ((index shr 2 * bit and 1) shl 4 - bit)
                row = row or ((index shr 2 * bit + 1 and 1) shl 4 - bit)
            }
            row shl 5 or column
        }
    }
}
