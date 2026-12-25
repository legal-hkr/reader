package sh.hnet.reader.document

import android.graphics.Bitmap
import java.io.Closeable

/** The types of files the app opens, for the file picker; the manifest's filters say the same. */
val DOCUMENT_TYPES = arrayOf("application/pdf")

/** A page's size in the document's own units (points in a PDF). */
data class PageSize(val width: Int, val height: Int)

/**
 * A document as the page view needs it (SPEC §5.1); another format plugs in here. Used only from the page queue's thread: the system's component does one thing at a time.
 */
interface DocumentSource : Closeable {
    val pageCount: Int

    fun size(page: Int): PageSize

    /** Draws the part of the page that starts at [left], [top] and is as large as [bitmap], with the whole page [pageWidth] × [pageHeight] pixels large. The bitmap comes with paper on it. */
    fun draw(page: Int, bitmap: Bitmap, pageWidth: Int, pageHeight: Int, left: Int, top: Int)
}
