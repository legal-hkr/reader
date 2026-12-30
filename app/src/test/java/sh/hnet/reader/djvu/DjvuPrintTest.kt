package sh.hnet.reader.djvu

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.structure.ByteArraySource
import sh.hnet.reader.structure.ByteSource
import sh.hnet.reader.structure.PdfArray
import sh.hnet.reader.structure.PdfDictionary
import sh.hnet.reader.structure.PdfNumber
import sh.hnet.reader.structure.PdfObject
import sh.hnet.reader.structure.PdfStream
import sh.hnet.reader.structure.PdfString
import sh.hnet.reader.structure.PdfStructure
import sh.hnet.reader.structure.WholeSource

/** What a DjVu looks like as a PDF is compared with DjVuLibre by Temp/Reader/djvu/proba/porownaj-druk.py; here is what can go wrong without a look. */
class DjvuPrintTest {
    private fun read(name: String) = DjvuFile.read(ByteArraySource(checkNotNull(javaClass.getResourceAsStream("/djvu/$name.djvu")).use { it.readBytes() }))

    private val packed = ArrayList<Pixels>()

    private fun print(file: DjvuFile, pages: List<Int> = (0 until file.pageCount).toList(), isDraft: Boolean = false, onStep: () -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream()
        DjvuPrint(PageDecoder(file) { null }::decode) { packed += it; byteArrayOf(1, 2, 3) }.write(pages, out, isDraft, onStep)
        return out.toByteArray()
    }

    private fun print(page: PageLayers): ByteArray = ByteArrayOutputStream().also { DjvuPrint({ page }) { byteArrayOf(1) }.write(listOf(0), it, isDraft = false) {} }.toByteArray()

    /** A page of what was written: its size, what is drawn on it, its pictures. */
    private class Sheet(val width: Double, val height: Double, val drawing: String, val pictures: Map<String, Picture>) {
        /** Where on the sheet a point of a picture is, counted from its top left corner, 1 being all of it. */
        fun place(picture: String, across: Double, down: Double): Pair<Double, Double> {
            val matrix = checkNotNull(Regex("q (.*) cm /$picture Do").find(drawing)).groupValues[1].split(' ').map { it.toDouble() }
            return matrix[0] * across + matrix[2] * (1 - down) + matrix[4] to matrix[1] * across + matrix[3] * (1 - down) + matrix[5]
        }
    }

    /** [mask]: the stencil its colors are seen through. */
    private class Picture(val entries: PdfDictionary, val content: ByteArray?, val mask: Picture?) {
        val width = (entries["Width"] as PdfNumber).value.toInt()
        val height = (entries["Height"] as PdfNumber).value.toInt()

        /** What it paints letters with; null for a picture of the paper. */
        val stencil: Picture? get() = if ("ImageMask" in entries.entries) this else mask

        /** The color of a pixel of the letters' colors. */
        fun color(x: Int, y: Int): Int {
            val table = ((entries["ColorSpace"] as PdfArray).items[3] as PdfString).bytes
            val at = 3 * (content!![y * width + x].toInt() and 0xFF)
            return BLACK or (table[at].toInt() and 0xFF shl 16) or (table[at + 1].toInt() and 0xFF shl 8) or (table[at + 2].toInt() and 0xFF)
        }

        /** Whether a stencil paints there. */
        fun paints(x: Int, y: Int): Boolean = content!![y * ((width + 7) / 8) + x / 8].toInt() shr 7 - x % 8 and 1 == 0
    }

    private fun sheets(bytes: ByteArray): List<Sheet> {
        val file = checkNotNull(PdfStructure.read(ByteArraySource(bytes), null))
        assertTrue(file.isSound)
        val tree = file.resolve(file.root!!["Pages"]) as PdfDictionary
        val leaves = (tree["Kids"] as PdfArray).items
        assertEquals(leaves.size, (tree["Count"] as PdfNumber).value.toInt())
        return leaves.map { leaf ->
            val page = file.resolve(leaf) as PdfDictionary
            val box = (page["MediaBox"] as PdfArray).items.map { (it as PdfNumber).value }
            fun picture(value: PdfObject): Picture = (file.resolve(value) as PdfStream).dictionary.let { entries -> Picture(entries, file.content(value, MOST), entries["Mask"]?.let(::picture)) }
            val pictures = ((page["Resources"] as PdfDictionary)["XObject"] as PdfDictionary).entries.mapValues { picture(it.value) }
            Sheet(box[2], box[3], String(checkNotNull(file.content(page["Contents"], MOST))), pictures)
        }
    }

