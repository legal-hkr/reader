package sh.hnet.reader.structure

import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.LinkTarget
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.Spot

/** guide.pdf is made by pikepdf: pages turned and cropped, sizes from the nodes over them, every kind of target. The places are those PDFium gives for the same file. */
class PdfGuideTest {
    private fun bytes(name: String) = checkNotNull(javaClass.getResourceAsStream("/structure/$name.pdf")).use { it.readBytes() }

    private fun guide(bytes: ByteArray, password: String? = null) = PdfGuide(PdfStructure.read(ByteArraySource(bytes), password)!!)

    private fun PdfGuide.read() = runBlocking { contents() }

    private fun said(part: Double): String = "%.3f".format(Locale.ROOT, part)

    private fun said(spot: Spot?): String? = spot?.run { "$page ${said(down)} ${across?.let { said(it) }}" }

    private fun said(link: PageLink): String = link.boxes.joinToString(" + ") { box -> listOf(box.left, box.top, box.right, box.bottom).joinToString(" ") { said(it) } } + ": " + when (val target = link.target) {
        is LinkTarget.Inside -> said(target.spot).orEmpty()
        is LinkTarget.Address -> target.text
        LinkTarget.NotSupported -> "-"
    }

    @Test
    fun inkOnAPageOfNoSizeIsNoDrawing() {
        fun file(width: String, point: String) = """
            %PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R] /Count 1 >>
            endobj
            3 0 obj
            << /Type /Page /MediaBox [0 0 $width 800] /Annots [4 0 R] >>
            endobj
            4 0 obj
            << /Subtype /Ink /Rect [0 0 10 10] /InkList [[1 1 $point 5]] >>
            endobj
            trailer
            << /Root 1 0 R /Size 5 >>
        """.trimIndent().toByteArray()
        assertEquals(1, guide(file("600", "9")).annotations(0).size)
        assertEquals(0, guide(file("1e-310", "1000000")).annotations(0).size)
        assertEquals(0, guide(file("600", "1e999")).annotations(0).size)
    }

    private fun hostile(root: String, vararg objects: String): ByteArray = buildString {
        append("%PDF-1.4\n1 0 obj\n<< /Type /Catalog $root >>\nendobj\n")
        objects.forEachIndexed { i, body -> append("${i + 2} 0 obj\n$body\nendobj\n") }
        append("trailer\n<< /Root 1 0 R /Size ${objects.size + 2} >>\n")
    }.toByteArray()

    /** Lists that hold themselves, twice on each level, by way of entries that are no objects of their own. */
    @Test(timeout = 20_000)
    fun listsThatHoldThemselvesComeToAnEnd() {
        val twice = "[<< /Kids 3 0 R >> << /Kids 3 0 R >>]"
        guide(hostile("/Pages 2 0 R", "<< /Kids 3 0 R >>", twice)).pages
        assertEquals(false, guide(hostile("/AcroForm << /Fields 3 0 R >>", "null", twice)).isSigned())
        // A name is looked for: that reads them all
        val named = guide(hostile("/Pages 2 0 R /Names << /Dests << /Kids 3 0 R >> >>", "<< /Kids [4 0 R] >>", twice, "<< /Type /Page /Annots [<< /Subtype /Link /Rect [0 0 9 9] /Dest (a) >>] >>"))
        assertEquals(emptyList<PageLink>(), named.links(0))
    }

    @Test(timeout = 20_000)
    fun annotationsThatShareALongListDoNotFillTheMemory() {
        val quads = "0 9 9 9 0 0 9 0 ".repeat(10_000)
        val page = guide(hostile("/Pages 2 0 R", "<< /Kids [3 0 R] >>", "<< /Type /Page /Annots [${"4 0 R ".repeat(3_000)}] >>", "<< /Subtype /Highlight /Rect [0 0 9 9] /QuadPoints 5 0 R >>", "[$quads]")).annotations(0)
        assertTrue("${page.size}", page.size in 1..60)
        val stamps = guide(hostile("/Pages 2 0 R", "<< /Kids [3 0 R] >>", "<< /Type /Page /Annots [${"4 0 R ".repeat(900_000)}] >>", "<< /Subtype /Stamp /Rect [0 0 9 9] >>")).annotations(0)
        assertEquals(500_000, stamps.size)
    }

    @Test(timeout = 20_000)
    fun aPageInAHundredThousandPartsIsReadInTime() {
        val body = "<< /Length 30 >>\nstream\nq 9 0 0 9 0 0 cm /P Do Q      \nendstream"
        val parts = guide(hostile("/Pages 2 0 R", "<< /Kids [3 0 R] >>", "<< /Type /Page /Contents [${"4 0 R ".repeat(100_000)}] /Resources << /XObject << /P 5 0 R >> >> >>", body, "<< /Subtype /Image /Length 0 >>\nstream\n\nendstream"))
        assertTrue(parts.pictures(0).isNotEmpty())
    }

