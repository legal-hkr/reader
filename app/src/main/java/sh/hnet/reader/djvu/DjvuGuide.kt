package sh.hnet.reader.djvu

import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.time.ZoneId
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.ContentsEntry
import sh.hnet.reader.pages.LinkTarget
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.structure.DocumentInfo
import sh.hnet.reader.structure.PdfTexts

/** What leads around a DjVu and what it says about itself (LOGIKA §5j, V10): its outline, the links on its pages, its title and author. Throws a [DjvuFormatException] for what can't be read. For one thread at a time. */
class DjvuGuide(private val file: DjvuFile) {
    // How links name pages. Several may have one title
    private val identifiers = HashMap<String, Int>()
    private val titles = HashMap<String, MutableList<Int>>()
    private val names = HashMap<String, Int>()

    init {
        file.labels.forEachIndexed { page, label ->
            if (label.identifier.isNotEmpty()) identifiers.putIfAbsent(label.identifier, page)
            label.title?.let { titles.getOrPut(it, ::ArrayList) += page }
            label.name?.let { names.putIfAbsent(it, page) }
        }
    }

    fun contents(): Contents {
        val bytes = Bzz.unpack(file.outline ?: return Contents.NONE, most = MOST_BYTES)
        if (bytes.size < 2) return Contents.NONE
        val entries = ArrayList<ContentsEntry>()
        // How many entries are still to come in each one that is open
        val open = ArrayList<Int>()
        var at = 2
        for (i in 0 until minOf(bytes.unsigned16(0), Contents.MOST_ENTRIES)) {
            if (at + 4 > bytes.size) break
            // The one number here with its lower byte first
            val children = bytes.unsigned(at) or (bytes.unsigned(at + 1) shl 8)
            val title = text(bytes, at + 4, bytes.unsigned16(at + 2))
            at += 4 + bytes.unsigned16(at + 2)
            if (at + 3 > bytes.size) break
            val length = bytes.unsigned(at) shl 16 or bytes.unsigned16(at + 1)
            val address = text(bytes, at + 3, length)
            at += 3 + length
            while (open.isNotEmpty() && open.last() == 0) open.removeAt(open.lastIndex)
            val level = open.size
            if (level > 0) open[level - 1]--
            if (children > 0) open += children
            val name = PdfTexts.tidy(title)?.take(Contents.LONGEST_TITLE)
            // Neither a name nor anything under it: nothing to show
            if (name != null || children > 0) entries += ContentsEntry(name ?: Contents.NO_TITLE, minOf(level, DEEPEST), (target(address, null) as? LinkTarget.Inside)?.spot)
        }
        return Contents(entries)
    }

    private fun text(bytes: ByteArray, from: Int, length: Int): String = if (from >= bytes.size) "" else String(bytes, from, minOf(length, bytes.size - from))

    fun links(page: Int): List<PageLink> {
        val areas = annotations(page).filter { it.name == "maparea" }
        if (areas.isEmpty()) return emptyList()
        val info = file.info(page)
        return areas.asSequence().mapNotNull { area -> link(area, page, info.shownWidth.toDouble(), info.shownHeight.toDouble()) }.take(MOST_LINKS).toList()
    }

    /** (maparea address comment (rect left bottom width height) …), in the pixels of the page as it is shown, from its bottom left corner. */
    private fun link(area: Annotation.Listed, page: Int, width: Double, height: Double): PageLink? {
        val address = when (val address = area.items.getOrNull(1)) {
            is Annotation.Text -> address.text
            // With the window it is to be opened in
            is Annotation.Listed -> (address.items.getOrNull(1) as? Annotation.Text)?.text
            else -> null
        } ?: return null
        val target = target(address, page) ?: return null
        val shape = area.items.filterIsInstance<Annotation.Listed>().firstOrNull { it.name in SHAPES } ?: return null
        val numbers = shape.items.drop(1).map { ((it as? Annotation.Name)?.name?.toDoubleOrNull() ?: return null).takeIf(Double::isFinite) ?: return null }
        if (numbers.size < 4) return null
        val isRoundPoints = shape.name == "poly" || shape.name == "line"
        val across = if (isRoundPoints) numbers.filterIndexed { at, _ -> at % 2 == 0 } else listOf(numbers[0], numbers[0] + numbers[2])
        val up = if (isRoundPoints) numbers.filterIndexed { at, _ -> at % 2 == 1 } else listOf(numbers[1], numbers[1] + numbers[3])
        val box = PageBox((across.min() / width).coerceIn(0.0, 1.0), (1 - up.max() / height).coerceIn(0.0, 1.0), (across.max() / width).coerceIn(0.0, 1.0), (1 - up.min() / height).coerceIn(0.0, 1.0))
        return if (box.width > 0 && box.height > 0) PageLink(listOf(box), target) else null
    }

