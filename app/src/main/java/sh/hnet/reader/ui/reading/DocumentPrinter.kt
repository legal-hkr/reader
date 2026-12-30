package sh.hnet.reader.ui.reading

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.FileOutputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.document.DocumentFile
import sh.hnet.reader.document.DocumentFormat
import sh.hnet.reader.document.FileAccess
import sh.hnet.reader.document.printDjvu

/**
 * Hands the document over to the system's print page, which takes nothing but a PDF. One is given as it is, only without its [password]: that page can't open a protected file. Of a DjVu the pages asked for are put into a PDF as they are written, so nothing of it stays on the phone (LOGIKA §5j, V12).
 *
 * Owns [file], a copy of the open one, until that page is closed.
 */
class DocumentPrinter(private val files: FileAccess, private val file: DocumentFile, private val format: DocumentFormat, private val password: String?, val name: String, private val pageCount: Int, private val scope: CoroutineScope) : PrintDocumentAdapter() {
    /** Whether the pages are asked for only for the screen. */
    private var isDraft = false

    /** What [isDraft] was for the pages the system has; null while it has none, nor any it could still use: a write that doesn't come to its end leaves a broken file. */
    private var written: Boolean? = null

    private val djvu by lazy { printDjvu(file) }

    override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?, cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
        if (cancellationSignal?.isCanceled == true) return callback.onLayoutCancelled()
        isDraft = format == DocumentFormat.DJVU && extras?.getBoolean(EXTRA_PRINT_PREVIEW) == true
        val info = PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pageCount).build()
        // The paper chosen changes nothing in the pages, so they aren't written again for it
        callback.onLayoutFinished(info, written != isDraft)
    }

    override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal?, callback: WriteResultCallback) {
        val draft = isDraft
        written = null
        val writing = scope.launch(Dispatchers.Main.immediate) {
            try {
                val given = withContext(Dispatchers.IO) { FileOutputStream(destination.fileDescriptor).use { write(pages, draft, it) } }
                written = draft
                callback.onWriteFinished(given)
            } catch (_: CancellationException) {
                callback.onWriteCancelled()
            } catch (e: Exception) {
                // The system's page says it and offers another try
                callback.onWriteFailed(e.localizedMessage)
            } catch (_: OutOfMemoryError) {
                callback.onWriteFailed(null)
            }
        }
        cancellationSignal?.setOnCancelListener { writing.cancel() }
    }

    /** @return The pages written, at least those [asked] for */
    private suspend fun write(asked: Array<out PageRange>, draft: Boolean, output: OutputStream): Array<out PageRange> {
        if (format == DocumentFormat.DJVU) {
            val pages = asked.flatMap { it.start..minOf(it.end, pageCount - 1) }.distinct().sorted()
            val context = currentCoroutineContext()
            output.buffered().also { djvu.write(pages, it, draft) { context.ensureActive() } }.flush()
            return asked
        }
        if (password == null) file.writeTo(output) {} else files.withoutPassword(file, password).use { it.writeTo(output) {} }
        return arrayOf(PageRange.ALL_PAGES)
    }

    override fun onFinish() = file.close()
}
