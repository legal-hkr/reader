package sh.hnet.reader.djvu

import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.structure.ByteArraySource
import sh.hnet.reader.structure.ByteSource

/** The files in resources/djvu are made with DjVuLibre by Temp/Reader/test-data/djvu: male.py, one for each way of packing a page, and rzadkie.py, those of old programs and those made to exhaust the reader. */
class DjvuTest {
    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/djvu/$name.djvu")).use { it.readBytes() }

    private fun read(name: String) = DjvuFile.read(ByteArraySource(bytes(name)))

    private fun PageDecoder.whole(page: Int) = decode(page).also { layers ->
        @Suppress("ControlFlowWithEmptyBody")
        while (layers.refine());
    }

    private fun decode(name: String, page: Int = 0) = PageDecoder(read(name)) { null }.whole(page)

    private val painter = PagePainter()

    private fun paint(layers: PageLayers, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int = 0, top: Int = 0) =
        IntArray(wide * high).also { painter.paint(layers, it, wide, high, pageWidth, pageHeight, left, top) }

    /** What DjVuLibre 3.5.30 makes of the same files: a page's size, then a checksum of its picture, of its black pixels and of the colors of its shapes; "-" where there are none. */
    private val reference = listOf(
        "color" to listOf("151x103 eccd0462d24e7cae - -"),
        "gray" to listOf("151x103 951a504ad14e6987 - -"),
        "half-colors" to listOf("151x103 2419812cae3b7731 - -"),
        "oldest" to listOf("151x103 eccd0462d24e7cae - -"),
        "letters" to listOf("451x307 - 7c675fb52a862e84 -"),
        "fax" to listOf("451x307 - 7c675fb52a862e84 -"),
        "fax-stripes" to listOf("451x307 - 7c675fb52a862e84 -"),
        "layers" to listOf("451x307 eccd0462d24e7cae 7c675fb52a862e84 -"),
        "palette" to listOf("451x307 41fa42ba010a3bc2 36a963934fed2dac df0492d24e14a3dd"),
        "shared" to listOf("451x307 - 34a90fe5b74abdab -", "451x307 - 1f4dd7bd83a1f96b -"),
        "old-copies" to listOf("200x60 - d697d7087b9c0045 -"),
        "new-copies" to listOf("200x60 - 61ada7428350ac25 -"),
        "old-waves" to listOf("151x103 a5880aea64c4603b - -"),
        "old-directory" to listOf("100x100 - 548a6b6c9503e386 -", "100x100 - 548a6b6c9503e386 -"),
    )

    private class Sum {
        private var value = -3750763034362895579L
        private var empty = true

        fun add(number: Int) {
            value = (value xor (number.toLong() and 0xFFFFFFFFL)) * 1099511628211L
            empty = false
        }

        override fun toString() = if (empty) "-" else "%016x".format(value)
    }

    private fun sums(layers: PageLayers): String {
        val picture = Sum()
        layers.background?.at(1.0)?.first?.colors?.forEach { picture.add(it and 0xFFFFFF) }
        val shapes = Sum()
        val colors = Sum()
        layers.mask?.let { mask ->
            val black = IntArray(mask.width * mask.height)
            for (blit in mask.blits) for (y in 0 until blit.shape.height) for (x in 0 until blit.shape.width) if (blit.shape[x, y]) black[(blit.top + y) * mask.width + blit.left + x] = 1
            black.forEach(shapes::add)
            layers.palette?.let { palette -> mask.blits.indices.forEach { colors.add(palette.color(it) and 0xFFFFFF) } }
        }
        return "${layers.info.width}x${layers.info.height} $picture $shapes $colors"
    }

    @Test
    fun decodesEveryKindOfPageAsTheReferenceDoes() {
        val helpers = Executors.newFixedThreadPool(2)
        try {
            for ((name, pages) in reference) for (together in listOf(null, helpers)) {
                val file = read(name)
                assertEquals(name, pages.size, file.pageCount)
                val decoder = PageDecoder(file, together) { null }
                assertEquals(name, pages, pages.indices.map { sums(decoder.whole(it)) })
            }
        } finally {
            helpers.shutdown()
        }
    }

    @Test
    fun oneChangedByteIsNoticed() {
        val bytes = bytes("letters")
        bytes[bytes.size / 2]++
        assertNotEquals(reference.first { it.first == "letters" }.second.single(), sums(PageDecoder(DjvuFile.read(ByteArraySource(bytes))) { null }.whole(0)))
    }