    @Test(timeout = 20_000)
    fun trailersThatHaveNoEndAreGivenUp() {
        val file = hostile("/Pages 2 0 R", "<< /Kids [] >>") + "trailer<</A[".repeat(20_000).toByteArray()
        assertEquals(0, guide(file).pages.size)
    }

    @Test
    fun readsTheContents() {
        for ((name, password) in listOf("guide" to null, "guide-protected" to "haslo")) {
            val contents = guide(bytes(name), password).read()
            assertEquals(
                name,
                listOf(
                    "0 Część pierwsza: 0 0.000 null",
                    "1 Rozdział 1: 0 0.000 null",
                    // Named, in a tree that gives wrong limits: PDFium doesn't find it
                    "1 Rozdział 2: 1 0.083 0.500",
                    "0 Bez celu: null",
                    "1 Wysokość: 2 0.250 null",
                    "1 Cała strona: 3 0.000 null",
                    "1 Wycinek: 2 0.500 0.100",
                    "0 Przycięta: 3 0.500 0.500",
                    "0 Do góry nogami: 4 0.250 0.750",
                    "0 Na boku: 5 0.750 0.750",
                    "0 Stara nazwa: 2 0.750 null",
                    "0 Numer strony: 2 0.500 null",
                    "0 …: null",
                    "1 Pod pustym: 5 0.000 null",
                    "0 Bez strony: null",
                    "0 Do sieci: null",
                ),
                contents.entries.map { "${it.level} ${it.title}: ${said(it.target)}" },
            )
        }
    }

    @Test
    fun readsTheLinks() {
        for ((name, password) in listOf("guide" to null, "guide-protected" to "wlasciciel")) {
            val guide = guide(bytes(name), password)
            assertEquals(
                name,
                listOf(
                    "0.100 0.100 0.200 0.125: 3 0.500 0.500",
                    "0.100 0.150 0.200 0.175: 1 0.083 0.500",
                    "0.100 0.200 0.200 0.225: https://example.com/a?b=c",
                    "0.100 0.250 0.200 0.275: https://zażółć.pl/jaźń",
                    "0.100 0.300 0.200 0.325: https://example.com/café",
                    "0.100 0.350 0.200 0.375: -",
                    "0.100 0.400 0.200 0.425: 3 0.000 null",
                    // Over two lines; then one whose lines lie elsewhere. The hidden one and the one to nowhere are left out
                    "0.667 0.500 0.900 0.525 + 0.100 0.525 0.333 0.550: 4 0.000 null",
                    "0.100 0.575 0.200 0.600: 4 0.000 null",
                ),
                guide.links(2).map { said(it) },
            )
            assertEquals(listOf("0.250 0.250 0.300 0.350: 2 0.000 null"), guide.links(0).map { said(it) })
            assertEquals(listOf("0.125 0.767 0.275 0.833: 2 0.000 null"), guide.links(3).map { said(it) })
            assertEquals(listOf("0.650 0.250 0.750 0.300: 2 0.000 null"), guide.links(4).map { said(it) })
            assertEquals(listOf("0.700 0.650 0.750 0.750: 2 0.000 null"), guide.links(5).map { said(it) })
            assertEquals(0, guide.links(1).size)
            assertEquals(0, guide.links(6).size)
        }
    }

    @Test
    fun aDocumentWithoutThemHasNone() {
        assertTrue(guide(bytes("plain")).read().isEmpty)
        assertEquals(0, guide(bytes("plain")).links(0).size)
        // Without its password
        assertTrue(guide(bytes("guide-protected")).read().isEmpty)
        assertEquals(0, guide(bytes("guide-protected")).links(2).size)
    }

    /** Else a finger near the edge would find it. */
    @Test
    fun aLinkThatWasCroppedOffIsLeftOut() {
        val text = """
            %PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R] /Count 1 >>
            endobj
            3 0 obj
            << /Type /Page /MediaBox [0 0 200 200] /CropBox [50 50 150 150] /Annots [4 0 R 5 0 R 6 0 R] >>
            endobj
            4 0 obj
            << /Subtype /Link /Rect [160 60 190 70] /Dest [0 /Fit] >>
            endobj
            5 0 obj
            << /Subtype /Link /Rect [140 60 190 70] /Dest [0 /Fit] >>
            endobj
            6 0 obj
            << /Subtype /Link /Rect [60 20 140 80] /QuadPoints [60 80 140 80 60 70 140 70 60 30 140 30 60 20 140 20] /Dest [0 /Fit] >>
            endobj
            trailer
            << /Root 1 0 R /Size 7 >>
        """.trimIndent()
        assertEquals(listOf("0.900 0.800 1.000 0.900: 0 0.000 null", "0.100 0.700 0.900 0.800: 0 0.000 null"), guide(text.toByteArray()).links(0).map { said(it) })
    }