    /** The page's black parts at their own size, by the code that draws it on the screen. */
    private fun letters(file: DjvuFile, page: Int): Pair<Mask, IntArray> {
        val layers = PageDecoder(file) { null }.decode(page)
        val mask = layers.mask!!
        val bare = PageLayers(DjvuInfo(mask.width, mask.height, 300, DjvuFile.GAMMA, 0, 24), null, mask, null, null, isShort = false, isUnreadable = false)
        return mask to IntArray(mask.width * mask.height).also { PagePainter().paint(bare, it, mask.width, mask.height, mask.width, mask.height, 0, 0) }
    }

    @Test
    fun theLettersHaveEveryPixelOfTheScan() {
        val file = read("letters")
        val stencil = sheets(print(file)).single().pictures.values.single()
        val (mask, seen) = letters(file, 0)
        assertEquals(mask.width to mask.height, stencil.width to stencil.height)
        for (y in 0 until mask.height) for (x in 0 until mask.width) assertEquals("at $x, $y", seen[y * mask.width + x] != -1, stencil.paints(x, y))
    }

    @Test
    fun everyLetterHasItsColor() {
        fun square(size: Int) = Shape(size, size).also { for (y in 0 until size) it.fill(0, size, y) }
        // The red one hangs over the left edge, the white one lies over it and hangs over the lower edge
        val red = BLACK or 0xC01020
        val mask = Mask(70, 50, listOf(Blit(square(40), -4, 6), Blit(square(33), 20, 30)))
        val layers = PageLayers(DjvuInfo(70, 50, 72, DjvuFile.GAMMA, 0, 24), null, mask, Palette(intArrayOf(red, -1), intArrayOf(0, 1)), null, isShort = false, isUnreadable = false)
        val picture = sheets(print(layers)).single().pictures.values.single()
        assertEquals(70 to 50, picture.width to picture.height)
        for (y in 0 until 50) for (x in 0 until 70) {
            val isWhite = x in 20 until 53 && y >= 30
            val isRed = !isWhite && x < 36 && y in 6 until 46
            assertEquals("at $x, $y", isWhite || isRed, picture.stencil!!.paints(x, y))
            if (isWhite || isRed) assertEquals("at $x, $y", if (isWhite) -1 else red, picture.color(x, y))
        }
        // Beside a letter there is its color too, or its edge would get another one
        assertEquals(red, picture.color(36, 10))
        assertEquals(-1, picture.color(69, 49))
    }

    @Test
    fun moreColorsThanAByteTellsApartAreRounded() {
        val dot = Shape(1, 1).also { it.fill(0, 1, 0) }
        val colors = IntArray(600) { BLACK or (it % 256 shl 16) or (it / 256 * 100) }
        val layers = PageLayers(DjvuInfo(600, 1, 72, DjvuFile.GAMMA, 0, 24), null, Mask(600, 1, List(600) { Blit(dot, it, 0) }), Palette(colors, IntArray(600) { it }), null, isShort = false, isUnreadable = false)
        val picture = sheets(print(layers)).single().pictures.values.single()
        // Paper stays white, letters stay black
        assertEquals(-1, print(PageLayers(layers.info, null, Mask(600, 1, List(600) { Blit(dot, it, 0) }), Palette(IntArray(600) { if (it == 0) -1 else colors[it] }, IntArray(600) { it }), null, isShort = false, isUnreadable = false)).let { sheets(it).single().pictures.values.single().color(0, 0) })
        assertEquals(BLACK, picture.color(0, 0))
        for (x in 0 until 600) for (part in listOf(16, 8, 0)) assertEquals("at $x", (colors[x] shr part and 0xFF).toDouble(), (picture.color(x, 0) shr part and 0xFF).toDouble(), 8.0)
    }

    @Test
    fun aTurnedPageLiesAsOnTheScreen() {
        fun corners(name: String): List<Pair<Boolean, Boolean>> {
            val sheet = sheets(print(read(name))).single()
            assertEquals(name != "turned-180", sheet.height > sheet.width)
            // The letters' upper left corner, then their upper right one: whether to the right on the sheet, whether at the top
            val letters = sheet.pictures.entries.single { it.value.stencil != null }.key
            return listOf(0.0, 1.0).map { across -> sheet.place(letters, across, 0.0).let { (x, y) -> (x > sheet.width / 2) to (y > sheet.height / 2) } }
        }
        assertEquals(listOf(true to true, true to false), corners("turned-90"))
        assertEquals(listOf(true to false, false to false), corners("turned-180"))
        assertEquals(listOf(false to false, false to true), corners("turned-270"))
    }

