package sh.hnet.reader.djvu

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Puts the layers of a page together at the size it is shown at: the shapes smoothed by how much of a pixel they cover, the pictures between their pixels. It keeps its working memory, several times that of what it paints, so it is for one thread. */
class PagePainter {
    private val coverage = Coverage()
    private var upright = IntArray(0)
    private var inked = IntArray(0)

    // Rows of a picture at the new width, and what one row of the result is summed up in
    private var narrow = IntArray(0)
    private var redBlue = IntArray(0)
    private var green = IntArray(0)

    /** Paints into the first [wide] × [high] pixels of [into] the part of the page that begins at [left], [top], the whole page being [pageWidth] × [pageHeight]. */
    fun paint(layers: PageLayers, into: IntArray, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        // A turned page is painted as it lies in the file, then turned pixel by pixel
        val right = pageWidth - left - wide
        val bottom = pageHeight - top - high
        when (layers.info.turns) {
            0 -> paintUpright(layers, into, wide, high, pageWidth, pageHeight, left, top)
            1 -> {
                upright = upright.atLeast(wide * high)
                paintUpright(layers, upright, high, wide, pageHeight, pageWidth, top, right)
                for (y in 0 until high) for (x in 0 until wide) into[y * wide + x] = upright[(wide - 1 - x) * high + y]
            }
            2 -> {
                paintUpright(layers, into, wide, high, pageWidth, pageHeight, right, bottom)
                into.reverse(0, wide * high)
            }
            else -> {
                upright = upright.atLeast(wide * high)
                paintUpright(layers, upright, high, wide, pageHeight, pageWidth, bottom, left)
                for (y in 0 until high) for (x in 0 until wide) into[y * wide + x] = upright[x * high + high - 1 - y]
            }
        }
    }

    private fun paintUpright(layers: PageLayers, into: IntArray, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        layers.background?.let { spread(layers.info, it, into, wide, high, pageWidth, pageHeight, left, top) } ?: into.fill(WHITE, 0, wide * high)
        val mask = layers.mask ?: return
        if (mask.blits.isEmpty()) return
        layers.inks?.let {
            inked = inked.atLeast(wide * high)
            spread(layers.info, it, inked, wide, high, pageWidth, pageHeight, left, top)
        }
        coverage.measure(mask, layers.palette, wide, high, pageWidth, pageHeight, left, top)
        coverage.blend(into, if (layers.inks == null) null else inked)
    }

    /** A picture that covers the page, or a part of the page, at another size: each pixel the mean of those around it, the nearer ones counting more. */
    private fun spread(info: DjvuInfo, picture: LayerPicture, into: IntArray, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        val step = picture.step(info)
        val across = info.width / (pageWidth * step.first)
        val down = info.height / (pageHeight * step.second)
        val (pixels, reduction) = picture.at(minOf(across, down))
        val columns = Weights(wide, left, across / reduction, pixels.width)
        val rows = Weights(high, top, down / reduction, pixels.height)
        // Only as many rows at a time as one row of the result is made of
        val kept = IntArray(rows.most) { -1 }
        narrow = narrow.atLeast(rows.most * wide)
        redBlue = redBlue.atLeast(wide)
        green = green.atLeast(wide)
        for (y in 0 until high) {
            val first = rows.starts[y]
            for (row in first until first + rows.counts[y]) {
                val slot = row % rows.most
                if (kept[slot] == row) continue
                narrowRow(columns, pixels.colors, row * pixels.width, slot * wide, wide)
                kept[slot] = row
            }
            mixRow(rows, y, into, wide)
        }
    }

    private fun narrowRow(columns: Weights, colors: IntArray, from: Int, to: Int, wide: Int) {
        val weights = columns.weights
        for (x in 0 until wide) {
            val start = from + columns.starts[x]
            val count = columns.counts[x]
            if (count == 1) {
                narrow[to + x] = colors[start]
                continue
            }
            val at = x * columns.most
            var redBlue = 0
            var green = 0
            for (i in 0 until count) {
                val color = colors[start + i]
                val weight = weights[at + i]
                redBlue += (color and 0xFF00FF) * weight
                green += (color shr 8 and 0xFF) * weight
            }
            narrow[to + x] = color(redBlue, green)
        }
    }

