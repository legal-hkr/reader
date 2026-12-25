package sh.hnet.reader.document

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension

/**
 * A PDF drawn by the system (SPEC §7.1): `PdfRenderer` from Android 15 up, `PdfRendererPreV` on an Android 14 with the newer component, and there without it the old `PdfRenderer`, which only draws. [file] is closed with the source, also when opening fails.
 */
fun openPdf(file: ParcelFileDescriptor): DocumentSource = try {
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> CurrentPdf(PdfRenderer(file))
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> PreVPdf(PdfRendererPreV(file))
        else -> OldPdf(PdfRenderer(file))
    }
} catch (e: Exception) {
    file.close()
    throw e
}

/** Keeps the page used last open: reading a page's content costs as much as drawing it, and a page is drawn in several pieces. */
private abstract class PdfSource<P : AutoCloseable> : DocumentSource {
    private var page: P? = null
    private var index = -1

    protected abstract fun open(page: Int): P
    protected abstract fun sizeOf(page: P): PageSize
    protected abstract fun render(page: P, bitmap: Bitmap, matrix: Matrix)
    protected abstract fun closeDocument()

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
    override fun closeDocument() = renderer.close()
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
private class PreVPdf(private val renderer: PdfRendererPreV) : PdfSource<PdfRendererPreV.Page>() {
    private val params = displayParams()

    override val pageCount: Int get() = renderer.pageCount
    override fun open(page: Int): PdfRendererPreV.Page = renderer.openPage(page)
    override fun sizeOf(page: PdfRendererPreV.Page) = PageSize(page.width, page.height)
    override fun render(page: PdfRendererPreV.Page, bitmap: Bitmap, matrix: Matrix) = page.render(bitmap, null, matrix, params)
    override fun closeDocument() = renderer.close()
}

private class OldPdf(private val renderer: PdfRenderer) : PdfSource<PdfRenderer.Page>() {
    override val pageCount: Int get() = renderer.pageCount
    override fun open(page: Int): PdfRenderer.Page = renderer.openPage(page)
    override fun sizeOf(page: PdfRenderer.Page) = PageSize(page.width, page.height)
    override fun render(page: PdfRenderer.Page, bitmap: Bitmap, matrix: Matrix) = page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    override fun closeDocument() = renderer.close()
}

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
