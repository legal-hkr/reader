package sh.hnet.reader.pages

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cropped margins (LOGIKA §5h, M). */
class MarginsTest {
    private val a4 = 1.4142
    private val room = 8.0 / 360

    // What is found on a page

    private val width = 336
    private val height = 475
    private val random = Random(5)

    private fun page(paper: Int = 255, noise: Int = 0) = Pixels(width, height, IntArray(width * height) { gray(paper + if (noise > 0) random.nextInt(-noise, noise + 1) else 0) })

    private fun gray(light: Int) = light.coerceIn(0, 255).let { 0xFF shl 24 or (it shl 16) or (it shl 8) or it }

    private fun Pixels.fill(left: Int, top: Int, right: Int, bottom: Int, light: Int) = apply { for (y in top until bottom) for (x in left until right) colors[y * width + x] = gray(light) }

    private fun box(left: Int, top: Int, right: Int, bottom: Int) = PageBox(left.toDouble() / width, top.toDouble() / height, right.toDouble() / width, bottom.toDouble() / height)

    @Test
    fun findsTheBoxAroundEverythingOnThePage() {
        assertEquals(box(40, 30, 300, 440), printOn(page().fill(40, 100, 300, 400, 90).fill(160, 30, 180, 34, 90).fill(290, 436, 296, 440, 90)))
        // Pale print and a single hairline are meant too
        assertEquals(box(40, 100, 300, 101), printOn(page().fill(40, 100, 300, 101, 240)))
        assertNull(printOn(page()))
        // A page with a color of its own
        assertEquals(box(40, 100, 300, 400), printOn(page(paper = 200).fill(40, 100, 300, 400, 255)))
    }

    @Test
    fun aBulletBesideTheTextCountsButDustDoesnt() {
        val text = page(paper = 226, noise = 14).fill(60, 50, 280, 430, 90)
        assertEquals(box(51, 50, 280, 430), printOn(text.fill(51, 200, 53, 202, 90)))
        assertEquals(box(51, 50, 280, 430), printOn(text.fill(20, 200, 22, 202, 90).fill(310, 460, 312, 462, 90)))
        // Made on a computer, a page has none: even a full stop is meant
        assertEquals(box(20, 50, 280, 430), printOn(page().fill(60, 50, 280, 430, 90).fill(20, 200, 21, 201, 90)))
    }

    @Test
    fun paleNotesOnAScanCountAsFarAsItsGrainAllows() {
        val scan = page(paper = 226, noise = 2).fill(60, 50, 280, 430, 90)
        assertEquals(box(20, 50, 280, 430), printOn(scan.fill(20, 200, 40, 206, 205)))
    }

    @Test
    fun whatReachesTheEdgeLeavesNoMarginThere() {
        assertEquals(PageBox(0.0, 0.0, 1.0, 200.0 / height), printOn(page().fill(0, 0, width, 200, 90)))
        assertEquals(Margins.WHOLE, printOn(Pixels(width, height, IntArray(width * height) { gray((it % width + it / width) / 4) })))
    }

    @Test
    fun aScanHasGrainAndDustButItsPrintCounts() {
        val scan = page(paper = 226, noise = 14).fill(60, 50, 280, 430, 90)
        for (i in 0 until 12) scan.fill(5 + 27 * i, 12, 7 + 27 * i, 14, 90)
        assertEquals(box(60, 50, 280, 430), printOn(scan))
        assertNull(printOn(page(paper = 226, noise = 14)))
        // A page number of one thin digit
        assertEquals(box(60, 50, 280, 456), printOn(scan.fill(200, 451, 201, 456, 90)))
        // Its dark edge can't be told from a picture
        assertEquals(0.0, printOn(page(paper = 226, noise = 14).fill(0, 0, 5, height, 30).fill(60, 50, 280, 430, 90))!!.left, 0.0)
    }

    // What the pages have in common

    private fun sample(page: Int, left: Double, right: Double, top: Double = 0.08, bottom: Double = 0.92, ratio: Double = a4) = Margins.Sample(page, ratio, PageBox(left, top, right, bottom))

    @Test
    fun looksAtPagesOfBothSidesThroughTheDocument() {
        assertEquals((0..19).toList(), Margins.pagesToLookAt(20))
        for (count in listOf(21, 24, 500)) {
            val pages = Margins.pagesToLookAt(count)
            assertEquals(20, pages.toSet().size)
            assertEquals(0, pages.first())
            assertEquals(count - 1, pages.last())
            assertEquals(10, pages.count { it % 2 == 0 })
        }
    }