    private fun mixRow(rows: Weights, y: Int, into: IntArray, wide: Int) {
        val first = rows.starts[y]
        val count = rows.counts[y]
        val to = y * wide
        if (count == 1) {
            narrow.copyInto(into, to, first % rows.most * wide, (first % rows.most + 1) * wide)
            return
        }
        redBlue.fill(0, 0, wide)
        green.fill(0, 0, wide)
        for (i in 0 until count) {
            val from = (first + i) % rows.most * wide
            val weight = rows.weights[y * rows.most + i]
            for (x in 0 until wide) {
                val color = narrow[from + x]
                redBlue[x] += (color and 0xFF00FF) * weight
                green[x] += (color shr 8 and 0xFF) * weight
            }
        }
        for (x in 0 until wide) into[to + x] = color(redBlue[x], green[x])
    }

    /** For each of [count] pixels in a row, which of the [size] ones of a picture it is made of, [most] at the most, and how much of each, 256 together. */
    private class Weights(count: Int, from: Int, step: Double, size: Int) {
        private val reach = max(1.0, step)
        val most = ceil(2 * reach).toInt() + 1
        val starts = IntArray(count)
        val counts = IntArray(count)
        val weights = IntArray(count * most)

        init {
            val exact = DoubleArray(most)
            for (i in 0 until count) {
                val center = (from + i + 0.5) * step - 0.5
                val start = floor(center - reach).toInt() + 1
                var number = 0
                var sum = 0.0
                while (number < most && start + number < center + reach) {
                    exact[number] = 1 - abs(start + number - center) / reach
                    sum += exact[number++]
                }
                // Past an edge the edge itself goes on
                val low = start.coerceIn(0, size - 1)
                val high = (start + number - 1).coerceIn(0, size - 1)
                starts[i] = low
                counts[i] = high - low + 1
                var given = 0
                var done = 0.0
                for (j in 0 until number) {
                    done += exact[j]
                    val until = (256 * done / sum + 0.5).toInt()
                    weights[i * most + ((start + j).coerceIn(low, high) - low)] += until - given
                    given = until
                }
            }
        }
    }

    /** How much of each pixel the shapes cover, 65,536 being all of it, and with which colors. */
    private class Coverage {
        private var wide = 0
        private var high = 0
        private var hasColors = false

        /** How many shown pixels the shapes have taken beyond a few for each of their runs. */
        private var work = 0L
        private var covered = IntArray(0)
        private var reds = IntArray(0)
        private var greens = IntArray(0)
        private var blues = IntArray(0)

        fun measure(mask: Mask, palette: Palette?, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
            this.wide = wide
            this.high = high
            hasColors = palette != null
            work = 0
            val mostWork = maxOf(LEAST_WORK, MOST_LAYERS * wide * high)
            covered = covered.atLeast(wide * high)
            covered.fill(0, 0, wide * high)
            if (hasColors) {
                reds = reds.atLeast(wide * high)
                greens = greens.atLeast(wide * high)
                blues = blues.atLeast(wide * high)
                reds.fill(0, 0, wide * high)
                greens.fill(0, 0, wide * high)
                blues.fill(0, 0, wide * high)
            }
            // How many 256ths of a shown pixel one of the page's takes, and which of the page's pixels can be seen
            val across = pageWidth * 256.0 / mask.width
            val down = pageHeight * 256.0 / mask.height
            val fromX = floor(left * 256 / across).toInt()
            val untilX = ceil((left + wide) * 256 / across).toInt()
            val fromY = floor(top * 256 / down).toInt()
            val untilY = ceil((top + high) * 256 / down).toInt()
            mask.blits.forEachIndexed { index, blit ->
                val shape = blit.shape
                if (shape.bits.isEmpty() || blit.left >= untilX || blit.top >= untilY || blit.left + shape.width <= fromX || blit.top + shape.height <= fromY) return@forEachIndexed
                val color = palette?.color(index) ?: BLACK
                val from = maxOf(0, fromX - blit.left)
                val until = minOf(shape.width, untilX - blit.left)
                for (row in maxOf(0, fromY - blit.top) until minOf(shape.height, untilY - blit.top)) {
                    // A few dots shown as large as the screen, one over another a million times: what is there has to do
                    if (work > mostWork) return
                    val above = ((blit.top + row) * down).toInt() - top * 256
                    val below = ((blit.top + row + 1) * down).toInt() - top * 256
                    addRow(shape, row, from, until, blit.left, across, left * 256, above, below, color)
                }
            }
        }

