package sh.hnet.reader.document

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import java.io.Closeable
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.Extract
import sh.hnet.reader.text.Found
import sh.hnet.reader.text.SearchQuery
import sh.hnet.reader.text.Word

/** A page's size in the document's own units, [perInch] of them to an inch: points in a PDF, the pixels it was scanned in in a DjVu. */
data class PageSize(val width: Int, val height: Int, val perInch: Int = 72)

/** The words of a page; none in a scan, and none where the system doesn't give text. [size] is in their units, which are about points in every format. */
class PageText(val size: PageSize, val words: List<Word>)

/** What the search has found on a page, in the order of its text; [size] is in the units of its places. */
class PageMatches(val size: PageSize, val all: List<Found>)

/**
 * A document as the page view needs it (SPEC §5.1); another format plugs in here. Used only from the page queue's thread: the system's component does one thing at a time.
 */
interface DocumentSource : Closeable {
    val format: DocumentFormat

    val pageCount: Int

    /** Whether it gives the text of its pages at all; without it a page of text looks like a picture. */
    val givesText: Boolean

    fun size(page: Int): PageSize

    /** Takes one step towards drawing a page at its full sharpness, where that takes long; false when it is ready for it. Without that [draw] gives a picture that will do while it is small. */
    fun refine(page: Int): Boolean = false

    /** Draws the part of the page that starts at [left], [top] and is as large as [bitmap], with the whole page [pageWidth] × [pageHeight] pixels large. The bitmap comes with paper on it. */
    fun draw(page: Int, bitmap: Bitmap, pageWidth: Int, pageHeight: Int, left: Int, top: Int)

    /** The boxes of the page's lines of text, from one question to the system; none in a scan. */
    fun lines(page: Int): List<Box>

    /** Reads the page's words, step by step: nulls while there is more to read, the text at last. */
    fun text(page: Int): Sequence<PageText?>

    /** Where the [count] letters of a page from the index [from] on begin, and where the last one ends, in the units of [text]; null when it can't be told. */
    fun letters(page: Int, from: Int, count: Int): IntArray?

    /** Looks for [query] on a page. */
    fun find(page: Int, query: SearchQuery): PageMatches

    /** Whether there is any text on a page. */
    fun hasText(page: Int): Boolean

    /** The match of [query] that begins at the index [start], with what stands around it. */
    fun extract(page: Int, start: Int, query: SearchQuery): Extract

    /** Gives back the memory it can do without until it draws again. */
    fun trim() = Unit

    /** Writes the document, opened with its password, into [target] without one, and closes [target]. The system doesn't say when that fails: look at what was written. */
    fun writeWithoutPassword(target: ParcelFileDescriptor)
}
