package sh.hnet.reader.annotations

import java.io.OutputStream
import sh.hnet.reader.structure.BeginningSource
import sh.hnet.reader.structure.ByteSource
import sh.hnet.reader.structure.PageAnnotation
import sh.hnet.reader.structure.PageDrawing
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.structure.PageMark
import sh.hnet.reader.structure.PageText
import sh.hnet.reader.structure.PdfEditor
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfInput
import sh.hnet.reader.structure.PdfPage
import sh.hnet.reader.structure.PdfReference
import sh.hnet.reader.structure.PdfStructure
import sh.hnet.reader.structure.TextShape
import sh.hnet.reader.structure.drawing
import sh.hnet.reader.structure.highlight
import sh.hnet.reader.structure.moved
import sh.hnet.reader.structure.text

/**
 * Writes the whole new document into [out]: [file] with [edits] (LOGIKA §5i, A1). This app's own annotations are put at the end anew each time; the rest of the file is written anew only when one of those in it changes. Nothing of what was removed or changed is left in it. Throws when that can't be done, or when what was written isn't what it should be.
 *
 * @param draw Makes a document that shows a text of so many points across and down, as [text] wants it
 * @param written What has been written into [out] so far, to be read
 * @return How many bytes at the beginning are those of [file]
 */
fun writeAnnotated(file: ByteSource, password: String?, edits: Edits, out: OutputStream, draw: (TextBox, width: Double, height: Double) -> ByteArray, written: () -> ByteSource): Long {
    val whole = read(file, password)
    val pages = PdfGuide(whole).pages
    val first = firsts(pages)
    fun AnnotationKey.onFirst() = copy(page = first.getOrElse(page) { throw PdfFormatException("There is no page $page") })
    val changed = edits.changed.filter { it.key.place != null }.associateBy { it.key.onFirst() }
    val removed = edits.removed.mapTo(HashSet()) { it.onFirst() }
    val new = edits.changed.filter { it.key.place == null }.map { it.at(it.key.onFirst()) }

    val own = ownPart(whole, first)
    val base = own?.base ?: whole
    // Of the app's own ones those that stay, as they are to look now
    val mine = own?.annotations.orEmpty().filter { it.key !in removed }.map { changed[it.key]?.at(it.key) ?: it } + new
    val before = own?.annotations.orEmpty().filterIsInstance<TextBox>().associateBy { it.key }
    val isOwn = own?.annotations.orEmpty().mapTo(HashSet()) { it.key }
    val counted = CountingStream(out)

    val leaving = removed.filter { it !in isOwn }
    val turning = changed.filterKeys { it !in isOwn }
    val from = if (leaving.isEmpty() && turning.isEmpty()) {
        BeginningSource(file, base.fileSize).copyTo(counted)
        base
    } else {
        val guide = PdfGuide(base)
        PdfEditor(base).rewrite(
            leaving.groupBy({ it.page }, { it.place!! }).mapValues { it.value.toSet() },
            counted,
            turning.entries.groupBy { it.key.page }.mapValues { (page, own) ->
                val before = guide.annotations(page).associateBy { it.place }
                own.associate { (key, now) -> key.place!! to change(now, before[key.place]?.asWritten(page), page, pages[page], draw) }
            },
        )
        if (mine.isEmpty()) null else read(written(), password)
    }
    val keeps = if (from === base) base.fileSize else 0
    if (mine.isNotEmpty() && from != null) {
        val guide = PdfGuide(whole)
        PdfEditor(from).append(
            mine.map { one ->
                val page = one.key.page
                // A text that wasn't touched keeps its letters: this phone may have others
                val form = if (one is TextBox && before[one.key]?.let(one::looksAs) == true) guide.lookOf(page, one.key.place!!) else null
                if (form != null) text(page, pages[page], (one as TextBox).box, one.text, one.shape, whole, form) else written(one, page, pages[page], draw)
            },
            counted,
        )
    }
    check(read(written(), password), counted.count, pages.size, mine.groupBy { it.key.page })
    return keeps
}

/** Those of a file that this app has put there; none when they can't be told from the rest. */
fun ownAnnotations(file: PdfStructure): Set<AnnotationKey> = ownPart(file, firsts(PdfGuide(file).pages))?.annotations.orEmpty().mapTo(HashSet()) { it.key }

/** For each page the one its annotations are counted on: a page may stand in the document twice, with the same annotations, and then they are those of the first one. */
private fun firsts(pages: List<PdfPage>): List<Int> {
    val firsts = HashMap<Int, Int>()
    return pages.mapIndexed { page, it -> (it.entry as? PdfReference)?.let { entry -> firsts.getOrPut(entry.number) { page } } ?: page }
}