    @Test
    fun lettersAreAsLargeOnBothSidesOfASheet() {
        val margins = Margins.of((0..19).map { if (it % 2 == 0) sample(it, 0.2, 0.9) else sample(it, 0.1, 0.8) })
        assertEquals(0.7 / (1 - 2 * room), margins.width, 1e-9)
        assertEquals(37, margins.gain)
        val even = margins.window(40, a4, PageBox(0.2, 0.08, 0.9, 0.92))
        val odd = margins.window(41, a4, PageBox(0.1, 0.08, 0.8, 0.92))
        assertEquals(even.right - even.left, odd.right - odd.left, 1e-9)
        assertEquals(0.1, even.left - odd.left, 1e-9)
        // As much room above the text as beside it
        assertEquals((0.2 - even.left) / a4, 0.08 - even.top, 1e-9)
        // A blank page is as the others
        assertEquals(even, margins.window(42, a4, null))
    }

    @Test
    fun theOddOneOutDoesntCountAndIsShownWhole() {
        val margins = Margins.of((0..19).map { if (it == 6) sample(it, 0.02, 0.98) else sample(it, 0.2, 0.8) })
        assertEquals(0.6 / (1 - 2 * room), margins.width, 1e-9)
        assertEquals(Margins.WHOLE, margins.window(6, a4, PageBox(0.02, 0.08, 0.98, 0.92)))
        // One as wide as the others but elsewhere
        val aside = Margins.of((0..19).map { if (it == 6) sample(it, 0.35, 0.95) else sample(it, 0.2, 0.8) })
        assertEquals(margins, aside)
        assertEquals(Margins.WHOLE, aside.window(6, a4, PageBox(0.35, 0.08, 0.95, 0.92)))
    }

    @Test
    fun textIsNeverCut() {
        val margins = Margins.of((0..19).map { sample(it, 0.2, 0.8) })
        val low = margins.window(30, a4, PageBox(0.2, 0.01, 0.8, 0.99))
        assertEquals(margins.width, low.right - low.left, 1e-9)
        assertTrue(low.top < 0.01 && low.bottom > 0.99)
        assertEquals(Margins.WHOLE, margins.window(31, a4, PageBox(0.2, 0.1, 0.9, 0.9)))
        // A format nobody looked at
        assertEquals(Margins.WHOLE, margins.window(32, 0.7071, null))
    }

    @Test
    fun eachFormatHasAPlaceOfItsOwn() {
        val margins = Margins.of((0..19).map { if (it < 10) sample(it, 0.2, 0.8) else sample(it, 0.1, 0.75, ratio = 0.7071) })
        assertEquals(0.65 / (1 - 2 * room), margins.width, 1e-9)
        assertEquals(0.5, margins.window(30, a4, null).let { it.left + it.right } / 2, 1e-9)
        assertEquals(0.425, margins.window(30, 0.7071, null).let { it.left + it.right } / 2, 1e-9)
        // Only one side of it was looked at: the other is taken for the same
        val even = Margins.of(listOf(sample(0, 0.2, 0.8), sample(2, 0.2, 0.8)))
        assertEquals(even.window(4, a4, null), even.window(5, a4, null))
    }

    @Test
    fun withNextToNothingToGainThereAreNoMargins() {
        assertFalse(Margins.of(listOf(sample(0, 0.04, 0.96))).isAny)
        assertFalse(Margins.of(listOf(Margins.Sample(0, a4, null))).isAny)
        assertFalse(Margins.of(emptyList()).isAny)
        assertTrue(Margins.of(listOf(sample(0, 0.05, 0.95))).isAny)
        // A few words alone aren't blown up
        assertEquals(100, Margins.of(listOf(sample(0, 0.1, 0.2))).gain)
    }

    @Test
    fun areReadAsTheyWereWritten() {
        val margins = Margins.of((0..19).map { sample(it, 0.2, 0.8) })
        assertEquals(margins, Margins.read(margins.write()))
        for (broken in listOf("", "{}", "null", Margins.NONE.write(), """{"width":0,"parts":[]}""")) assertNull(broken, Margins.read(broken))
    }

    @Test
    fun saysWhatIsReallyGained() {
        val margins = Margins.of((0..19).map { sample(it, 0.2, 0.8, 0.05, 0.95) })
        val upright = Frame(1280, 2856, 300, 400, 24.0)
        assertEquals(margins.gain, Viewport.at(PageLayout.of(20, a4), upright, Place.START).gain(margins))
        assertEquals(margins.gain, Viewport.at(PageLayout.of(20, a4).cropped(margins, emptyMap()), upright, Place.START).gain(margins))
        // A page shown alone on a tablet is as high as the screen: only what is cropped above and below it counts
        val tablet = Frame(1600, 2000, 100, 200, 24.0, leaf = Leaf(0, 1800))
        val window = margins.window(0, a4, null)
        assertEquals(100 / (window.bottom - window.top) - 100, Viewport.at(PageLayout.of(20, a4), tablet, Place.START).gain(margins).toDouble(), 1.0)
    }

    // What the view makes of it

