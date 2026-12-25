package sh.hnet.reader.pages

import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pages as small as the soft pictures of the page view. */
class PageLookTest {
    private val width = 336
    private val height = 475
    private val random = Random(3)

    private fun page(paper: Int = 0xFFFFFF, noise: Int = 0) = Pixels(width, height, IntArray(width * height) { grain(paper, noise) })

    private fun grain(color: Int, noise: Int): Int = (0..16 step 8).fold(0xFF shl 24) { all, i -> all or (((color shr i and 0xFF) + if (noise > 0) random.nextInt(-noise, noise + 1) else 0).coerceIn(0, 255) shl i) }

    /** Small print: gray at this size, with paper between the lines. */
    private fun Pixels.print(left: Int, top: Int, right: Int, bottom: Int, paper: Int = 0xFFFFFF) = apply {
        for (y in top until bottom) for (x in left until right) if ((y - top) % 7 < 4 && random.nextInt(100) < 80) colors[y * width + x] = (0..16 step 8).fold(0xFF shl 24) { all, i -> all or ((paper shr i and 0xFF) * random.nextInt(30, 95) / 100 shl i) }
    }

    private fun Pixels.photo(left: Int, top: Int, right: Int, bottom: Int) = apply {
        for (y in top until bottom) for (x in left until right) colors[y * width + x] = grain(((110 + 80 * sin(x / 40.0)).toInt() shl 16) or ((120 + 100 * sin(y / 25.0 + x / 60.0)).toInt() shl 8) or 90, 12)
    }

    private fun Pixels.fill(left: Int, top: Int, right: Int, bottom: Int, color: Int) = apply {
        for (y in top until bottom) for (x in left until right) colors[y * width + x] = color or (0xFF shl 24)
    }

    private fun box(left: Int, top: Int, right: Int, bottom: Int) = PageBox(left.toDouble() / width, top.toDouble() / height, right.toDouble() / width, bottom.toDouble() / height)

    private val whole = listOf(PageBox(0.0, 0.0, 1.0, 1.0))

    @Test
    fun withoutPicturesThereIsNothingToLookFor() = assertEquals(PageLook.PLAIN, PageLook.of(page().photo(30, 30, 200, 200), emptyList()))

    @Test
    fun aPhotoOnAPageOfPrint() {
        val photo = box(40, 60, 200, 180)
        val look = PageLook.of(page().print(20, 200, 316, 450).photo(40, 60, 200, 180), listOf(photo))
        assertEquals(listOf(photo), look.photos)
        assertTrue(look.isPhoto(0.3, 0.2))
        assertTrue(!look.isPhoto(0.3, 0.8))
    }

    @Test
    fun aDrawingOnWhiteIsPrint() {
        val drawn = page().fill(60, 100, 63, 200, 0).fill(60, 197, 250, 200, 0).fill(80, 150, 95, 197, 0x1A73E8).fill(120, 120, 135, 197, 0xD93025).fill(160, 170, 175, 197, 0x188038)
        assertEquals(PageLook.PLAIN, PageLook.of(drawn, listOf(box(50, 90, 260, 210))))
        // A bullet, a letter
        assertEquals(PageLook.PLAIN, PageLook.of(page().fill(40, 40, 44, 44, 0), listOf(box(40, 40, 44, 44))))
    }

    @Test
    fun aDarkScreenshotStaysDark() {
        val dark = box(40, 60, 240, 180)
        assertEquals(listOf(dark), PageLook.of(page().fill(40, 60, 240, 180, 0x1E1E1E), listOf(dark)).photos)
    }

    @Test
    fun aCutOutPhotoOnWhite() {
        val picture = box(40, 60, 240, 210)
        assertEquals(listOf(picture), PageLook.of(page().photo(90, 80, 190, 190), listOf(picture)).photos)
    }

    @Test
    fun aScanOnOldPaper() {
        val look = PageLook.of(page(0xE6D8BC, noise = 5).print(20, 20, 316, 450, 0xE6D8BC), whole)
        assertEquals(emptyList<PageBox>(), look.photos)
        // A little darker than the paper, so that its grain disappears
        for ((shift, part) in listOf(16 to 0xE6, 8 to 0xD8, 0 to 0xBC)) assertEquals(part * 0.96, (look.white shr shift and 0xFF).toDouble(), 2.0)
    }

    @Test
    fun aPhotoWithinAScan() {
        val look = PageLook.of(page(0xE6D8BC, noise = 5).print(20, 20, 316, 220, 0xE6D8BC).photo(30, 235, 175, 400).print(190, 235, 316, 450, 0xE6D8BC), whole)
        val photo = look.photos.single()
        assertEquals(30.0 / width, photo.left, 0.01)
        assertEquals(235.0 / height, photo.top, 0.01)
        assertEquals(175.0 / width, photo.right, 0.01)
        assertEquals(400.0 / height, photo.bottom, 0.01)
    }

    @Test
    fun aLightFieldWithPrintInAScanIsNoPhoto() {
        val look = PageLook.of(page(noise = 3).print(20, 80, 316, 200).fill(20, 220, 316, 300, 0xC8C8C8).print(30, 230, 306, 290, 0xC8C8C8), whole)
        assertEquals(emptyList<PageBox>(), look.photos)
        // A dark one stays dark
        assertEquals(1, PageLook.of(page(noise = 3).fill(20, 20, 316, 80, 0x111111).print(20, 100, 316, 400), whole).photos.size)
    }

    @Test
    fun aSmallSignOnWhiteIsPrint() {
        assertEquals(PageLook.PLAIN, PageLook.of(page().fill(42, 42, 58, 58, 0xD93025), listOf(box(40, 40, 60, 60))))
        // Round, up to the edges of its picture
        val round = page()
        for (y in 40 until 60) for (x in 40 until 60) if ((x - 49.5) * (x - 49.5) + (y - 49.5) * (y - 49.5) <= 100) round.fill(x, y, x + 1, y + 1, 0xD93025)
        assertEquals(PageLook.PLAIN, PageLook.of(round, listOf(box(40, 40, 60, 60))))
    }

    @Test
    fun aPageThatIsAPhoto() = assertEquals(whole, PageLook.of(page().photo(0, 0, width, height), whole).photos)

    @Test
    fun aDarkPageStaysAsItIs() {
        for (color in listOf(0x1565C0, 0x000000, 0x5A5A5A, 0x646464)) assertEquals("%06X".format(color), whole, PageLook.of(page(color).fill(40, 40, 200, 60, 0), whole).photos)
    }

    @Test
    fun aPictureCutIntoPieces() {
        val strips = List(5) { PageBox(0.1, 0.1 + it * 0.1, 0.9, 0.201 + it * 0.1) }
        val joined = PageLook.joined(strips.shuffled(random)).single()
        assertEquals(0.1, joined.top, 1e-9)
        assertEquals(0.601, joined.bottom, 1e-9)
        val squares = (0..3).flatMap { row -> (0..4).map { column -> PageBox(column * 0.2, row * 0.25, (column + 1) * 0.2, (row + 1) * 0.25) } }
        assertEquals(1, PageLook.joined(squares.shuffled(random)).size)
        // Side by side with a gap they are two
        assertEquals(2, PageLook.joined(listOf(PageBox(0.1, 0.1, 0.4, 0.3), PageBox(0.5, 0.1, 0.9, 0.3))).size)
    }
}
