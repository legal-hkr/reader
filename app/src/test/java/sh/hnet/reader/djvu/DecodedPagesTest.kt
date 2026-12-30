package sh.hnet.reader.djvu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.structure.ByteArraySource

class DecodedPagesTest {
    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/djvu/$name.djvu")).use { it.readBytes() }

    private fun decoder(bytes: ByteArray) = PageDecoder(DjvuFile.read(ByteArraySource(bytes))) { null }

    private fun DecodedPages.painted(page: Int) = IntArray(60 * 40).also { paint(page, it, 60, 40, 60, 40, 0, 0) }

    @Test
    fun aPageGoesStepByStepToItsFullSharpness() {
        val pages = DecodedPages(decoder(bytes("color")), 1L shl 20)
        val soft = pages.painted(0)
        pages.clear()
        // Taken apart, then two more pieces of its picture
        assertEquals(listOf(true, true, true, false, false), List(5) { pages.refine(0) })
        assertFalse(soft.contentEquals(pages.painted(0)))
        // Let go, it begins anew
        pages.clear()
        assertArrayEquals(soft, pages.painted(0))
    }

    @Test
    fun onlyThePagesNeededLastAreKept() {
        val file = bytes("dictionaries")
        val all = DecodedPages(decoder(file), 1L shl 30)
        for (page in 0..4) all.painted(page)
        assertEquals(setOf(0, 1, 2, 3, 4), all.held)
        val one = DecodedPages(decoder(file), 0)
        for (page in listOf(0, 1, 3)) {
            assertArrayEquals(all.painted(page), one.painted(page))
            assertEquals(setOf(page), one.held)
        }
        val sizes = decoder(file).let { decoder -> (0..2).map { decoder.decode(it).bytes } }
        // Room for two of them, one of which was needed again
        val two = DecodedPages(decoder(file), sizes.sum() - 1)
        for (page in listOf(0, 1, 0, 2)) two.painted(page)
        assertEquals(setOf(0, 2), two.held)
    }

    private fun chunk(name: String, content: ByteArray) = name.toByteArray() + byteArrayOf(0, 0, (content.size shr 8).toByte(), content.size.toByte()) + content + ByteArray(content.size % 2)

    /** Letters on the first page, letters over a photograph on the second. */
    private val twoPages = "AT&T".toByteArray() + chunk("FORM", "DJVM".toByteArray() + listOf("letters", "jpeg").map { name -> bytes(name).drop(4).toByteArray().let { it + ByteArray(it.size % 2) } }.reduce(ByteArray::plus))

    private val photograph = Pixels(151, 103, IntArray(151 * 103) { 0xFF204060.toInt() })

    @Test
    fun aPageThereWasNoMemoryForIsReadAgainWithThatOfTheOthers() {
        val file = DjvuFile.read(ByteArraySource(twoPages))
        val whole = DecodedPages(PageDecoder(file) { photograph }, 1L shl 20).painted(1)
        var asked = 0
        val pages = DecodedPages(PageDecoder(file) { if (++asked == 1) throw OutOfMemoryError() else photograph }, 1L shl 20)
        pages.painted(0)
        assertArrayEquals(whole, pages.painted(1))
        assertEquals(2, asked)
        assertEquals(setOf(1), pages.held)
        // With no others to take it from, the page is shown without that part
        val alone = DecodedPages(PageDecoder(file) { throw OutOfMemoryError() }, 1L shl 20)
        assertFalse(whole.contentEquals(alone.painted(1)))
        assertEquals(setOf(1), alone.held)
    }

    @Test
    fun noMemoryIsNotTakenForADamagedPage() {
        val photo = "AT&T".toByteArray() + chunk("FORM", "DJVU".toByteArray() + chunk("INFO", byteArrayOf(0, 100, 0, 60)) + chunk("BGjp", ByteArray(2)))
        assertThrows(OutOfMemoryError::class.java) { DecodedPages(PageDecoder(DjvuFile.read(ByteArraySource(photo))) { throw OutOfMemoryError() }, 1L shl 20).painted(0) }
        assertThrows(DjvuFormatException::class.java) { DecodedPages(PageDecoder(DjvuFile.read(ByteArraySource(photo))) { null }, 1L shl 20).painted(0) }
    }

    @Test
    fun aPageOfWhichNothingCanBeReadIsNotShownAsABlankOne() {
        // The directory that names the shared letters is gone
        val bytes = bytes("shared")
        bytes[String(bytes, Charsets.ISO_8859_1).indexOf("DIRM")] = 'X'.code.toByte()
        val pages = DecodedPages(decoder(bytes), 1L shl 20)
        assertThrows(DjvuFormatException::class.java) { pages.painted(1) }
        assertThrows(DjvuFormatException::class.java) { pages.refine(1) }
        assertTrue(pages.held.isEmpty())
        // One on which there is nothing, 100 × 60 and no more said, is blank
        val nothing = "AT&T".toByteArray() + chunk("FORM", "DJVU".toByteArray() + chunk("INFO", byteArrayOf(0, 100, 0, 60)))
        assertTrue(DecodedPages(decoder(nothing), 1L shl 20).painted(0).all { it == -1 })
    }
}
