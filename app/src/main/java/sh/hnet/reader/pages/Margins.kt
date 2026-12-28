package sh.hnet.reader.pages

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * How the margins of a document are cropped (LOGIKA §5h, M3): one [width] for all of its pages, so that letters are as large on each of them, and a position for the even and the odd pages of each format.
 *
 * @param width The part of a page's width that stays
 */
@Serializable
data class Margins(val width: Double, val parts: List<Part>) {
    /** Where the pages of one format and one side of a sheet are cropped, in fractions of their size. */
    @Serializable
    data class Part(val ratio: Double, val isOdd: Boolean, val left: Double, val top: Double, val bottom: Double)

    /** What was printed on one of the pages looked at; null for a blank one. */
    class Sample(val page: Int, val ratio: Double, val print: PageBox?)

    /** How much larger the text gets where a page fills the width, in percent. */
    val gain: Int get() = (100 / width).roundToInt() - 100

    /** Whether there is anything to crop at all. */
    val isAny: Boolean get() = parts.isNotEmpty()

    /**
     * What is shown of a page. Text is never cut (M4): a page whose [print] is wider than that is shown whole, one whose print is only higher is cropped less. [ratio]: the page's height by its width; [print]: null as long as it isn't known, or for a blank page.
     */
    fun window(page: Int, ratio: Double, print: PageBox?): PageBox {
        val part = parts.minByOrNull { abs(it.ratio - ratio) + if (it.isOdd == isOdd(page)) 0.0 else OTHER_SIDE } ?: return WHOLE
        if (abs(part.ratio - ratio) > SAME_SHAPE * ratio) return WHOLE
        val right = part.left + width
        if (print == null) return PageBox(part.left, part.top, right, part.bottom)
        if (print.left < part.left - ROUNDING || print.right > right + ROUNDING) return WHOLE
        val room = SIDE * width / ratio
        return PageBox(part.left, if (print.top < part.top - ROUNDING) max(0.0, print.top - room) else part.top, right, if (print.bottom > part.bottom + ROUNDING) min(1.0, print.bottom + room) else part.bottom)
    }

    /** As it is kept with the document. */
    fun write(): String = Json.encodeToString(serializer(), this)

    companion object {
        /** What [write] has written; null when it can't be read. */
        fun read(text: String): Margins? = try {
            Json.decodeFromString(serializer(), text).takeIf { it.width > 0 && it.width <= 1 && it.isAny }
        } catch (_: IllegalArgumentException) {
            null
        }

        /** A page without anything cropped. */
        val WHOLE = PageBox(0.0, 0.0, 1.0, 1.0)

        /** A document that has no margins to crop. */
        val NONE = Margins(1.0, emptyList())

        /** This part of the width stays free at each side: 8 dp on a phone. */
        private const val SIDE = 8.0 / 360

        /** So much larger the text has to get, or it isn't worth it (M1). */
        private const val LEAST_GAIN = 1.05

        /** A page this much wider than the usual one doesn't count: it will be shown whole. */
        private const val ODD_ONE_OUT = 1.15

        /** Formats that differ less are the same one: the pages of a scan are never quite equal. */
        private const val SAME_FORMAT = 0.015
        private const val SAME_SHAPE = 0.05

        /** The other side of the same format comes before the same side of another one. */
        private const val OTHER_SIDE = SAME_FORMAT / 2
        private const val ROUNDING = 0.001
        private const val MOST_SAMPLES = 20

        /** At least this much of the width stays: a few words alone on a page aren't blown up. */
        private const val LEAST_WIDTH = 0.5

        private fun isOdd(page: Int): Boolean = page % 2 != 0

        /** The pages of a document to look at, spread through it; two and two, as the sides of a sheet may have different margins. */
        fun pagesToLookAt(count: Int): List<Int> =
            if (count <= MOST_SAMPLES) (0 until count).toList()
            else (0 until MOST_SAMPLES / 2).flatMap { pair -> (pair * (count - 2) / (MOST_SAMPLES / 2 - 1.0)).roundToInt().let { listOf(it, it + 1) } }

        /** The margins common to the pages looked at; [NONE] when cropping them would gain next to nothing. */
        fun of(samples: List<Sample>): Margins {
            val printed = samples.mapNotNull { sample -> sample.print?.let { sample to it } }
            if (printed.isEmpty()) return NONE
            val most = middle(printed.map { (_, print) -> print.right - print.left }) * ODD_ONE_OUT
            val formats = ArrayList<Double>()
            val sides = printed.filter { (_, print) -> print.right - print.left <= most }.groupBy { (sample, _) ->
                val format = formats.firstOrNull { abs(it - sample.ratio) <= SAME_FORMAT * it } ?: sample.ratio.also { formats += it }
                format to isOdd(sample.page)
            }
            val prints = sides.mapNotNull { (side, all) ->
                // One that lies elsewhere doesn't count either
                val left = middle(all.map { (_, print) -> print.left })
                val right = middle(all.map { (_, print) -> print.right })
                val usual = all.map { (_, print) -> print }.filter { max(it.right, right) - min(it.left, left) <= most }
                if (usual.isEmpty()) null else side to PageBox(usual.minOf { it.left }, usual.minOf { it.top }, usual.maxOf { it.right }, usual.maxOf { it.bottom })
            }
            val width = ((prints.maxOfOrNull { (_, print) -> print.right - print.left } ?: return NONE) / (1 - 2 * SIDE)).coerceAtLeast(LEAST_WIDTH)
            if (width * LEAST_GAIN > 1) return NONE
            return Margins(width, prints.map { (side, print) ->
                val (ratio, isOdd) = side
                val room = SIDE * width / ratio
                Part(ratio, isOdd, ((print.left + print.right - width) / 2).coerceIn(0.0, 1 - width), max(0.0, print.top - room), min(1.0, print.bottom + room))
            })
        }

        private fun middle(values: List<Double>): Double = values.sorted()[(values.size - 1) / 2]
    }
}

