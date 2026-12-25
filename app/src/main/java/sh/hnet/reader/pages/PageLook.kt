package sh.hnet.reader.pages

import kotlin.math.abs
import kotlin.math.roundToInt

/** A page's pixels, 0xAARRGGBB row by row; the soft picture of the page is enough. */
class Pixels(val width: Int, val height: Int, val colors: IntArray)

/**
 * What of a page is turned over in dark pages and what isn't (LOGIKA §5d).
 *
 * @param white The page's own paper, 0xRRGGBB: white, but of a scan the color the paper has there
 * @param photos The parts that keep their colors and are only dimmed
 */
data class PageLook(val white: Int, val photos: List<PageBox>) {
    /** Whether a point of the page, in fractions of its size, belongs to a photo. */
    fun isPhoto(across: Double, down: Double): Boolean = photos.any { across >= it.left && across < it.right && down >= it.top && down < it.bottom }

    companion object {
        /** Print on white paper. */
        val PLAIN = PageLook(DarkTone.WHITE, emptyList())
        private val PHOTO = PageLook(DarkTone.WHITE, listOf(PageBox(0.0, 0.0, 1.0, 1.0)))

        /** A picture that covers this much of the page is a scan of it. */
        private const val SCAN_COVERS = 0.8

        /**
         * Looks at a page: the file says where its [pictures] lie, the [pixels] what is in them. A drawing on white is turned over like the text around it, a photo isn't; a scan is taken for a page of its own, on its own paper and with photos of its own.
         */
        fun of(pixels: Pixels, pictures: List<PageBox>): PageLook {
            val whole = joined(pictures)
            return when {
                whole.isEmpty() -> PLAIN
                whole.any { it.area >= SCAN_COVERS } -> ofScan(pixels)
                else -> PageLook(DarkTone.WHITE, whole.filter { isPhoto(pixels, it) })
            }
        }

        private val PageBox.area: Double get() = (right - left) * (bottom - top)

        /** Pictures cut into strips or squares, as many programs write them, put together again. */
        internal fun joined(pictures: List<PageBox>): List<PageBox> {
            fun near(one: Double, other: Double) = abs(one - other) < SEAM
            fun join(boxes: List<PageBox>, meet: (PageBox, PageBox) -> Boolean): List<PageBox> {
                val joined = ArrayList<PageBox>()
                for (box in boxes) {
                    val at = joined.indexOfLast { meet(it, box) }
                    if (at < 0) joined += box else joined[at] = joined[at].let { PageBox(minOf(it.left, box.left), minOf(it.top, box.top), maxOf(it.right, box.right), maxOf(it.bottom, box.bottom)) }
                }
                return joined
            }
            val rows = join(pictures.sortedBy { it.left }) { one, next -> near(one.top, next.top) && near(one.bottom, next.bottom) && next.left <= one.right + SEAM }
            return join(rows.sortedBy { it.top }) { one, next -> near(one.left, next.left) && near(one.right, next.right) && next.top <= one.bottom + SEAM }
        }

        private const val SEAM = 0.005

        /** A picture on a page of print. When in doubt it is a photo: a drawing left as it is can still be read, a face turned over can't. */
        private fun isPhoto(pixels: Pixels, box: PageBox): Boolean {
            val area = pixels.area(box)
            // A bullet, a letter drawn as a picture
            if (area.width < SMALLEST || area.height < SMALLEST) return false
            fun isLight(line: Area, part: Double): Boolean {
                var light = 0
                line.each(pixels) { if (minOf(it shr 16 and 0xFF, it shr 8 and 0xFF, it and 0xFF) >= PICTURE_WHITE) light++ }
                return light >= line.size * part
            }
            // Much of it white, or its corners at least: a round sign has little more
            val across = (area.width / CORNER).coerceAtLeast(1)
            val down = (area.height / CORNER).coerceAtLeast(1)
            val corners = listOf(area.left, area.right - across).flatMap { left -> listOf(area.top, area.bottom - down).map { top -> Area(left, top, left + across, top + down) } }
            if (!isLight(area, DRAWING_LIGHT) && !corners.all { isLight(it, CORNER_LIGHT) }) return true
            return photosIn(pixels, area, paper = 255).sumOf { it.size } >= area.size * PHOTO_IN_PICTURE
        }

        /** Print on old paper is turned over whatever the paper's yellow, with the photos in it left out; a page that is mostly a photo is one. */
        private fun ofScan(pixels: Pixels): PageLook {
            val counts = IntArray(256)
            for (color in pixels.colors) counts[luma(color)]++
            // The light that most of the page has
            val peak = (LIGHTEST_INK..255 - PAPER_NOISE).maxBy { at -> (at - PAPER_NOISE..at + PAPER_NOISE).sumOf { counts[it] } }
            var red = 0L
            var green = 0L
            var blue = 0L
            var count = 0
            for (color in pixels.colors) if (abs(luma(color) - peak) <= PAPER_NOISE) {
                red += color shr 16 and 0xFF
                green += color shr 8 and 0xFF
                blue += color and 0xFF
                count++
            }
            val all = pixels.area(PageBox(0.0, 0.0, 1.0, 1.0))
            // Print stands on paper with margins; the light of a photo is spread over its shades and reaches its edges only here and there
            val across = (pixels.width * MARGIN).roundToInt().coerceAtLeast(1)
            val down = (pixels.height * MARGIN).roundToInt().coerceAtLeast(1)
            var margins = 0
            var bare = 0
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) if (y < down || y >= pixels.height - down || x < across || x >= pixels.width - across) {
                margins++
                if (luma(pixels.colors[y * pixels.width + x]) >= peak - PRINT_CONTRAST) bare++
            }
            // Nothing light at all, or hardly anything: a dark picture, with or without print on it
            if (count < pixels.colors.size * LEAST_PAPER) return PHOTO
            if (count < pixels.colors.size * PAPER_COVERS && bare < margins * BARE_MARGINS) return PHOTO
            val photos = photosIn(pixels, all, paper = peak)
            if (photos.sumOf { it.size } >= all.size * PHOTO_PAGE) return PHOTO
            // A little darker than it is, so that its grain disappears
            fun part(sum: Long) = (sum.toDouble() / count * SMOOTHED).roundToInt()
            return PageLook(part(red) shl 16 or (part(green) shl 8) or part(blue), photos.map { PageBox(it.left.toDouble() / pixels.width, it.top.toDouble() / pixels.height, it.right.toDouble() / pixels.width, it.bottom.toDouble() / pixels.height) })
        }