    @Test
    fun colorsThatReachOverThePageDontMoveItsLetters() {
        // A picture of the colors 12 times smaller, 84 × 84, stands for 1,008 × 1,008 pixels of a page of 1,000 × 1,000
        val inks = LayerPicture(Pixels(84, 84, IntArray(84 * 84) { BLACK or 0x2040C0 }), null, Together(null))
        val dot = Shape(4, 4).also { for (y in 0 until 4) it.fill(0, 4, y) }
        val mask = Mask(1000, 1000, listOf(Blit(dot, 500, 500), Blit(dot, 996, 996)))
        val layers = PageLayers(DjvuInfo(1000, 1000, 300, DjvuFile.GAMMA, 0, 24), null, mask, null, inks, isShort = false, isUnreadable = false)
        val sheet = sheets(print(layers)).single()
        val (name, picture) = sheet.pictures.entries.single()
        val stencil = picture.stencil!!
        for (at in listOf(500, 996)) {
            assertTrue(stencil.paints(at, at) && !stencil.paints(at - 1, at) && !stencil.paints(at, at - 1))
            val (x, y) = sheet.place(name, at.toDouble() / stencil.width, at.toDouble() / stencil.height)
            assertEquals(at / 1000.0 * sheet.width, x, 0.01)
            assertEquals((1 - at / 1000.0) * sheet.height, y, 0.01)
        }
    }

    @Test
    fun aPageWithoutMemoryForAPartIsntPrinted() {
        fun page(isShort: Boolean) = PageLayers(DjvuInfo(10, 10, 72, DjvuFile.GAMMA, 0, 24), LayerPicture(Pixels(10, 10, IntArray(100) { -1 }), null, Together(null)), null, null, null, isShort, isUnreadable = false)
        assertThrows(OutOfMemoryError::class.java) { print(page(isShort = true)) }
        // The second time there may be enough
        var tries = 0
        DjvuPrint({ page(isShort = tries++ == 0) }) { byteArrayOf(1) }.write(listOf(0), ByteArrayOutputStream(), isDraft = false) {}
        assertEquals(2, tries)
    }

    @Test
    fun aFileMadeShorterMeanwhileIsntPrinted() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/djvu/shared.djvu")).use { it.readBytes() }
        var end = bytes.size
        val file = DjvuFile.read(WholeSource(object : ByteSource {
            override val size: Long = bytes.size.toLong()

            override fun read(buffer: ByteArray, at: Long): Int = ByteArraySource(bytes.copyOf(end)).read(buffer, at)
        }))
        print(file)
        end = 100
        assertThrows(IOException::class.java) { print(file) }
    }

    @Test
    fun onlyThePagesAskedForAreWritten() {
        val file = read("shared")
        val (_, second) = letters(file, 1)
        val stencil = sheets(print(file, listOf(1))).single().pictures.values.single()
        assertEquals(second.count { it != -1 }, (0 until stencil.height).sumOf { y -> (0 until stencil.width).count { stencil.paints(it, y) } })
        assertEquals(2, sheets(print(file)).size)
    }

    @Test
    fun aPageThatCantBeReadLeavesItsSheetEmpty() {
        assertTrue(sheets(print(read("empty"))).single().pictures.isEmpty())
        // It is as large as the page says
        val wide = sheets(print(PageLayers(DjvuInfo(3000, 1500, 300, DjvuFile.GAMMA, 0, 24), null, null, null, null, isShort = false, isUnreadable = true))).single()
        assertEquals(2.0, wide.width / wide.height, 0.001)
        assertEquals(595.0 to 842.0, sheets(ByteArrayOutputStream().also { DjvuPrint({ throw DjvuFormatException("Nothing") }) { byteArrayOf(1) }.write(listOf(0), it, isDraft = false) {} }.toByteArray()).single().let { it.width to it.height })
    }

    @Test
    fun forTheScreenAPageIsOneSmallPicture() {
        val sheet = sheets(print(read("layers"), isDraft = true)).single()
        assertEquals(1, sheet.pictures.size)
        assertTrue(packed.single().let { maxOf(it.width, it.height) } <= 800)
        // As large as the page for paper
        assertEquals(sheets(print(read("layers"))).single().let { it.width to it.height }, sheet.width to sheet.height)
    }

    @Test
    fun itStopsWhenNobodyWaits() {
        var steps = 0
        assertThrows(IllegalStateException::class.java) { print(read("shared")) { check(++steps < 2) } }
        assertEquals(2, steps)
    }

    private companion object {
        const val MOST = 1L shl 24
    }
}
