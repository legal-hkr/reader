package sh.hnet.reader.djvu

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.LinkTarget
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.structure.ByteArraySource
import sh.hnet.reader.structure.DocumentInfo

/** The file text.djvu is made by Temp/Reader/test-data/djvu/tekst.py with DjVuLibre's tools. */
class DjvuGuideTest {
    private fun guide(name: String) = DjvuGuide(DjvuFile.read(ByteArraySource(checkNotNull(javaClass.getResourceAsStream("/djvu/$name.djvu")).use { it.readBytes() })))

    private fun annotated(text: String) = DjvuGuide(page(chunk("ANTa", text.toByteArray())))

    private fun inside(page: Int) = LinkTarget.Inside(Spot(page))

    @Test
    fun theContentsKeepTheirLevels() {
        // The third page has the title "1", which counts before the first page's number; an entry without a name and anything under it is left out
        val expected = listOf(Triple(0, "Okładka", 2), Triple(0, "Część I", null), Triple(1, "Rozdział", 1), Triple(2, "Punkt", 3), Triple(1, "Sieć", null), Triple(0, "Koniec", 3))
        assertEquals(expected, guide("text").contents().entries.map { Triple(it.level, it.title, it.target?.page) })
        assertTrue(guide("letters").contents().isEmpty)
    }

    @Test
    fun linksLeadToPagesAndAddresses() {
        val guide = guide("text")
        val first = guide.links(0)
        assertEquals(listOf(inside(1), inside(2), LinkTarget.Address("https://example.com/a?b=1")), first.map { it.target })
        assertEquals(listOf(PageBox(0.1, 0.25, 0.3, 0.5)), first[0].boxes)
        assertEquals(listOf(PageBox(0.0, 0.5, 0.5, 1.0)), first[1].boxes)
        // The place of a link is that on the page as it is shown, also when that is turned
        val second = guide.links(1).single()
        assertEquals(inside(0) to listOf(PageBox(0.0, 0.5, 0.5, 1.0)), second.target to second.boxes)
        assertEquals(listOf(inside(3), inside(2)), guide.links(2).map { it.target })
    }

    @Test
    fun aLinkMayNameItsPageInOtherWays() {
        fun target(address: String) = annotated("(maparea \"$address\" \"\" (rect 0 0 10 10))").links(0).singleOrNull()?.target
        assertEquals(inside(0), target("#1"))
        assertEquals(inside(0), target("?page=1&zoom=page"))
        assertEquals(LinkTarget.Address("mailto:a@example.com"), target("mailto:a@example.com"))
        for (nowhere in listOf("#2", "#0", "#-1", "#+1", "#99999999999", "#%zz", "#", "?zoom=page", " ")) assertEquals(nowhere, null, target(nowhere))
    }

    @Test
    fun theDocumentSaysItsTitle() {
        assertEquals(DocumentInfo("Książka \"próbna\"", "Jan Kowalski", Instant.parse("2026-03-03T10:20:00Z"), null), guide("text").info(ZoneOffset.UTC))
        assertEquals(DocumentInfo("On the page", null, null, null), annotated("(metadata (title \"On the page\") (Author \" \") (ModDate \"yesterday\"))").info(ZoneOffset.UTC))
        assertEquals(DocumentInfo(), guide("letters").info(ZoneOffset.UTC))
    }

    @Test
    fun annotationsAreReadByEitherRule() {
        fun texts(notation: String) = Annotation.read(notation.toByteArray()).flatMap { it.items }.filterIsInstance<Annotation.Text>().map { it.text }
        assertEquals(listOf("a\tb", "zażółć", "\\"), texts("""(x "a\tb" "za\305\274\303\263\305\202\304\207" "\\")"""))
        // No newer program writes \d: a backslash is one, unless a quotation mark comes after it
        assertEquals(listOf("C:\\dir\\new", "say \"no\""), texts("""(x "C:\dir\new" "say \"no\"")"""))
    }

    /** Two hundred parts, each of which takes long to turn out too large. */
    @Test(timeout = 30_000)
    fun annotationsMadeToNeverEndAreGivenUp() {
        assertEquals(0, guide("endless-annotations").links(0).size)
    }

    @Test
    fun damagedAnnotationsLeaveWhatCanBeRead() {
        val link = "(maparea \"#1\" \"\" (rect 0 0 10 10))"
        assertEquals(1, annotated("))) $link (maparea \"#1").links(0).size)
        assertEquals(0, annotated("(maparea \"#1\" \"\" (rect 0 0 10)) (maparea) (maparea \"#1\" \"\" (rect a b c d)) (maparea \"#1\" \"\" (rect 500 500 10 10)) (maparea \"#1\" \"\" (poly 1 1))").links(0).size)
        assertEquals(1, annotated(link + "(".repeat(100_000)).links(0).size)
        assertEquals(0, annotated("\"").links(0).size)
        // A chunk that can't be unpacked leaves the others
        val beside = DjvuGuide(page(chunk("ANTa", "$link (metadata (Title \"T\"))".toByteArray()), chunk("ANTz", ByteArray(40) { (it * 37).toByte() })))
        assertEquals(1 to "T", beside.links(0).size to beside.info().title)
    }
}
