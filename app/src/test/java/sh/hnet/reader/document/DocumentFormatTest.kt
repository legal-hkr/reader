package sh.hnet.reader.document

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import sh.hnet.reader.structure.ByteArraySource

class DocumentFormatTest {
    private fun of(bytes: ByteArray) = DocumentFormat.of(ByteArraySource(bytes))

    @Test
    fun theContentTellsTheFormat() {
        assertEquals(DocumentFormat.DJVU, of(checkNotNull(javaClass.getResourceAsStream("/djvu/letters.djvu")).use { it.readBytes() }))
        assertEquals(DocumentFormat.PDF, of("%PDF-1.7 and more of it".toByteArray()))
        assertEquals(DocumentFormat.PDF, of(ByteArray(0)))
    }

    @Test
    fun otherAppsCanGiveWhatThePickerShows() {
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).documentElement
        fun Element.all(name: String) = getElementsByTagName(name).let { found -> List(found.length) { found.item(it) as Element } }
        val filters = manifest.all("intent-filter").map { filter -> filter.all("data").map { it.getAttribute("android:mimeType") }.filter { it.isNotEmpty() } }.filter { it.isNotEmpty() }
        assertEquals(List(2) { DocumentFormat.TYPES.toList() }, filters)
    }
}