    private val margins = Margins.of((0..19).map { if (it % 2 == 0) sample(it, 0.2, 0.9) else sample(it, 0.1, 0.8) })
    private val prints = (0 until 50).associateWith { if (it == 7) Margins.WHOLE else if (it % 2 == 0) PageBox(0.2, 0.08, 0.9, 0.92) else PageBox(0.1, 0.08, 0.8, 0.92) }
    private val whole = PageLayout.of(50, a4)
    private val cropped = whole.cropped(margins, prints)
    private val continuous = Frame(1280, 2856, 300, 400, 24.0)
    private val alone = continuous.copy(leaf = Leaf(100, 2456))

    @Test
    fun theTextFillsTheScreenAndAWiderPageIsWhole() {
        for (frame in listOf(continuous, alone)) for (page in listOf(4, 5)) {
            val view = Viewport.at(cropped, frame, Place(page, 0.0, 0.0, 1.0))
            val rect = view.rect(page)
            val print = prints.getValue(page)
            assertEquals(1280 * room, rect.left + print.left * rect.width, 1.0)
            assertEquals(1280 * (1 - room), rect.left + print.right * rect.width, 1.0)
            assertEquals(0, view.window(page).left)
            assertEquals(1280, view.window(page).width)
        }
        val view = Viewport.at(cropped, continuous, Place(7, 0.0, 0.0, 1.0))
        assertEquals(view.window(7), view.rect(7))
        // Pages stand one gap apart, as they are seen
        assertEquals(24.0, (view.window(8).top - view.window(7).bottom).toDouble(), 1.0)
    }

    @Test
    fun placesAreThoseOfTheWholePage() {
        for (frame in listOf(continuous, alone)) {
            val place = Place(20, 0.4, 0.3, 2.0)
            val view = Viewport.at(cropped, frame, place)
            val back = view.place()
            assertEquals(20, back.page)
            assertEquals(0.4, back.down, 1e-9)
            assertEquals(0.3, back.across, 1e-9)
            val rect = view.rect(20)
            assertEquals(300.0, rect.top + 0.4 * rect.height, 1.0)
            assertEquals(0.0, rect.left + 0.3 * rect.width, 1.0)
        }
        // The same line is at the top with and without the margins
        val read = Viewport.at(whole, continuous, Place(20, 0.4, 0.0, 1.0))
        assertEquals(0.4, Viewport.at(cropped, continuous, read.place()).place().down, 1e-9)
        // The top of a page is its top, however much of it is shown
        val top = Viewport.at(cropped, continuous, Place(20, 0.0, 0.0, 1.0)).place()
        assertEquals(0.0, top.down, 0.0)
        assertEquals(300, Viewport.at(whole, continuous, top).window(20).top)
        // A place in what is cropped is the edge
        assertEquals(300, Viewport.at(cropped, continuous, Place(20, 0.01, 0.0, 1.0)).window(20).top)
        assertTrue(Viewport.at(cropped, continuous, Place.START).isAtStart)
    }

    @Test
    fun thePageGoesUnderTheTopBarWithItsGap() {
        val view = Viewport.at(cropped, continuous, Place(20, 0.4, 0.3, 2.0))
        val top = view.topOf(21)
        assertEquals(20, top.page)
        val moved = Viewport.at(cropped, continuous, top)
        assertEquals(348.0, moved.window(21).top.toDouble(), 1.0)
        // Sideways nothing changes, though the two sides are cropped elsewhere
        assertEquals(view.x, moved.x, 1.0)
        val spot = Viewport.at(cropped, continuous, view.placeOf(Spot(30, 0.5)))
        assertEquals(348.0, spot.rect(30).let { it.top + 0.5 * it.height }, 1.0)
        assertEquals(view.x, spot.x, 1.0)
    }

    @Test
    fun nothingIsDrawnOfTheMargins() {
        val view = Viewport.at(cropped.with(mapOf(20 to a4)), continuous, Place(20, 0.2, 0.3, 4.0)).movedBy(-1e9, 0.0)
        val rect = view.rect(20)
        val shown = view.window(20)
        val tiles = RenderPlan.tiles(view, extra = 0).filter { it.page == 20 }
        assertTrue(tiles.isNotEmpty())
        for (tile in tiles) assertTrue(rect.left + (tile.column + 1) * RenderPlan.TILE > shown.left && rect.left + tile.column * RenderPlan.TILE < shown.right)
    }

    @Test
    fun aPageIsCheckedBeforeItIsShown() {
        val some = whole.cropped(margins, mapOf(3 to null))
        assertTrue(some.isChecked(3))
        assertFalse(some.isChecked(4))
        assertTrue(whole.isChecked(4))
        assertTrue(some.with(mapOf(9 to 0.7071)).isChecked(3))
        assertFalse(some.with(mapOf(9 to 0.7071)).isCropped(9))
        assertTrue(some.cropped(null, emptyMap()).isChecked(4))
    }
}
