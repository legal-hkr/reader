package sh.hnet.reader.document

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.graphics.pdf.models.PageMatchBounds
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import kotlin.math.roundToInt
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.Extract
import sh.hnet.reader.text.Found
import sh.hnet.reader.text.SearchQuery
import sh.hnet.reader.text.Selected
import sh.hnet.reader.text.letterEdges
import sh.hnet.reader.text.readWords

/** Whether this phone's component draws all the annotations the app makes; older ones leave some out (LOGIKA §5i, A12). */
val showsAnnotations: Boolean get() = SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 18

/** Whether this phone's component takes a password. An Android 14 without the newer one doesn't. */
val opensProtectedFiles: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13

/**
 * A PDF drawn by the system (SPEC §7.1): `PdfRenderer` from Android 15 up, `PdfRendererPreV` on an Android 14 with the newer component, and there without it the old `PdfRenderer`, which only draws. [file] stays open and the caller's. Throws a [SecurityException] when the file has a password and [password] is missing or wrong.
 */
fun openPdf(file: DocumentFile, password: String? = null): DocumentSource {
    val given = file.forComponent()
    return try {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> CurrentPdf(if (password == null) PdfRenderer(given) else PdfRenderer(given, LoadParams.Builder().setPassword(password).build()))
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> PreVPdf(if (password == null) PdfRendererPreV(given) else PdfRendererPreV(given, LoadParams.Builder().setPassword(password).build()))
            else -> OldPdf(PdfRenderer(given))
        }
    } catch (e: Exception) {
        given.close()
        throw e
    }
}

/** Keeps the page used last open: reading a page's content costs as much as drawing it, and a page is drawn in several pieces. */
private abstract class PdfSource<P : AutoCloseable> : DocumentSource {
    private var page: P? = null
    private var index = -1

    protected abstract fun open(page: Int): P
    protected abstract fun sizeOf(page: P): PageSize
    protected abstract fun render(page: P, bitmap: Bitmap, matrix: Matrix)
    protected abstract fun closeDocument()

    override val format: DocumentFormat get() = DocumentFormat.PDF

    override val givesText: Boolean get() = true

    /** The text between two indexes of the page's characters. */
    protected open fun select(page: P, from: Int, until: Int): Selected? = null

    /** Where the system finds [text] on the page. */
    protected open fun search(page: P, text: String): List<Found> = emptyList()

    private fun held(index: Int): P {
        page?.takeIf { this.index == index }?.let { return it }
        release()
        return open(index).also {
            page = it
            this.index = index
        }
    }

    private fun release() {
        val last = page
        page = null
        index = -1
        last?.close()
    }

    override fun size(page: Int): PageSize = sizeOf(held(page))

    override fun draw(page: Int, bitmap: Bitmap, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        val held = held(page)
        val size = sizeOf(held)
        val matrix = Matrix()
        matrix.setScale(pageWidth.toFloat() / size.width, pageHeight.toFloat() / size.height)
        matrix.postTranslate(-left.toFloat(), -top.toFloat())
        render(held, bitmap, matrix)
    }

    override fun lines(page: Int): List<Box> = select(held(page), 0, Int.MAX_VALUE)?.boxes.orEmpty()

    // The page is asked for anew every time: between two steps another one may have been drawn
    override fun text(page: Int): Sequence<PageText?> = readWords { from, until -> select(held(page), from, until) }.map { words -> words?.let { PageText(size(page), it) } }

    override fun letters(page: Int, from: Int, count: Int): IntArray? = letterEdges(List(count) { select(held(page), from + it, from + it + 1)?.boxes?.reduceOrNull(Box::union) })

    override fun find(page: Int, query: SearchQuery): PageMatches {
        val held = held(page)
        return PageMatches(sizeOf(held), query.find { search(held, it) })
    }

    override fun hasText(page: Int): Boolean = select(held(page), 0, Int.MAX_VALUE)?.text?.isNotBlank() == true