    @Test
    fun whatLeadsInCirclesEnds() {
        val text = """
            %PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R /Outlines 5 0 R /Names << /Dests 8 0 R >> /Dests << /a /b /b /a >> >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R 2 0 R 4 0 R 9 0 R] /Count 3 >>
            endobj
            3 0 obj
            << /Type /Page /MediaBox [0 0 100 100] /Annots [<< /Subtype /Link /Rect [0 0 9 9] /Dest /a >> << /Subtype /Link /Rect [0 0 9 9] /Dest (x) >>] >>
            endobj
            4 0 obj
            << /Type /Pages /Kids [2 0 R 4 0 R] >>
            endobj
            5 0 obj
            << /First 6 0 R >>
            endobj
            6 0 obj
            << /Title (One) /Dest [9 0 R /Fit] /First 6 0 R /Next 7 0 R >>
            endobj
            7 0 obj
            << /Title (Two) /Dest (x) /First 5 0 R /Next 6 0 R >>
            endobj
            8 0 obj
            << /Kids [8 0 R] /Names [(x) << /D (x) >>] >>
            endobj
            trailer
            << /Root 1 0 R /Size 10 >>
        """.trimIndent()
        val guide = guide(text.toByteArray())
        // Object 9 is missing: a page that can't be drawn, but still the second one
        assertEquals(listOf("One: 1 0.000 null", "Two: null"), guide.read().entries.take(2).map { "${it.title}: ${said(it.target)}" })
        assertEquals(0, guide.links(0).size)
    }

    @Test
    fun aFileSpoiltAnywhereNeverThrows() {
        for ((name, step) in listOf("guide" to 5, "guide-protected" to 5, "pictures" to 37, "pictures-protected" to 5)) {
            val bytes = bytes(name)
            for (at in bytes.indices step step) {
                val structure = PdfStructure.read(ByteArraySource(bytes.copyOf().also { it[at] = (it[at] + 1).toByte() }), "haslo") ?: continue
                PdfGuide(structure).run {
                    read()
                    for (page in 0..6) links(page)
                    for (page in 0..12) pictures(page)
                }
            }
        }
    }

    /** pictures.pdf is made by Temp/Reader/test-data/obrazki.py, which prints where PDFium finds them; that one doesn't count what is clipped. */
    @Test
    fun findsThePictures() {
        for ((name, password) in listOf("pictures" to null, "pictures-protected" to "haslo")) {
            val guide = guide(bytes(name), password)
            val found = List(14) { page -> guide.pictures(page).joinToString("; ") { box -> listOf(box.left, box.top, box.right, box.bottom).joinToString(" ") { said(it) } } }
            assertEquals(
                name,
                listOf(
                    // Orders within texts and comments don't count, nor does a mask
                    "0.100 0.125 0.600 0.375",
                    // On a turned page cut in half
                    "0.250 0.167 0.750 0.667",
                    // In a form within a form, cut by its frame
                    "0.183 0.738 0.450 0.863",
                    "0.250 0.750 0.333 0.875; 0.500 0.250 0.667 0.375; 0.000 0.900 0.100 1.000",
                    // Written among the orders
                    "0.100 0.700 0.300 0.900; 0.000 0.000 0.100 0.100",
                    "0.000 0.750 1.000 1.000; 0.000 0.500 1.000 0.750; 0.000 0.250 1.000 0.500; 0.000 0.000 1.000 0.250",
                    "",
                    // Packed in the older ways
                    "0.000 0.900 0.100 1.000",
                    "0.100 0.900 0.200 1.000",
                    "0.200 0.900 0.300 1.000",
                    "0.300 0.900 0.400 1.000",
                    // Written among the orders as text, and before a text of any bytes
                    "0.400 0.900 0.500 1.000; 0.500 0.900 0.600 1.000",
                    "0.600 0.900 0.700 1.000; 0.700 0.900 0.800 1.000",
                    // No such page
                    "",
                ),
                found,
            )
        }
    }

    /** The protection's key depends on the generation of the page's orders too. */
    @Test
    fun findsThePicturesOfAChangedProtectedPage() = assertEquals(listOf("0.100 0.125 0.600 0.375"), guide(bytes("pictures-generation")).pictures(0).map { box -> listOf(box.left, box.top, box.right, box.bottom).joinToString(" ") { said(it) } })
}
