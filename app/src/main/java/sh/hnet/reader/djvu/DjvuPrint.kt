package sh.hnet.reader.djvu

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.structure.PdfArray
import sh.hnet.reader.structure.PdfBoolean
import sh.hnet.reader.structure.PdfDictionary
import sh.hnet.reader.structure.PdfName
import sh.hnet.reader.structure.PdfNumber
import sh.hnet.reader.structure.PdfObject
import sh.hnet.reader.structure.PdfOutput
import sh.hnet.reader.structure.PdfReference
import sh.hnet.reader.structure.PdfString
import sh.hnet.reader.structure.PdfWriting

/**
 * Pages of a DjVu as a PDF, the only thing the system prints (LOGIKA §5j, V12). A page stays in its layers: the letters with every pixel of the scan, as sharp as the printer can make them, over the picture of the paper.
 *
 * @param decode Takes a page apart
 * @param jpeg Packs a picture as a JPEG
 */
class DjvuPrint(private val decode: (Int) -> PageLayers, private val jpeg: (Pixels) -> ByteArray) {
    /**
     * Writes [pages], each done before the next is begun, so that only one is in memory.
     *
     * @param isDraft For the screen: small pictures of the pages, ready much sooner
     * @param onStep Called again and again; it throws when nobody waits for the rest
     */
    fun write(pages: List<Int>, out: OutputStream, isDraft: Boolean, onStep: () -> Unit) {
        val output = PdfOutput(out, position = 0, next = 1, packs = false, encryption = null)
        output.write("%PDF-1.4\n%âãÏÓ\n")
        val tree = output.newNumber()
        val painter = PagePainter()
        val sheets = pages.map { page ->
            onStep()
            val layers = layers(page, isDraft)
            val sheet = Sheet(output, tree, layers?.info ?: UNKNOWN)
            // One on which nothing can be read stays empty, so that the others keep their places
            if (layers != null && !layers.isUnreadable) if (isDraft) sheet.sketch(layers, painter) else sheet.draw(layers, onStep)
            sheet.end()
        }
        output.add(tree, PdfDictionary(mapOf("Type" to PdfName("Pages"), "Kids" to PdfArray(sheets), "Count" to number(sheets.size))))
        val catalog = output.newNumber()
        output.add(catalog, PdfDictionary(mapOf("Type" to PdfName("Catalog"), "Pages" to PdfReference(tree, 0))))
        output.finish(mapOf("Root" to PdfWriting.bytes(PdfReference(catalog, 0))))
    }

    /** Null for a page that doesn't even say how large it is. */
    private fun layers(page: Int, isDraft: Boolean): PageLayers? = try {
        // Nobody would see on paper that a part is missing only for want of memory
        decode(page).takeIf { isDraft || !it.isShort } ?: decode(page).also { if (it.isShort) throw OutOfMemoryError("No memory for page ${page + 1}") }
    } catch (_: DjvuFormatException) {
        null
    }