    override fun extract(page: Int, start: Int, query: SearchQuery): Extract {
        val held = held(page)
        val from = (start - Extract.BEFORE).coerceAtLeast(0)
        val length = query.text.length + Extract.AFTER
        val before = if (start > 0) select(held, from, start)?.text.orEmpty() else ""
        val after = select(held, start, start + length)?.text.orEmpty()
        return Extract.of(before, cutBefore = from > 0, after, cutAfter = after.length >= length, query.text)
    }

    override fun close() {
        release()
        closeDocument()
    }
}

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private class CurrentPdf(private val renderer: PdfRenderer) : PdfSource<PdfRenderer.Page>() {
    // RenderParams is part of Android 15 itself, whatever the extension
    @SuppressLint("NewApi")
    private val params = displayParams()

    override val pageCount: Int get() = renderer.pageCount
    override fun open(page: Int): PdfRenderer.Page = renderer.openPage(page)
    override fun sizeOf(page: PdfRenderer.Page) = PageSize(page.width, page.height)
    override fun render(page: PdfRenderer.Page, bitmap: Bitmap, matrix: Matrix) = page.render(bitmap, null, matrix, params)

    // Part of Android 15 itself, as above
    @SuppressLint("NewApi")
    override fun select(page: PdfRenderer.Page, from: Int, until: Int): Selected? = page.selectContent(SelectionBoundary(from), SelectionBoundary(until))?.toSelected()

    // Part of Android 15 itself, as above
    @SuppressLint("NewApi")
    override fun search(page: PdfRenderer.Page, text: String): List<Found> = page.searchText(text).map { it.toFound() }
    override fun closeDocument() = renderer.close()

    // Part of Android 15 itself, as above
    @SuppressLint("NewApi")
    override fun writeWithoutPassword(target: ParcelFileDescriptor) = renderer.write(target, true)
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private class PreVPdf(private val renderer: PdfRendererPreV) : PdfSource<PdfRendererPreV.Page>() {
    private val params = displayParams()

    override val pageCount: Int get() = renderer.pageCount
    override fun open(page: Int): PdfRendererPreV.Page = renderer.openPage(page)
    override fun sizeOf(page: PdfRendererPreV.Page) = PageSize(page.width, page.height)
    override fun render(page: PdfRendererPreV.Page, bitmap: Bitmap, matrix: Matrix) = page.render(bitmap, null, matrix, params)
    override fun select(page: PdfRendererPreV.Page, from: Int, until: Int): Selected? = page.selectContent(SelectionBoundary(from), SelectionBoundary(until))?.toSelected()
    override fun search(page: PdfRendererPreV.Page, text: String): List<Found> = page.searchText(text).map { it.toFound() }
    override fun closeDocument() = renderer.close()
    override fun writeWithoutPassword(target: ParcelFileDescriptor) = renderer.write(target, true)
}

private class OldPdf(private val renderer: PdfRenderer) : PdfSource<PdfRenderer.Page>() {
    override val pageCount: Int get() = renderer.pageCount
    override fun open(page: Int): PdfRenderer.Page = renderer.openPage(page)
    override fun sizeOf(page: PdfRenderer.Page) = PageSize(page.width, page.height)
    override fun render(page: PdfRenderer.Page, bitmap: Bitmap, matrix: Matrix) = page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    override fun closeDocument() = renderer.close()
    override val givesText: Boolean get() = false

    // It opens no file with a password either
    override fun writeWithoutPassword(target: ParcelFileDescriptor) = target.use { throw UnsupportedOperationException("No passwords on this phone") }
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private fun PageSelection.toSelected() = Selected(
    selectedTextContents.joinToString("") { it.text },
    selectedTextContents.flatMap { it.bounds }.map { it.toBox() },
)

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private fun PageMatchBounds.toFound() = Found(textStartIndex, bounds.map { it.toBox() })

private fun RectF.toBox() = Box(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt())

/** What the file holds is drawn as part of the page: annotations of every kind the system knows, and form fields with what is filled in. */
@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private fun displayParams(): RenderParams {
    val builder = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
    var annotations = RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS
    if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 18) annotations = annotations or RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS
    builder.setRenderFlags(annotations)
    if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 19) builder.setRenderFormContentMode(RenderParams.RENDER_FORM_CONTENT_ENABLED)
    return builder.build()
}