    @Test
    fun saysWhyItCantBeOpened() {
        fun problem(bytes: ByteArray) = assertThrows(DjvuFormatException::class.java) { DjvuFile.read(ByteArraySource(bytes)) }.problem
        assertEquals(DjvuProblem.IN_PARTS, problem(bytes("in-parts")))
        assertEquals(DjvuProblem.PROTECTED, problem(bytes("protected")))
        assertEquals(DjvuProblem.DAMAGED, problem("%PDF-1.7 and more of it".toByteArray()))
        assertEquals(DjvuProblem.DAMAGED, problem(ByteArray(0)))
        assertTrue(DjvuFile.isDjvu(ByteArraySource(bytes("in-parts"))))
        assertTrue(!DjvuFile.isDjvu(ByteArraySource("AT&TFORM".toByteArray())))
    }

    @Test
    fun aCutFileShowsWhatThereIsOfIt() {
        val whole = bytes("color")
        val cut = PageDecoder(DjvuFile.read(ByteArraySource(whole.copyOf(whole.size * 2 / 3)))) { null }.whole(0)
        val picture = cut.background!!.at(1.0).first
        val full = decode("color").background!!.at(1.0).first
        // Coarser, but the same picture
        val difference = picture.colors.indices.sumOf { i -> abs((picture.colors[i] shr 8 and 0xFF) - (full.colors[i] shr 8 and 0xFF)) } / picture.colors.size
        assertTrue("$difference", difference in 0..12)
        assertTrue(!picture.colors.contentEquals(full.colors))
    }

    @Test
    fun pagesAreFoundWithoutTheDirectory() {
        val bytes = bytes("shared")
        val directory = String(bytes, Charsets.ISO_8859_1).indexOf("DIRM")
        bytes[directory] = 'X'.code.toByte()
        val file = DjvuFile.read(ByteArraySource(bytes))
        assertEquals(2, file.pageCount)
        // The letters are in the part the directory named
        val layers = PageDecoder(file) { null }.decode(1)
        assertEquals(451, layers.info.width)
        assertNull(layers.mask)
        assertEquals(2, read("nameless").pageCount)
    }

    @Test
    fun picturesAreThereFromTheirFirstPieceOn() {
        val layers = PageDecoder(read("color")) { null }.decode(0)
        val whole = decode("color").background!!.at(1.0).first
        fun difference(): Int {
            val now = layers.background!!.at(1.0).first
            return now.colors.indices.sumOf { abs((now.colors[it] shr 8 and 0xFF) - (whole.colors[it] shr 8 and 0xFF)) }
        }
        val first = difference()
        assertTrue(layers.refine())
        val second = difference()
        assertTrue(layers.refine())
        assertTrue("$first $second", first > second && second > 0)
        assertEquals(0, difference())
        assertTrue(!layers.refine())
        assertTrue(layers.bytes >= 4 * 151 * 103)
    }

    @Test
    fun lettersTakeTheirColorsFromThePictureUnderThem() {
        // The drawing's lower right corner, red and green, was put at the page's upper left one
        val inks = decode("layers").inks!!.at(1.0).first
        fun parts(color: Int) = listOf(color shr 16 and 0xFF, color shr 8 and 0xFF)
        assertTrue(parts(inks.colors.first()).all { it > 200 })
        assertTrue(parts(inks.colors.last()).all { it < 60 })
        val layers = decode("layers")
        val blit = layers.mask!!.blits.first { it.shape.width > 12 && it.top > 250 }
        val x = (0 until blit.shape.width).first { blit.shape[it, blit.shape.height / 2] } + blit.left
        val y = blit.top + blit.shape.height / 2
        val shown = paint(layers, 1, 1, 451, 307, x, y).single()
        val ink = inks.colors[y / 12 * inks.width + x / 12]
        assertTrue(parts(shown).zip(parts(ink)).all { (one, other) -> abs(one - other) < 30 })
    }

    @Test
    fun aPageForAnotherScreenIsShownAsItWasMeant() {
        val plain = decode("color").background!!.at(1.0).first.colors
        val tuned = decode("other-gamma").background!!.at(1.0).first.colors
        for (i in plain.indices) for (part in listOf(16, 8, 0)) assertEquals(((plain[i] shr part and 0xFF) / 255.0).pow(1.4 / 2.2) * 255, (tuned[i] shr part and 0xFF).toDouble(), 0.6)
    }

    @Test
    fun sharedShapesAreFoundWhateverWasReadBefore() {
        val file = read("dictionaries")
        // The third one builds on two dictionaries, one of them still remembered from the first
        val sizes = listOf(7, 9, 7, 3, 5)
        val decoder = PageDecoder(file) { null }
        assertEquals(sizes, sizes.indices.map { decoder.decode(it).mask!!.blits.single().shape.width })
        assertEquals(sizes, sizes.indices.map { PageDecoder(file) { null }.decode(it).mask!!.blits.single().shape.width })
    }

