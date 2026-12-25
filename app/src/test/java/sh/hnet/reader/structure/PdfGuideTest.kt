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
        for (name in listOf("guide", "guide-protected")) {
            val bytes = bytes(name)
            for (at in bytes.indices step 5) {
                val structure = PdfStructure.read(ByteArraySource(bytes.copyOf().also { it[at] = (it[at] + 1).toByte() }), "haslo") ?: continue
                PdfGuide(structure).run {
                    read()
                    for (page in 0..6) links(page)
                }
            }
        }
    }
}
