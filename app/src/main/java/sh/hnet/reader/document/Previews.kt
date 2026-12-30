package sh.hnet.reader.document

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.hnet.reader.data.DocumentRecord
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageEngine
import sh.hnet.reader.pages.PageLook
import sh.hnet.reader.pages.PagePoint
import sh.hnet.reader.pages.PageWindow
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.pages.Place
import sh.hnet.reader.pages.Strip
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfStructure
import sh.hnet.reader.text.Box

/** The size of a picture in the history, in pixels. */
sealed interface PreviewSize {
    /** The place the document was left at, in a window (SPEC §5.3); [margin] stays over a line it begins with. */
    data class Window(val width: Int, val height: Int, val gap: Int, val margin: Int) : PreviewSize

    /** The whole first page, no larger than this. */
    data class FirstPage(val width: Int, val height: Int) : PreviewSize
}

/** What the history shows of a document's file. */
sealed interface Preview {
    /** Not known yet, or not to be had: blank paper. */
    data object Blank : Preview

    /** [parts]: the pages in it, from the top; [start]: the point of the document at the picture's upper edge, for a window. */
    class Drawn(val image: ImageBitmap, val parts: List<Part>, val start: PagePoint? = null) : Preview {
        /** Whether it can be shown in dark pages. */
        val isLookedAt: Boolean get() = parts.all { it.look != null }
    }

    /** What of a [page] is in a picture, in its pixels: the rows [from] one [until] another, of a page that would begin at [pageTop] and be [pageHeight] high. [look]: known only when dark pages were asked for. */
    class Part(val page: Int, val from: Int, val until: Int, val pageTop: Int, val pageHeight: Int, val look: PageLook?)

    /** The file has a password. */
    data object Locked : Preview

    /** The system doesn't open it, or can't draw it. */
    data object Unreadable : Preview

    data object Gone : Preview
}

/** The pictures of the start screen: drawn when they are needed and kept only in memory, never written to the phone (SPEC §6.1.1). */
class Previews(private val files: FileAccess, private val engine: PageEngine) {
    private data class Key(val fingerprint: String, val size: PreviewSize)
    private class Kept(val preview: Preview.Drawn, val place: Place?)

    // Files are read one at a time, and beside the drawing: the pages of a long document take a while to find
    private val reading = Dispatchers.IO.limitedParallelism(1)

    private val kept = object : LruCache<Key, Kept>(LIMIT) {
        override fun sizeOf(key: Key, value: Kept): Int = value.preview.image.width * value.preview.image.height * 4
    }

    /** What was drawn before, perhaps at an earlier place: shown until [look] has something newer. */
    fun last(record: DocumentRecord, size: PreviewSize): Preview = kept[Key(record.fingerprint, size)]?.preview ?: Preview.Blank

    /** Looks at the file and draws what isn't in memory, for [dark] pages with what has to be known for them. */
    suspend fun look(record: DocumentRecord, size: PreviewSize, dark: Boolean): Preview {
        val address = record.address ?: return Preview.Gone
        val file = when (val glance = files.glance(address.toUri())) {
            is Glance.Here -> glance.file
            Glance.Gone -> return Preview.Gone
            Glance.Unknown -> return last(record, size)
        }
        return file.use {
            val key = Key(record.fingerprint, size)
            val place = record.place.takeIf { size is PreviewSize.Window }
            kept[key]?.takeIf { it.place == place && (!dark || it.preview.isLookedAt) }?.let { return it.preview }
            val drawn = inTurn(file) { source -> draw(source, size, record.place) }
            val preview = if (dark && drawn is Preview.Drawn) lookedAt(file, drawn) else drawn
            if (preview is Preview.Drawn) kept.put(key, Kept(preview, place))
            preview
        }
    }

    /** Does [work] with the opened [file] in turns with the pages of open documents, giving way to them at each null it yields; it ends once the row has gone from the screen. */
    private suspend fun inTurn(file: DocumentFile, work: suspend SequenceScope<Preview?>.(DocumentSource) -> Preview): Preview {
        var source: DocumentSource? = null
        try {
            return engine.runInSteps(sequence {
                yield(
                    try {
                        work(openDocument(file).also { source = it })
                    } catch (_: SecurityException) {
                        // Said only of a password
                        Preview.Locked
                    } catch (_: Exception) {
                        Preview.Unreadable
                    } catch (_: OutOfMemoryError) {
                        // The pages of open documents can be drawn again
                        engine.makeRoom()
                        Preview.Blank
                    }
                )
            })
        } finally {
            // Here, as the work may have been given up half way
            engine.post { source?.close() }
        }
    }