    /** Where an [address] on [page], or in the outline, leads; null for a page that isn't there. */
    private fun target(address: String, page: Int?): LinkTarget? {
        val text = address.trim()
        val label = when {
            text.isEmpty() -> return null
            text.startsWith('#') -> text.substring(1)
            // An order to the program that shows the document
            text.startsWith('?') -> PAGE_ORDER.find(text)?.groupValues?.get(1) ?: return null
            text in identifiers -> text
            else -> return LinkTarget.Address(text)
        }
        return (pageOf(label, page) ?: unescaped(label)?.let { pageOf(it, page) })?.let { LinkTarget.Inside(Spot(it)) }
    }

    /** In the order the format's description gives: an identifier, a step from the page with the link, a title, the page's number, a name. */
    private fun pageOf(label: String, page: Int?): Int? {
        identifiers[label]?.let { return it }
        if (STEP.matches(label)) return label.toIntOrNull()?.let { page?.plus(it) }?.takeIf { it in 0 until file.pageCount }
        titles[label]?.let { all -> return all.firstOrNull { it >= (page ?: 0) } ?: all.first() }
        return label.toIntOrNull()?.minus(1)?.takeIf { it in 0 until file.pageCount } ?: names[label]
    }

    private fun unescaped(label: String): String? = if ('%' !in label) null else try {
        URLDecoder.decode(label.replace("+", "%2B"), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun info(zone: ZoneId = ZoneId.systemDefault()): DocumentInfo {
        // The document's own stands in what all its pages share, that of a single page in the page
        val entries = (file.sharedAnnotations?.let(::annotations).orEmpty() + annotations(0)).filter { it.name == "metadata" }.flatMap { it.items }.filterIsInstance<Annotation.Listed>()
        fun value(name: String) = entries.firstNotNullOfOrNull { entry -> if (entry.name.equals(name, ignoreCase = true)) (entry.items.getOrNull(1) as? Annotation.Text)?.let { PdfTexts.tidy(it.text) } else null }
        return DocumentInfo(value("Title"), value("Author"), value("CreationDate")?.let { PdfTexts.date(it, zone) }, value("ModDate")?.let { PdfTexts.date(it, zone) })
    }

    private fun annotations(page: Int): List<Annotation.Listed> = annotations(file.content(page))

    /** Those of a page and of what it shares with others, read as one text. */
    private fun annotations(content: DjvuFile.Content): List<Annotation.Listed> {
        val whole = ByteArrayOutputStream()
        var failed = 0
        for (chunk in content.all()) {
            if (chunk.id != "ANTa" && chunk.id != "ANTz" || whole.size() > MOST_BYTES || failed >= MOST_FAILED) continue
            try {
                whole.write(file.bytes(chunk).let { if (chunk.id == "ANTz") Bzz.unpack(it, most = MOST_BYTES) else it })
            } catch (_: DjvuFormatException) {
                // The others may still be read. Some take long to fail
                failed++
            }
            whole.write('\n'.code)
        }
        return Annotation.read(whole.toByteArray())
    }

    private companion object {
        const val MOST_BYTES = 8 shl 20
        const val MOST_FAILED = 8
        const val MOST_LINKS = 5_000

        /** The highest level of an entry of the contents. */
        const val DEEPEST = 31
        val SHAPES = setOf("rect", "oval", "text", "poly", "line")
        val STEP = Regex("[+-]\\d+")
        val PAGE_ORDER = Regex("[?&]page=([^&]+)", RegexOption.IGNORE_CASE)
    }
}
