package sh.hnet.reader.annotations

import java.io.OutputStream
import sh.hnet.reader.structure.BeginningSource
import sh.hnet.reader.structure.ByteSource
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.structure.PdfEditor
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfInput
import sh.hnet.reader.structure.PdfReference
import sh.hnet.reader.structure.PdfStructure
import sh.hnet.reader.structure.highlight

/**
 * Writes the whole new document into [out]: [file] with [edits] (LOGIKA §5i, A1). This app's own annotations are put at the end anew each time; the rest of the file is written anew only when one of those in it changes. Nothing of what was removed or changed is left in it. Throws when that can't be done, or when what was written isn't what it should be.
 *
 * @param written What has been written into [out] so far, to be read
 * @return How many bytes at the beginning are those of [file]
 */
fun writeAnnotated(file: ByteSource, password: String?, edits: Edits, out: OutputStream, written: () -> ByteSource): Long {
    val whole = read(file, password)
    val pages = PdfGuide(whole).pages
    // A page may stand in the document twice, with the same annotations: they are those of the first one
    val firsts = HashMap<Int, Int>()
    val first = pages.mapIndexed { page, it -> (it.entry as? PdfReference)?.let { entry -> firsts.getOrPut(entry.number) { page } } ?: page }
    fun HighlightKey.onFirst() = copy(page = first.getOrElse(page) { throw PdfFormatException("There is no page $page") })
    val changed = edits.highlights.filter { it.key.place != null }.associateBy { it.key.onFirst() }
    val removed = edits.removed.mapTo(HashSet()) { it.onFirst() }
    val new = edits.highlights.filter { it.key.place == null }.map { it.copy(key = it.key.onFirst()) }

    val own = ownPart(whole, first)
    val base = own?.base ?: whole
    // Of the app's own ones those that stay, as they are to look now
    val mine = own?.highlights.orEmpty().filter { it.key !in removed }.map { changed[it.key]?.copy(key = it.key) ?: it } + new
    val isOwn = own?.highlights.orEmpty().mapTo(HashSet()) { it.key }
    val counted = CountingStream(out)

    val leaving = removed.filter { it !in isOwn }
    val turning = changed.filterKeys { it !in isOwn }
    val from = if (leaving.isEmpty() && turning.isEmpty()) {
        BeginningSource(file, base.fileSize).copyTo(counted)
        base
    } else {
        PdfEditor(base).rewrite(
            leaving.groupBy({ it.page }, { it.place!! }).mapValues { it.value.toSet() },
            counted,
            turning.entries.groupBy { it.key.page }.mapValues { (page, own) -> own.associate { (key, highlight) -> key.place!! to highlight(page, pages[page], highlight.lines, highlight.color) } },
        )
        if (mine.isEmpty()) null else read(written(), password)
    }
    val keeps = if (from === base) base.fileSize else 0
    if (mine.isNotEmpty() && from != null) {
        PdfEditor(from).append(mine.map { highlight(it.key.page, pages[it.key.page], it.lines, it.color) }, counted)
    }
    check(read(written(), password), counted.count, pages.size, mine.groupBy { it.key.page })
    return keeps
}

/** The annotations this app has put at the end of a file, and the file without them. */
private class OwnPart(val base: PdfStructure, val highlights: List<Highlight>)

/** Null when there is none, or when something in it isn't known to this version: then it is a part of the file like any other. */
private fun ownPart(whole: PdfStructure, first: List<Int>): OwnPart? {
    val base = whole.withoutOwnPart()
    if (base === whole) return null
    val before = PdfGuide(base)
    val now = PdfGuide(whole)
    if (before.pages.size != now.pages.size) return null
    val highlights = ArrayList<Highlight>()
    for (page in now.pages.indices) {
        if (first[page] != page) continue
        val count = before.annotationCount(page)
        val more = now.annotationCount(page) - count
        if (more == 0) continue
        val found = now.highlights(page).filter { it.place >= count && it.canChange }.mapNotNull { it.asWritten(page) }
        if (found.size != more) return null
        highlights += found
    }
    return OwnPart(base, highlights)
}

private fun PageHighlight.asWritten(page: Int): Highlight? = color?.let { Highlight(HighlightKey(page, place), lines, it) }

private fun read(source: ByteSource, password: String?): PdfStructure = PdfStructure.read(source, password, searches = false)?.takeIf { it.isSound } ?: throw PdfFormatException("The file is damaged")

/** What was written has to be a whole file again, with as many pages and with the app's annotations on them. */
private fun check(written: PdfStructure, size: Long, pageCount: Int, own: Map<Int, List<Highlight>>) {
    val guide = PdfGuide(written)
    if (written.fileSize != size) throw PdfFormatException("Only ${written.fileSize} of $size bytes were written")
    if (guide.pages.size != pageCount) throw PdfFormatException("${guide.pages.size} of $pageCount pages were written")
    for ((page, highlights) in own) if (guide.highlights(page).takeLast(highlights.size).map { it.color } != highlights.map { it.color }) throw PdfFormatException("The annotations of page $page weren't written")
}

private fun ByteSource.copyTo(out: OutputStream) {
    val input = PdfInput(this)
    var at = 0L
    while (at < size) {
        val piece = input.bytes(at, minOf(size - at, PIECE).toInt())
        if (piece.isEmpty()) throw PdfFormatException("The file ended after $at of $size bytes")
        out.write(piece)
        at += piece.size
    }
}

private class CountingStream(private val out: OutputStream) : OutputStream() {
    var count = 0L
        private set

    override fun write(byte: Int) {
        out.write(byte)
        count++
    }

    override fun write(bytes: ByteArray, from: Int, length: Int) {
        out.write(bytes, from, length)
        count += length
    }
}

private const val PIECE = 1L shl 18