    /** What has to be known of the pages in a picture for dark ones. A damaged file isn't searched here: its photos are then turned over with the print. */
    private suspend fun lookedAt(file: DocumentFile, preview: Preview.Drawn): Preview {
        val pictures = withContext(reading) {
            try {
                when (DocumentFormat.of(file)) {
                    DocumentFormat.PDF -> {
                        val guide = PdfStructure.read(file, searches = false)?.let(::PdfGuide)
                        preview.parts.associate { it.page to guide?.pictures(it.page).orEmpty() }
                    }
                    DocumentFormat.DJVU -> preview.parts.associate { it.page to DjvuDocumentGuide.SCAN }
                }
            } catch (_: IOException) {
                // The file has gone since it was drawn
                emptyMap()
            }
        }
        fun with(look: (Int) -> PageLook) = Preview.Drawn(preview.image, preview.parts.map { Preview.Part(it.page, it.from, it.until, it.pageTop, it.pageHeight, look(it.page)) }, preview.start)
        if (pictures.values.all { it.isEmpty() }) return with { PageLook.PLAIN }
        return inTurn(file) { source -> with { page -> lookOf(source, page, pictures.getValue(page)) } }
    }

    fun clear() = kept.evictAll()

    private suspend fun SequenceScope<Preview?>.draw(source: DocumentSource, size: PreviewSize, place: Place): Preview = when (size) {
        is PreviewSize.Window -> window(source, size, place)
        is PreviewSize.FirstPage -> firstPage(source, size).let { Preview.Drawn(it.asImageBitmap(), listOf(Preview.Part(0, 0, it.height, 0, it.height, null))) }
    }

    /** Seen in the same size as the page view sees it, so that both find the same photos. */
    private fun lookOf(source: DocumentSource, page: Int, pictures: List<PageBox>): PageLook {
        if (pictures.isEmpty()) return PageLook.PLAIN
        val size = sizeOf(source, page)
        val height = (size.height.toDouble() / size.width * LOOK_WIDTH).roundToInt().coerceIn(1, LOOK_MOST_HEIGHT)
        val soft = paper(LOOK_WIDTH, height)
        return try {
            source.draw(page, soft, LOOK_WIDTH, height, 0, 0)
            PageLook.of(soft.pixels(), pictures)
        } catch (_: Exception) {
            // Blank in the picture too
            PageLook.PLAIN
        } finally {
            soft.recycle()
        }
    }

    private fun firstPage(source: DocumentSource, size: PreviewSize.FirstPage): Bitmap {
        val page = sizeOf(source, 0)
        val scale = min(size.width.toDouble() / page.width, size.height.toDouble() / page.height)
        val width = (page.width * scale).roundToInt().coerceAtLeast(1)
        val height = (page.height * scale).roundToInt().coerceAtLeast(1)
        return paper(width, height).also { source.draw(0, it, width, height, 0, 0) }
    }

    /** The gaps between pages stay see-through. */
    private suspend fun SequenceScope<Preview?>.window(source: DocumentSource, size: PreviewSize.Window, place: Place): Preview.Drawn {
        val heights = HashMap<Int, Int>()
        fun heightOf(page: Int): Int = heights.getOrPut(page) { sizeOf(source, page).let { (it.height.toDouble() / it.width * size.width).roundToInt().coerceAtLeast(1) } }

        val strips = PageWindow.strips(size.height, size.gap, place, source.pageCount, ::heightOf) { page, y ->
            val scale = size.width.toDouble() / sizeOf(source, page).width
            (PageWindow.lineStart(linesOf(source, page), y / scale, size.margin / scale) * scale).roundToInt()
        }
        val whole = createBitmap(size.width, size.height)
        val canvas = Canvas(whole)
        var problem: Exception? = null
        var blanks = 0
        for (strip in strips) {
            val part = try {
                // As sharp as the page itself: the card is nearly as wide as the screen
                while (source.refine(strip.page)) yield(null)
                part(source, strip, size.width)
            } catch (e: Exception) {
                // One damaged page doesn't take the others with it
                problem = e
                blanks++
                paper(size.width, strip.height)
            }
            canvas.drawBitmap(part, 0f, strip.at.toFloat(), null)
            part.recycle()
        }
        problem?.let { if (blanks == strips.size) throw it }
        val parts = strips.map { Preview.Part(it.page, it.at, it.at + it.height, it.at - it.top, it.pageHeight, null) }
        return Preview.Drawn(whole.asImageBitmap(), parts, strips.firstOrNull()?.let { PagePoint(it.page, it.top.toDouble() / it.pageHeight) })
    }

    /** A page that doesn't say its size gets A4's, as in the page view. */
    private fun sizeOf(source: DocumentSource, page: Int): PageSize = source.size(page).takeIf { it.width > 0 && it.height > 0 } ?: PageSize(595, 842)

    /** A picture that cuts a line is better than none. */
    private fun linesOf(source: DocumentSource, page: Int): List<Box> = try {
        source.lines(page)
    } catch (_: Exception) {
        emptyList()
    }

    private fun part(source: DocumentSource, strip: Strip, width: Int): Bitmap = paper(width, strip.height).also { source.draw(strip.page, it, width, strip.pageHeight, 0, strip.top) }

    private fun paper(width: Int, height: Int): Bitmap = createBitmap(width, height).apply { eraseColor(Color.WHITE) }

    private companion object {
        /** Bytes: the card and some fifty first pages. */
        const val LIMIT = 16 shl 20

        /** About a quarter of the screen, as the page view's soft pages. */
        const val LOOK_WIDTH = 320
        const val LOOK_MOST_HEIGHT = 4096
    }
}

/** For [PageLook.of]. */
fun Bitmap.pixels(): Pixels = Pixels(width, height, IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) })