    /** One page of the PDF: its pictures are written at once, what is drawn is gathered until its [end]. */
    private inner class Sheet(private val output: PdfOutput, private val tree: Int, private val info: DjvuInfo) {
        private val scale = minOf(info.scale, MOST_POINTS / maxOf(info.width, info.height))
        private val width = info.shownWidth * scale
        private val height = info.shownHeight * scale
        private val drawing = StringBuilder("0 0 ${numbers(width, height)} re W n\n")
        private val pictures = LinkedHashMap<String, PdfObject>()

        /** A small picture of all the page, from the first pieces of [layers]. */
        fun sketch(layers: PageLayers, painter: PagePainter) {
            val size = minOf(1.0, DRAFT_SIDE / maxOf(info.width, info.height))
            val wide = (info.shownWidth * size).toInt().coerceAtLeast(1)
            val high = (info.shownHeight * size).toInt().coerceAtLeast(1)
            val picture = Pixels(wide, high, IntArray(wide * high))
            painter.paint(layers, picture.colors, wide, high, wide, high, 0, 0)
            put(photo(picture), numbers(width, 0.0, 0.0, height, 0.0, 0.0))
        }

        fun draw(layers: PageLayers, onStep: () -> Unit) {
            while (layers.refine()) onStep()
            layers.background?.let { spread(it, photo(it.at(1.0).first)) }
            onStep()
            val mask = layers.mask?.takeIf { it.blits.isNotEmpty() } ?: return
            val letters = Letters(mask, layers.palette)
            val inks = layers.inks
            val color = letters.colors.singleOrNull()
            // The colors may reach over the page's edges, and a stencil always lies over all of its picture: it has to be as large
            val (across, down) = inks?.step(info) ?: (0.0 to 0.0)
            val wide = if (inks != null) (inks.width * across * mask.width / info.width).roundToInt() else if (color != null) mask.width else letters.wide * letters.cell
            val high = if (inks != null) (inks.height * down * mask.height / info.height).roundToInt() else if (color != null) mask.height else letters.high * letters.cell
            val stencil = output.newNumber().also { output.addPacked(it, picture(wide, high, 1) + mapOf("ImageMask" to PdfBoolean(true), "Filter" to FLATE), letters.stencil(wide, high)) }
            onStep()
            if (inks == null && color != null) drawing.append(numbers((color shr 16 and 0xFF) / 255.0, (color shr 8 and 0xFF) / 255.0, (color and 0xFF) / 255.0)).append(" rg\n")
            val seen = if (inks != null) flat(inks.at(1.0).first, stencil) else if (color != null) stencil else colored(letters, stencil)
            lay(seen, wide.toDouble() * info.width / mask.width, high.toDouble() * info.height / mask.height)
        }

        private fun spread(picture: LayerPicture, number: Int) {
            val (across, down) = picture.step(info)
            lay(number, picture.width * across, picture.height * down)
        }

        /** A picture from the page's corner over so many of its pixels each way, turned with the page. */
        private fun lay(picture: Int, across: Double, down: Double) {
            val a = across * scale
            val d = down * scale
            put(
                picture,
                when (info.turns) {
                    0 -> numbers(a, 0.0, 0.0, d, 0.0, height - d)
                    1 -> numbers(0.0, -a, d, 0.0, width - d, height)
                    2 -> numbers(-a, 0.0, 0.0, -d, width, d)
                    else -> numbers(0.0, a, -d, 0.0, d, 0.0)
                },
            )
        }

        private fun put(picture: Int, matrix: String) {
            val name = "P${pictures.size}"
            pictures[name] = PdfReference(picture, 0)
            drawing.append("q $matrix cm /$name Do Q\n")
        }

        /** A picture of the paper, smoothed where it is shown larger, as on the screen. */
        private fun photo(pixels: Pixels): Int =
            if (maxOf(pixels.width, pixels.height) > LONGEST_JPEG) flat(pixels)
            else output.newNumber().also { output.addPacked(it, picture(pixels.width, pixels.height, 8) + mapOf("ColorSpace" to RGB, "Interpolate" to PdfBoolean(true), "Filter" to PdfName("DCTDecode")), jpeg(pixels)) }

        /** The same with every color as it is; with a [stencil] it is seen only where that has letters. */
        private fun flat(pixels: Pixels, stencil: Int? = null): Int {
            val row = ByteArray(3 * pixels.width)
            val packed = packed(pixels.height) { y ->
                for (x in 0 until pixels.width) {
                    val color = pixels.colors[y * pixels.width + x]
                    row[3 * x] = (color shr 16).toByte()
                    row[3 * x + 1] = (color shr 8).toByte()
                    row[3 * x + 2] = color.toByte()
                }
                row
            }
            val seen = if (stencil == null) emptyMap() else mapOf("Mask" to PdfReference(stencil, 0))
            return output.newNumber().also { output.addPacked(it, picture(pixels.width, pixels.height, 8) + mapOf("ColorSpace" to RGB, "Interpolate" to PdfBoolean(true), "Filter" to FLATE) + seen, packed) }
        }

        /** The colors of the [letters], seen through their [stencil]. */
        private fun colored(letters: Letters, stencil: Int): Int {
            val table = listOf(BLACK) + letters.colors
            val space = PdfArray(listOf(PdfName("Indexed"), RGB, number(table.lastIndex), PdfString(ByteArray(3 * table.size) { (table[it / 3] shr 16 - 8 * (it % 3)).toByte() })))
            val places = letters.places()
            val row = ByteArray(letters.wide)
            val packed = packed(letters.high) { y -> places.copyInto(row, 0, y * row.size, (y + 1) * row.size) }
            return output.newNumber().also { output.addPacked(it, picture(letters.wide, letters.high, 8) + mapOf("ColorSpace" to space, "Filter" to FLATE, "Mask" to PdfReference(stencil, 0)), packed) }
        }

        /** Writes the page itself. */
        fun end(): PdfReference {
            val content = output.newNumber()
            output.addStream(content, emptyMap(), drawing.toString().toByteArray())
            val page = output.newNumber()
            output.add(
                page,
                PdfDictionary(
                    mapOf(
                        "Type" to PdfName("Page"),
                        "Parent" to PdfReference(tree, 0),
                        "MediaBox" to PdfArray(listOf(0.0, 0.0, width, height).map(::PdfNumber)),
                        "Resources" to PdfDictionary(mapOf("XObject" to PdfDictionary(pictures))),
                        "Contents" to PdfReference(content, 0),
                    ),
                ),
            )
            return PdfReference(page, 0)
        }
    }