/** The annotations this app has put at the end of a file, and the file without them. */
private class OwnPart(val base: PdfStructure, val annotations: List<Annotation>)

/** Null when there is none, or when something in it isn't known to this version: then it is a part of the file like any other. */
private fun ownPart(whole: PdfStructure, first: List<Int>): OwnPart? {
    val base = whole.withoutOwnPart()
    if (base === whole) return null
    val before = PdfGuide(base)
    val now = PdfGuide(whole)
    if (before.pages.size != now.pages.size) return null
    val annotations = ArrayList<Annotation>()
    for (page in now.pages.indices) {
        if (first[page] != page) continue
        val count = before.annotationCount(page)
        val more = now.annotationCount(page) - count
        if (more == 0) continue
        val found = now.annotations(page).filter { it.place >= count && it.canChange }.mapNotNull { it.asWritten(page) }
        if (found.size != more) return null
        annotations += found
    }
    return OwnPart(base, annotations)
}

/** One of the kinds this app writes, as it stands in the file; null for any other. */
private fun PageAnnotation.asWritten(page: Int): Annotation? = when (this) {
    is PageHighlight -> color?.let { Highlight(AnnotationKey(page, place), lines, it) }
    is PageDrawing -> Drawing(AnnotationKey(page, place), lines, color, width, opacity, isStraight = isInk)
    is PageText -> TextBox(AnnotationKey(page, place), box, text, shape.color, shape.size, shape.hasBackground, shape.isFixed)
    is PageMark -> null
}

private val TextBox.shape: TextShape get() = TextShape(color, size, hasBackground, isFixed)

private fun Annotation.at(key: AnnotationKey): Annotation = when (this) {
    is Highlight -> copy(key = key)
    is Drawing -> copy(key = key)
    is TextBox -> copy(key = key)
    is ForeignMark -> this
}

private fun written(annotation: Annotation, page: Int, on: PdfPage, draw: (TextBox, Double, Double) -> ByteArray): PdfEditor.Added = when (annotation) {
    is Highlight -> highlight(page, on, annotation.lines, annotation.color)
    is Drawing -> drawing(page, on, annotation.lines, annotation.color, annotation.width, annotation.opacity, annotation.isStraight)
    is TextBox -> text(page, on, annotation.box, annotation.text, annotation.shape, draw(annotation, annotation.box.width * on.seenWidth, annotation.box.height * on.seenHeight))
    is ForeignMark -> throw PdfFormatException("Only what the app makes can be written")
}

/** What becomes of one in the file itself, which was [before] there. A drawing that is only moved keeps its look: another program may have drawn it finer than this one can. So does a text, whose letters may be those of another phone. */
private fun change(now: Annotation, before: Annotation?, page: Int, on: PdfPage, draw: (TextBox, Double, Double) -> ByteArray): PdfEditor.Change {
    if (now is TextBox && before is TextBox && now.looksAs(before)) return moved(on, before.box, now.box, now.text, now.shape)
    val by = if (now is Drawing && before is Drawing) now.movedFrom(before) else null
    return if (by != null) moved(on, (now as Drawing).lines, by) else written(now, page, on, draw)
}

private fun read(source: ByteSource, password: String?): PdfStructure = PdfStructure.read(source, password, searches = false)?.takeIf { it.isSound } ?: throw PdfFormatException("The file is damaged")

/** What was written has to be a whole file again, with as many pages and with the app's annotations on them. */
private fun check(written: PdfStructure, size: Long, pageCount: Int, own: Map<Int, List<Annotation>>) {
    val guide = PdfGuide(written)
    if (written.fileSize != size) throw PdfFormatException("Only ${written.fileSize} of $size bytes were written")
    if (guide.pages.size != pageCount) throw PdfFormatException("${guide.pages.size} of $pageCount pages were written")
    for ((page, annotations) in own) if (guide.annotations(page).takeLast(annotations.size).map { it.asWritten(page)?.sign } != annotations.map { it.sign }) throw PdfFormatException("The annotations of page $page weren't written")
}

/** What tells one from another without comparing every point. */
private val Annotation.sign: List<Any>
    get() = when (this) {
        is Highlight -> listOf(color)
        is Drawing -> listOf(color, lines.map { it.size })
        is TextBox -> listOf(color, text)
        is ForeignMark -> listOf(kind)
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