        /** In pixels; [right] and [bottom] are the first ones outside. */
        private class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
            val width: Int get() = right - left
            val height: Int get() = bottom - top
            val size: Int get() = width * height

            inline fun each(pixels: Pixels, action: (Int) -> Unit) {
                for (y in top until bottom) for (x in left until right) action(pixels.colors[y * pixels.width + x])
            }
        }

        private fun Pixels.area(box: PageBox): Area {
            val left = (box.left * width).roundToInt().coerceIn(0, width)
            val top = (box.top * height).roundToInt().coerceIn(0, height)
            return Area(left, top, (box.right * width).roundToInt().coerceIn(left, width), (box.bottom * height).roundToInt().coerceIn(top, height))
        }

        private fun luma(color: Int): Int = ((color shr 16 and 0xFF) * 54 + (color shr 8 and 0xFF) * 183 + (color and 0xFF) * 19) shr 8

        /**
         * The photos within an [area] on [paper] of this lightness. Squares of it are looked at: print always has paper between its lines, a photo has none. Squares without paper that touch make a photo when they are enough, fill a rectangle and have many shades; a field of one light shade has print on it. A dark one isn't turned over either: it is dark already.
         */
        private fun photosIn(pixels: Pixels, area: Area, paper: Int): List<Area> {
            val side = (pixels.width / SQUARES).coerceAtLeast(SMALLEST_SQUARE)
            val columns = area.width / side
            val rows = area.height / side
            if (columns < LEAST_SQUARES || rows < LEAST_SQUARES) return emptyList()
            fun square(column: Int, row: Int) = Area(area.left + column * side, area.top + row * side, area.left + (column + 1) * side, area.top + (row + 1) * side)

            val covered = BooleanArray(columns * rows)
            val shades = Array(columns * rows) { IntArray(256 / SHADE + 2) }
            for (row in 0 until rows) for (column in 0 until columns) {
                val at = row * columns + column
                var bare = 0
                square(column, row).each(pixels) { color ->
                    val luma = luma(color)
                    if (luma >= paper - PRINT_CONTRAST) bare++
                    shades[at][luma / SHADE]++
                }
                covered[at] = bare < side * side * BARE
            }

            val photos = ArrayList<Area>()
            val queue = ArrayDeque<Int>()
            for (start in covered.indices) {
                if (!covered[start]) continue
                var count = 0
                val all = IntArray(256 / SHADE + 2)
                var left = columns
                var right = -1
                var top = rows
                var bottom = -1
                covered[start] = false
                queue += start
                while (queue.isNotEmpty()) {
                    val at = queue.removeFirst()
                    val column = at % columns
                    val row = at / columns
                    count++
                    shades[at].forEachIndexed { shade, pixels -> all[shade] += pixels }
                    left = minOf(left, column)
                    right = maxOf(right, column)
                    top = minOf(top, row)
                    bottom = maxOf(bottom, row)
                    fun visit(column: Int, row: Int) {
                        if (column !in 0 until columns || row !in 0 until rows || !covered[row * columns + column]) return
                        covered[row * columns + column] = false
                        queue += row * columns + column
                    }
                    visit(column - 1, row)
                    visit(column + 1, row)
                    visit(column, row - 1)
                    visit(column, row + 1)
                }
                val wide = right - left + 1
                val high = bottom - top + 1
                if (wide < LEAST_SQUARES || high < LEAST_SQUARES || count < wide * high * FILLED) continue
                // One shade and the next to it
                val most = (0 until all.lastIndex).maxBy { all[it] + all[it + 1] }
                if (most * SHADE > LIGHTEST_INK && all[most] + all[most + 1] > count * side * side * EVEN) continue
                photos += grown(pixels, Area(square(left, top).left, square(left, top).top, square(right, bottom).right, square(right, bottom).bottom), area, side, paper)
            }
            return photos
        }

        /** The squares end somewhere within the photo's edge: out to where the paper begins. */
        private fun grown(pixels: Pixels, photo: Area, within: Area, most: Int, paper: Int): Area {
            fun isCovered(line: Area): Boolean {
                var bare = 0
                line.each(pixels) { if (luma(it) >= paper - PRINT_CONTRAST) bare++ }
                return bare * 2 < line.size
            }
            var left = photo.left
            var top = photo.top
            var right = photo.right
            var bottom = photo.bottom
            while (left > maxOf(within.left, photo.left - most) && isCovered(Area(left - 1, photo.top, left, photo.bottom))) left--
            while (right < minOf(within.right, photo.right + most) && isCovered(Area(right, photo.top, right + 1, photo.bottom))) right++
            while (top > maxOf(within.top, photo.top - most) && isCovered(Area(photo.left, top - 1, photo.right, top))) top--
            while (bottom < minOf(within.bottom, photo.bottom + most) && isCovered(Area(photo.left, bottom, photo.right, bottom + 1))) bottom++
            return Area(left, top, right, bottom)
        }

        // Pictures on a page of print

        private const val SMALLEST = 6
        private const val PICTURE_WHITE = 220
        private const val DRAWING_LIGHT = 0.4
        private const val CORNER = 8
        private const val CORNER_LIGHT = 0.5
        private const val PHOTO_IN_PICTURE = 0.25

        // Scans

        /** Paper isn't darker than this. */
        private const val LIGHTEST_INK = 110
        private const val PAPER_NOISE = 8
        private const val LEAST_PAPER = 0.1
        private const val PAPER_COVERS = 0.4
        private const val MARGIN = 0.03
        private const val BARE_MARGINS = 0.6
        private const val PHOTO_PAGE = 0.6
        private const val SMOOTHED = 0.96

        // Squares: about 16 dp on a page as wide as the phone

        private const val SQUARES = 25
        private const val SMALLEST_SQUARE = 6
        private const val LEAST_SQUARES = 3
        private const val PRINT_CONTRAST = 28
        private const val SHADE = 10
        private const val BARE = 0.1
        private const val EVEN = 0.5
        private const val FILLED = 0.6
    }
}