    /** All the letters of a page put down in one picture, a bit for each pixel, and their colors in another one. */
    private class Letters(private val mask: Mask, private val palette: Palette?) {
        private val width = mask.width
        private val height = mask.height
        private val whole = Shape(width, height)

        /** All the colors there are, no more than a byte can tell apart. */
        val colors: List<Int>
        private val drops: Int

        /** How many pixels each way have a color together: one, unless the page is so large that nobody sees it. */
        val cell: Int = ceil(sqrt(width.toDouble() * height / MOST_COLORED)).toInt().coerceAtLeast(1)
        val wide = (width + cell - 1) / cell
        val high = (height + cell - 1) / cell

        init {
            val all = if (palette == null) setOf(BLACK) else mask.blits.indices.mapTo(HashSet()) { palette.color(it) }
            // Rounded until there are few enough of them
            drops = (0..7).first { bits -> all.mapTo(HashSet()) { rounded(it, bits) }.size <= MOST_COLORS }
            colors = all.map { rounded(it, drops) }.distinct()
            for (blit in mask.blits) words(blit) { word, x, y ->
                val at = y * whole.stride + (x shr 5)
                val aside = x and 31
                whole.bits[at] = whole.bits[at] or (word ushr aside)
                if (aside > 0 && (x shr 5) + 1 < whole.stride) whole.bits[at + 1] = whole.bits[at + 1] or (word shl 32 - aside)
            }
        }

        /** [color] with fewer steps in each of its parts, black and white staying what they are. */
        private fun rounded(color: Int, bits: Int): Int {
            fun part(shift: Int) = (color shr shift and 0xFF shr bits) * 0xFF / (0xFF shr bits) shl shift
            return BLACK or part(16) or part(8) or part(0)
        }

        /** The letters as a stencil of the PDF has them, where a 0 is what is painted, with nothing around them up to the size of [wide] × [high]. */
        fun stencil(wide: Int, high: Int): ByteArray {
            val line = ByteArray((wide + 7) / 8)
            return packed(high) { y ->
                for (i in line.indices) line[i] = if (y < height && i shr 2 < whole.stride) (whole.bits[y * whole.stride + (i shr 2)] shr 24 - 8 * (i and 3)).inv().toByte() else -1
                line
            }
        }

