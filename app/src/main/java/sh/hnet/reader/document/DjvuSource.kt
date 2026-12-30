package sh.hnet.reader.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import sh.hnet.reader.djvu.DecodedPages
import sh.hnet.reader.djvu.DjvuFile
import sh.hnet.reader.djvu.DjvuFormatException
import sh.hnet.reader.djvu.DjvuPrint
import sh.hnet.reader.djvu.PageDecoder
import sh.hnet.reader.djvu.TextLayer
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.structure.WholeSource
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.Extract
import sh.hnet.reader.text.SearchQuery
import sh.hnet.reader.text.extract
import sh.hnet.reader.text.letterEdges

/** A DjVu drawn by the app's own decoder (LOGIKA §5j). [file] stays open and the caller's. Throws a [DjvuFormatException] when it can't be read. */
fun openDjvu(file: DocumentFile): DocumentSource {
    val own = file.copy()
    return try {
        DjvuSource(own, DjvuFile.read(own))
    } catch (e: Throwable) {
        // Also when there is no memory for its directory
        own.close()
        throw e
    }
}

/** What the system's print page gets of a DjVu; [file] stays the caller's. Throws a [DjvuFormatException] when it can't be read. Should another app make the file shorter meanwhile, the printing fails: pages without what is missing would come out as if they were whole. */
fun printDjvu(file: DocumentFile): DjvuPrint = DjvuPrint(PageDecoder(DjvuFile.read(WholeSource(file)), helpers, ::readJpeg)::decode, ::writeJpeg)

/** Two threads that help with the parts of a page, the same for all documents; without work they go away. */
private val helpers by lazy { ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "djvu").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) } }

/** As many pixels as the decoder shows of any picture. */
private const val MOST_PIXELS = 10_000_000L

/** At this one a scan printed on paper shows no trace of the packing. */
private const val JPEG_QUALITY = 90

/** Null for what isn't a picture the system knows. */
private fun readJpeg(bytes: ByteArray): Pixels? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (options.outWidth.toLong() * options.outHeight / options.inSampleSize / options.inSampleSize > MOST_PIXELS) options.inSampleSize *= 2
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    return bitmap.pixels().also { bitmap.recycle() }
}

private fun writeJpeg(pixels: Pixels): ByteArray {
    val bitmap = Bitmap.createBitmap(pixels.colors, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
    try {
        return ByteArrayOutputStream().also { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) throw IOException("The picture of a page couldn't be packed") }.toByteArray()
    } finally {
        bitmap.recycle()
    }
}

private class DjvuSource(private val file: DocumentFile, private val document: DjvuFile) : DocumentSource {
    private val pages = DecodedPages(PageDecoder(document, helpers, ::readJpeg), limit)
    private var pixels = IntArray(0)

    // The text used last: a search or a selection asks for the same page many times
    private var read: ReadText? = null

    private class ReadText(val page: Int, val layer: TextLayer?)

    override val format: DocumentFormat get() = DocumentFormat.DJVU
    override val pageCount: Int get() = document.pageCount

    /** Of a page that doesn't say it nothing, as of one the system can't open. */
    override fun size(page: Int): PageSize = try {
        document.info(page).let { PageSize(it.shownWidth, it.shownHeight, it.resolution) }
    } catch (_: DjvuFormatException) {
        PageSize(0, 0)
    }

    override fun refine(page: Int): Boolean = pages.refine(page)

    override fun draw(page: Int, bitmap: Bitmap, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        val wide = bitmap.width
        val high = bitmap.height
        if (pixels.size < wide * high) pixels = IntArray(wide * high)
        pages.paint(page, pixels, wide, high, pageWidth, pageHeight, left, top)
        bitmap.setPixels(pixels, 0, wide, 0, 0, wide, high)
    }

    override fun trim() {
        pages.clear()
        pixels = IntArray(0)
        read = null
    }

    override val givesText: Boolean get() = true

    /** The text of a page; null in a scan nobody has put any under, and where it can't be read. */
    private fun layer(page: Int): TextLayer? {
        read?.takeIf { it.page == page }?.let { return it.layer }
        val layer = try {
            try {
                TextLayer.read(document, page)
            } catch (_: OutOfMemoryError) {
                // Or the page would count as one without text for as long as the document is open
                trim()
                TextLayer.read(document, page)
            }
        } catch (_: DjvuFormatException) {
            null
        } catch (_: OutOfMemoryError) {
            return null
        }
        read = ReadText(page, layer)
        return layer
    }

    private fun textSize(page: Int): PageSize = layer(page)?.let { PageSize(it.width, it.height) } ?: size(page)

    /** In the page's pixels, as everything beside its text. */
    override fun lines(page: Int): List<Box> {
        val layer = layer(page) ?: return emptyList()
        val size = size(page)
        return layer.lines.map { Box(it.left * size.width / layer.width, it.top * size.height / layer.height, it.right * size.width / layer.width, it.bottom * size.height / layer.height) }
    }

    override fun text(page: Int): Sequence<PageText?> = sequence { yield(PageText(textSize(page), layer(page)?.words.orEmpty())) }

    override fun letters(page: Int, from: Int, count: Int): IntArray? = layer(page)?.let { letterEdges(it.letters(from, count)) }

    override fun find(page: Int, query: SearchQuery): PageMatches = PageMatches(textSize(page), layer(page)?.let { query.find(it::find) }.orEmpty())

    override fun hasText(page: Int): Boolean = layer(page) != null

    override fun extract(page: Int, start: Int, query: SearchQuery): Extract = extract(start, find(page, query).all.firstOrNull { it.start == start }?.end, query) { from, until -> layer(page)?.text(from, until).orEmpty() }

    // It has no password to begin with
    override fun writeWithoutPassword(target: ParcelFileDescriptor) = target.use { throw UnsupportedOperationException("No passwords in a DjVu") }

    override fun close() {
        trim()
        file.close()
    }

    private companion object {
        /** Bytes of the pages kept: eight or more of a magazine, or two that are photographs all over. */
        val limit: Long get() = (Runtime.getRuntime().maxMemory() / 3).coerceAtMost(96L shl 20)
    }
}