/**
 * Where on a page there is anything at all, text or not (LOGIKA §5h, M2): the box around everything that isn't the color its edges have. Null for a blank page. What a scan has at its edges counts too, only single specks of dust don't (M5).
 */
fun printOn(pixels: Pixels): PageBox? {
    val width = pixels.width
    val height = pixels.height
    val colors = pixels.colors
    if (width < SMALLEST_PAGE || height < SMALLEST_PAGE) return Margins.WHOLE
    fun red(color: Int) = color shr 16 and 0xFF
    fun green(color: Int) = color shr 8 and 0xFF
    fun blue(color: Int) = color and 0xFF
    fun light(color: Int) = (red(color) + 2 * green(color) + blue(color)) / 4

    // The outermost pixels aren't quite the page's own: its size isn't a whole number of them
    val edge = ArrayList<Int>(4 * (width + height))
    for (y in 1 until height - 1) for (x in 1 until width - 1) if (y <= EDGE || y >= height - 1 - EDGE || x <= EDGE || x >= width - 1 - EDGE) edge += colors[y * width + x]
    val counts = IntArray(256)
    for (color in edge) counts[light(color)]++
    val peak = (0..255).maxBy { at -> (max(0, at - PAPER_NOISE)..min(255, at + PAPER_NOISE)).sumOf { counts[it] } }
    val paper = edge.filter { abs(light(it) - peak) <= PAPER_NOISE }
    val red = paper.sumOf { red(it) } / paper.size
    val green = paper.sumOf { green(it) } / paper.size
    val blue = paper.sumOf { blue(it) } / paper.size
    fun differs(color: Int, by: Int) = abs(red(color) - red) > by || abs(green(color) - green) > by || abs(blue(color) - blue) > by

    // Pale print counts too, as far as it can be told from the grain and the shadows of a scan
    val noise = edge.map { max(abs(red(it) - red), max(abs(green(it) - green), abs(blue(it) - blue))) }.sorted()[edge.size / 2]
    val least = (NOISE_MARGIN * noise).coerceIn(PALE_PRINT, SCANNED_PRINT)
    val marked = BooleanArray(width * height)
    for (y in 1 until height - 1) for (x in 1 until width - 1) marked[y * width + x] = differs(colors[y * width + x], least)
    // A page made on a computer has no dust: all of its paper is one color
    val dust = if (counts.max() >= paper.size * ONE_COLOR) 0 else ceil(width * SPECK).toInt()
    val near = ceil(width * NEAR_PRINT).toInt()
    val (specks, patches) = patchesOf(marked, width).partition { it.width <= dust && it.height <= dust }
    if (patches.isEmpty()) return null
    var left = patches.minOf { it.left }
    var right = patches.maxOf { it.right }
    var top = patches.minOf { it.top }
    var bottom = patches.maxOf { it.bottom }
    // What is no larger than dust counts only beside print, where it can be a list's bullet
    val beside = specks.filter { it.right > left - near && it.left < right + near && it.bottom > top - near && it.top < bottom + near }
    for (speck in beside) {
        left = min(left, speck.left)
        right = max(right, speck.right)
        top = min(top, speck.top)
        bottom = max(bottom, speck.bottom)
    }
    // The outermost pixels weren't looked at
    return PageBox(
        if (left == 1) 0.0 else left.toDouble() / width,
        if (top == 1) 0.0 else top.toDouble() / height,
        if (right == width - 1) 1.0 else right.toDouble() / width,
        if (bottom == height - 1) 1.0 else bottom.toDouble() / height,
    )
}

/** The boxes around what touches each other among the [marked] pixels, none of which is at an edge. */
private fun patchesOf(marked: BooleanArray, width: Int): List<PageRect> {
    val seen = BooleanArray(marked.size)
    val patch = IntArray(marked.size)
    val found = ArrayList<PageRect>()
    for (start in marked.indices) {
        if (!marked[start] || seen[start]) continue
        var left = width
        var right = 0
        var bottom = 0
        var next = 0
        var count = 1
        patch[0] = start
        seen[start] = true
        while (next < count) {
            val at = patch[next++]
            left = min(left, at % width)
            right = max(right, at % width)
            bottom = max(bottom, at / width)
            for (row in -width..width step width) for (near in at + row - 1..at + row + 1) if (marked[near] && !seen[near]) {
                seen[near] = true
                patch[count++] = near
            }
        }
        // The first one found lies highest
        found += PageRect(left, start / width, right + 1 - left, bottom + 1 - start / width)
    }
    return found
}

private const val SMALLEST_PAGE = 16
private const val EDGE = 2
private const val PAPER_NOISE = 8
private const val ONE_COLOR = 0.99
private const val NOISE_MARGIN = 6
private const val PALE_PRINT = 8
private const val SCANNED_PRINT = 32

// In parts of the page's width: a millimeter of A4, less than the smallest digit is high, and some seven millimeters
private const val SPECK = 1 / 210.0
private const val NEAR_PRINT = 1 / 28.0