    @Test(timeout = 60_000)
    fun filesMadeToExhaustTheReaderDoNot() {
        for (name in listOf("thin", "empty", "often", "thin-picture")) paint(decode(name), 640, 900, 640, 900)
        val loop = bytes("loop")
        var asked = 0
        val file = DjvuFile.read(object : ByteSource by ByteArraySource(loop) {
            override fun read(buffer: ByteArray, at: Long): Int = ByteArraySource(loop).read(buffer, at).also { asked++ }
        })
        PageDecoder(file) { null }.decode(0)
        assertTrue("$asked", asked < 20_000)
        // Dictionaries that build on each other, shapes without a width, a dot on the whole page a million times
        decode("chain")
        decode("flat")
        val copies = decode("million-copies")
        paint(copies, 270, 350, 270, 350)
        paint(copies, 768, 768, 2550, 3300)
        // A comment on a large page isn't one of them
        assertEquals(2, decode("comment").mask!!.blits.size)
    }

    @Test
    fun sharedShapesMayBeAskedForByTheirName() {
        val expected = decode("shared-by-identifier").mask!!.blits.single().shape
        val shape = decode("shared-by-name").mask!!.blits.single().shape
        assertEquals(expected.width to expected.height, shape.width to shape.height)
        assertArrayEquals(expected.bits, shape.bits)
    }

    @Test
    fun aTurnedPageIsTheSamePageTurned() {
        val upright = decode("layers")
        val wide = upright.info.shownWidth
        val high = upright.info.shownHeight
        val page = paint(upright, wide, high, wide, high)
        fun turned(name: String, width: Int, from: (x: Int, y: Int) -> Int) {
            val layers = decode(name)
            assertEquals(width, layers.info.shownWidth)
            val height = wide * high / width
            assertEquals(height, layers.info.shownHeight)
            assertArrayEquals(name, IntArray(wide * high) { from(it % width, it / width) }, paint(layers, width, height, width, height))
            // And a part of it
            assertArrayEquals(name, IntArray(50 * 30) { from(20 + it % 50, 70 + it / 50) }, paint(layers, 50, 30, width, height, 20, 70))
        }
        turned("turned-90", high) { x, y -> page[(high - 1 - x) * wide + y] }
        turned("turned-180", wide) { x, y -> page[(high - 1 - y) * wide + wide - 1 - x] }
        turned("turned-270", high) { x, y -> page[x * wide + wide - 1 - y] }
    }

    @Test
    fun partsOfAPageFitTogether() {
        for (name in listOf("layers", "palette", "letters")) for (width in listOf(97, 300, 451, 1000)) {
            val layers = decode(name)
            val height = width * layers.info.height / layers.info.width
            val page = paint(layers, width, height, width, height)
            for (top in 0 until height step 90) for (left in 0 until width step 70) {
                val wide = minOf(70, width - left)
                val high = minOf(90, height - top)
                assertArrayEquals("$name $width", IntArray(wide * high) { page[(top + it / wide) * width + left + it % wide] }, paint(layers, wide, high, width, height, left, top))
            }
        }
    }

    @Test
    fun lettersKeepTheirWeightAtEverySize() {
        val layers = decode("letters")
        val mask = layers.mask!!
        val black = mask.blits.sumOf { blit -> blit.shape.bits.sumOf { it.countOneBits() } }
        val share = black.toDouble() / (mask.width * mask.height)
        for (width in listOf(60, 200, 451, 900)) {
            val height = width * mask.height / mask.width
            val shown = paint(layers, width, height, width, height).sumOf { 255 - (it and 0xFF) } / 255.0 / (width * height)
            assertEquals("$width", share, shown, share / 25)
        }
    }

    @Test
    fun aPhotographInPlaceOfTheWavesIsUsed() {
        val layers = PageDecoder(read("jpeg")) { bytes ->
            assertEquals(0xFFD8, bytes.unsigned16(0))
            Pixels(151, 103, IntArray(151 * 103) { 0xFF204060.toInt() })
        }.whole(0)
        assertEquals(0xFF204060.toInt(), paint(layers, 1, 1, 451, 307, 2, 2).single())
    }

    @Test
    fun aFileSpoiltAnywhereNeverThrows() {
        for ((name, _) in reference) {
            val bytes = bytes(name)
            // Every byte of the beginning, where the sizes are, and some 500 of the rest
            for (at in bytes.indices) {
                if (at > 150 && at % (bytes.size / 500 + 1) != 0) continue
                val spoilt = bytes.copyOf().also { it[at] = (it[at] + if (at % 2 == 0) 1 else 0x80).toByte() }
                try {
                    val file = DjvuFile.read(ByteArraySource(spoilt))
                    val decoder = PageDecoder(file) { null }
                    for (page in 0 until minOf(file.pageCount, 3)) paint(decoder.whole(page), 60, 40, 100, 70, 5, 5)
                } catch (_: DjvuFormatException) {
                    // Said to be damaged, as it is
                }
            }
        }
    }
}