        /** Finds the black runs of a row of a shape between two of its columns; [across] and [begin] tell where on the page they are shown. */
        private fun addRow(shape: Shape, row: Int, from: Int, until: Int, shapeLeft: Int, across: Double, begin: Int, above: Int, below: Int, color: Int) {
            val line = row * shape.stride
            var x = from
            while (x < until) {
                // On to the next black pixel, a word at a time
                var word = shape.bits[line + (x shr 5)] shl (x and 31)
                if (word == 0) {
                    x = (x or 31) + 1
                    continue
                }
                x += word.countLeadingZeroBits()
                if (x >= until) return
                val start = x
                while (x < until) {
                    word = (shape.bits[line + (x shr 5)] shl (x and 31)).inv()
                    val run = word.countLeadingZeroBits()
                    val rest = 32 - (x and 31)
                    x += minOf(run, rest)
                    if (run < rest) break
                }
                if (x > until) x = until
                addRun(((shapeLeft + start) * across).toInt() - begin, ((shapeLeft + x) * across).toInt() - begin, above, below, color)
            }
        }

        private fun addRun(from: Int, until: Int, above: Int, below: Int, color: Int) {
            val a = if (from < 0) 0 else from
            val b = if (until > wide * 256) wide * 256 else until
            if (a >= b) return
            var y = if (above < 0) 0 else above
            val end = if (below > high * 256) high * 256 else below
            if (y >= end) return
            work += maxOf(0L, ((b - 1 shr 8) - (a shr 8) + 1L) * ((end - 1 shr 8) - (y shr 8) + 1) - FREE)
            while (y < end) {
                val row = y shr 8
                val next = minOf(end, (row + 1) * 256)
                val tall = next - y
                val line = row * wide
                val first = a shr 8
                val last = b - 1 shr 8
                if (first == last) {
                    add(line + first, (b - a) * tall, color)
                } else {
                    add(line + first, ((first + 1) * 256 - a) * tall, color)
                    for (x in first + 1 until last) add(line + x, 256 * tall, color)
                    add(line + last, (b - last * 256) * tall, color)
                }
                y = next
            }
        }

        private fun add(at: Int, amount: Int, color: Int) {
            covered[at] += amount
            if (!hasColors) return
            // A whole pixel is 4,096 here, or many shapes one over another would run over
            val part = amount shr 4
            reds[at] += (color shr 16 and 0xFF) * part
            greens[at] += (color shr 8 and 0xFF) * part
            blues[at] += (color and 0xFF) * part
        }

        /** Lays the shapes over [out], with their own colors or those of [inks]. */
        fun blend(out: IntArray, inks: IntArray?) {
            for (i in 0 until wide * high) {
                val all = covered[i]
                if (all == 0) continue
                val color = when {
                    hasColors -> {
                        val part = maxOf(all shr 4, 1)
                        (minOf(reds[i] / part, 255) shl 16) or (minOf(greens[i] / part, 255) shl 8) or minOf(blues[i] / part, 255)
                    }
                    inks != null -> inks[i]
                    else -> 0
                }
                val cover = minOf(all + 128 shr 8, 256)
                val under = out[i]
                out[i] = color((under and 0xFF00FF) * (256 - cover) + (color and 0xFF00FF) * cover, (under shr 8 and 0xFF) * (256 - cover) + (color shr 8 and 0xFF) * cover)
            }
        }
    }

    private companion object {
        const val WHITE = -1

        /** Shown pixels each run of a shape takes at no cost, so that a page seen small never comes to the limit. */
        const val FREE = 4

        /** Shapes one over another all over the picture; a small one may have more. */
        const val MOST_LAYERS = 256L
        const val LEAST_WORK = 20_000_000L

        /** This array, or a larger one when it is too small; what it holds is lost then. */
        fun IntArray.atLeast(size: Int): IntArray = if (this.size >= size) this else IntArray(size)

        /** A color from its parts, each 256 times too large. */
        fun color(redBlue: Int, green: Int): Int = BLACK or (redBlue + 0x800080 ushr 8 and 0xFF00FF) or (green + 0x80 and 0xFF00)
    }
}