        /** Which of the [colors] is where, counted from 1, [wide] × [high] of them. Where there are no letters it is the color of one near by, so that no edge gets one of its own. */
        fun places(): ByteArray {
            val places = ByteArray(wide * high)
            val numbers = colors.withIndex().associate { (index, color) -> color to (index + 1).toByte() }
            mask.blits.forEachIndexed { index, blit ->
                val number = numbers.getValue(rounded(palette?.color(index) ?: BLACK, drops))
                words(blit) { word, x, y ->
                    val row = y / cell * wide
                    var rest = word
                    var at = x
                    while (rest != 0) {
                        val gap = rest.countLeadingZeroBits()
                        rest = rest shl gap
                        val run = rest.inv().countLeadingZeroBits()
                        if (at + gap < width) places.fill(number, row + (at + gap) / cell, row + minOf(at + gap + run - 1, width - 1) / cell + 1)
                        at += gap + run
                        rest = if (run == 32) 0 else rest shl run
                    }
                }
            }
            val none = 0.toByte()
            for (y in 0 until high) {
                val row = y * wide
                for (x in 1 until wide) if (places[row + x] == none) places[row + x] = places[row + x - 1]
                for (x in wide - 2 downTo 0) if (places[row + x] == none) places[row + x] = places[row + x + 1]
            }
            for (y in 1 until high) if (places[y * wide] == none) places.copyInto(places, y * wide, (y - 1) * wide, y * wide)
            for (y in high - 2 downTo 0) if (places[y * wide] == none) places.copyInto(places, y * wide, (y + 1) * wide, (y + 2) * wide)
            return places
        }

        /** The parts of a shape that lie on the page, up to 32 pixels in a row at a time, the highest bit being the one at x. */
        private inline fun words(blit: Blit, use: (word: Int, x: Int, y: Int) -> Unit) {
            val shape = blit.shape
            for (row in maxOf(0, -blit.top) until minOf(shape.height, height - blit.top)) for (i in 0 until shape.stride) {
                var word = shape.bits[row * shape.stride + i]
                val own = shape.width - 32 * i
                if (own < 32) word = word and (-1 shl 32 - own)
                var x = blit.left + 32 * i
                if (x < 0) {
                    word = if (x > -32) word shl -x else 0
                    x = 0
                }
                if (word != 0 && x < width) use(word, x, blit.top + row)
            }
        }
    }

    private companion object {
        val RGB = PdfName("DeviceRGB")
        val FLATE = PdfName("FlateDecode")

        /** An A4 in place of a page that doesn't even say how large it is. */
        val UNKNOWN = DjvuInfo(595, 842, 72, DjvuFile.GAMMA, 0, 0)

        /** The format allows no larger page. */
        const val MOST_POINTS = 14_400.0

        /** The longer side of a page's picture for the screen. */
        const val DRAFT_SIDE = 800.0

        /** An A4 at 400 dots per inch has a color for each pixel. */
        const val MOST_COLORED = 16_000_000

        /** With one number for no color a byte can tell so many of them apart. */
        const val MOST_COLORS = 255

        /** A JPEG can't be longer than 65,500 pixels. */
        const val LONGEST_JPEG = 65_000

        fun number(value: Int) = PdfNumber(value.toDouble())

        fun numbers(vararg values: Double): String = values.joinToString(" ", transform = PdfWriting::number)

        fun picture(width: Int, height: Int, bits: Int): Map<String, PdfObject> = mapOf("Type" to PdfName("XObject"), "Subtype" to PdfName("Image"), "Width" to number(width), "Height" to number(height), "BitsPerComponent" to number(bits))

        /** Rows of a picture packed one by one. */
        inline fun packed(rows: Int, row: (Int) -> ByteArray): ByteArray {
            val deflater = Deflater(Deflater.BEST_SPEED)
            try {
                val packed = ByteArrayOutputStream()
                DeflaterOutputStream(packed, deflater, 1 shl 16).use { for (y in 0 until rows) it.write(row(y)) }
                return packed.toByteArray()
            } finally {
                deflater.end()
            }
        }
    }
}
