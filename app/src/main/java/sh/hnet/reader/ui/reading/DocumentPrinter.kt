package sh.hnet.reader.ui.reading

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.document.DocumentFile
import sh.hnet.reader.document.FileAccess

/** Hands the document over to the system's print page as it is, only without its [password]: that page can't open a protected file. Owns [file], a copy of the open one, until that page is closed. */
class DocumentPrinter(private val files: FileAccess, private val file: DocumentFile, private val password: String?, val name: String, private val pageCount: Int, private val scope: CoroutineScope) : PrintDocumentAdapter() {
    private var told = false

    override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?, cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
        if (cancellationSignal?.isCanceled == true) return callback.onLayoutCancelled()
        val info = PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pageCount).build()
        // The paper chosen changes nothing in the file, so it is written only once
        callback.onLayoutFinished(info, !told)
        told = true
    }

    override fun onWrite(pages: Array<out PageRange>?, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal?, callback: WriteResultCallback) {
        val writing = scope.launch(Dispatchers.Main.immediate) {
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(destination.fileDescriptor).use { output ->
                        if (password == null) file.writeTo(output) {} else files.withoutPassword(file, password).use { it.writeTo(output) {} }
                    }
                }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (_: CancellationException) {
                callback.onWriteCancelled()
            } catch (e: Exception) {
                // The system's page says it and offers another try
                callback.onWriteFailed(e.localizedMessage)
            }
        }
        cancellationSignal?.setOnCancelListener { writing.cancel() }
    }

    override fun onFinish() = file.close()
}
