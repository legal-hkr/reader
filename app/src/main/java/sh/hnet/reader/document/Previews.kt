package sh.hnet.reader.document

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import kotlin.math.min
import kotlin.math.roundToInt
import sh.hnet.reader.data.DocumentRecord
import sh.hnet.reader.pages.PageEngine
import sh.hnet.reader.pages.PagePoint
import sh.hnet.reader.pages.PageWindow
import sh.hnet.reader.pages.Place
import sh.hnet.reader.pages.Strip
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

    /** [start]: the point of the document at the picture's upper edge, for a window. */
    class Drawn(val image: ImageBitmap, val start: PagePoint? = null) : Preview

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

    private val kept = object : LruCache<Key, Kept>(LIMIT) {
        override fun sizeOf(key: Key, value: Kept): Int = value.preview.image.width * value.preview.image.height * 4
    }

    /** What was drawn before, perhaps at an earlier place: shown until [look] has something newer. */
    fun last(record: DocumentRecord, size: PreviewSize): Preview = kept[Key(record.fingerprint, size)]?.preview ?: Preview.Blank

    /** Looks at the file and draws what isn't in memory. */
    suspend fun look(record: DocumentRecord, size: PreviewSize): Preview {
        val address = record.address ?: return Preview.Gone
        val file = when (val glance = files.glance(address.toUri())) {
            is Glance.Here -> glance.file
            Glance.Gone -> return Preview.Gone
            Glance.Unknown -> return last(record, size)
        }
        return file.use {
            val key = Key(record.fingerprint, size)
            val place = record.place.takeIf { size is PreviewSize.Window }
            kept[key]?.takeIf { it.place == place }?.let { return it.preview }
            // In turns with the pages of open documents, and not at all once the row has gone from the screen
            val preview = engine.runInSteps(sequence<Preview?> { yield(draw(file, size, record.place)) })
            if (preview is Preview.Drawn) kept.put(key, Kept(preview, place))
            preview
        }
    }

    fun clear() = kept.evictAll()

    private fun draw(file: DocumentFile, size: PreviewSize, place: Place): Preview = try {
        openPdf(file).use { source ->
            when (size) {
                is PreviewSize.Window -> window(source, size, place)
                is PreviewSize.FirstPage -> Preview.Drawn(firstPage(source, size).asImageBitmap())
            }
        }
    } catch (_: SecurityException) {
        // Said only of a password
        Preview.Locked
    } catch (_: Exception) {
        Preview.Unreadable
    } catch (_: OutOfMemoryError) {
        // The pages of open documents can be drawn again
        engine.trim()
        Preview.Blank
    }

    private fun firstPage(source: DocumentSource, size: PreviewSize.FirstPage): Bitmap {
        val page = source.size(0)
        val scale = min(size.width.toDouble() / page.width, size.height.toDouble() / page.height)
        val width = (page.width * scale).roundToInt().coerceAtLeast(1)
        val height = (page.height * scale).roundToInt().coerceAtLeast(1)
        return paper(width, height).also { source.draw(0, it, width, height, 0, 0) }
    }

    /** The gaps between pages stay see-through. */
    private fun window(source: DocumentSource, size: PreviewSize.Window, place: Place): Preview.Drawn {
        val heights = HashMap<Int, Int>()
        fun heightOf(page: Int): Int = heights.getOrPut(page) { source.size(page).let { (it.height.toDouble() / it.width * size.width).roundToInt().coerceAtLeast(1) } }

        val strips = PageWindow.strips(size.height, size.gap, place, source.pageCount, ::heightOf) { page, y ->
            val scale = size.width.toDouble() / source.size(page).width
            (PageWindow.lineStart(linesOf(source, page), y / scale, size.margin / scale) * scale).roundToInt()
        }
        val whole = createBitmap(size.width, size.height)
        val canvas = Canvas(whole)
        for (strip in strips) {
            val part = part(source, strip, size.width)
            canvas.drawBitmap(part, 0f, strip.at.toFloat(), null)
            part.recycle()
        }
        return Preview.Drawn(whole.asImageBitmap(), strips.firstOrNull()?.let { PagePoint(it.page, it.top.toDouble() / it.pageHeight) })
    }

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
    }
}
