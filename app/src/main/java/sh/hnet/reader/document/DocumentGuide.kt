package sh.hnet.reader.document

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.annotations.AnnotationKey
import sh.hnet.reader.annotations.ownAnnotations
import sh.hnet.reader.djvu.DjvuFile
import sh.hnet.reader.djvu.DjvuFormatException
import sh.hnet.reader.djvu.DjvuGuide
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.structure.AnnotatedPage
import sh.hnet.reader.structure.DocumentInfo
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfStructure

/** What the app reads from an open document's file by itself (SPEC §7.3): what the document says about itself, its table of contents, its links. Beside the drawing, so that it neither waits for it nor holds it up. What can't be read is simply missing. */
interface DocumentGuide {
    suspend fun mayPrint(): Boolean

    suspend fun info(): DocumentInfo

    suspend fun contents(): Contents

    suspend fun links(page: Int): List<PageLink>

    /** Where on a page pictures lie; one that covers all of it is a scan. */
    suspend fun pictures(page: Int): List<PageBox>

    // Annotations: of a format that has none, as far as the app is concerned, nothing

    /** A page with its annotations, also those of other programs; null when the file can't be made out. */
    suspend fun annotated(page: Int): AnnotatedPage? = null

    /** The annotations this app has put into the file. */
    suspend fun ownAnnotations(): Set<AnnotationKey> = emptySet()

    /** Whether annotations can be written into the file: not into one whose tables don't say where everything is, nor into one protected in a way the app doesn't know. */
    suspend fun canBeWritten(): Boolean = false

    /** Whether anybody has signed it electronically. */
    suspend fun isSigned(): Boolean = false

    fun close()
}

/**
 * That of a PDF, on a thread at a time of its own.
 *
 * @param file This one's own, closed with it
 * @param scope Outlives the screen: closing waits for what is being read
 */
class PdfDocumentGuide(private val file: DocumentFile, password: String?, private val scope: CoroutineScope) : DocumentGuide {
    private val reading = Dispatchers.IO.limitedParallelism(1)
    private val structure by lazy(LazyThreadSafetyMode.NONE) { PdfStructure.read(file, password) }
    private val guide by lazy(LazyThreadSafetyMode.NONE) { structure?.let(::PdfGuide) }

    /** A file our own reader can't make out forbids nothing. */
    override suspend fun mayPrint(): Boolean = withContext(reading) { structure?.mayPrint ?: true }

    override suspend fun info(): DocumentInfo = withContext(reading) { structure?.info() ?: DocumentInfo() }

    override suspend fun contents(): Contents = withContext(reading) { guide?.contents() ?: Contents.NONE }

    override suspend fun links(page: Int): List<PageLink> = withContext(reading) { guide?.links(page).orEmpty() }

    override suspend fun pictures(page: Int): List<PageBox> = withContext(reading) { guide?.pictures(page).orEmpty() }

    override suspend fun annotated(page: Int): AnnotatedPage? = withContext(reading) { guide?.annotated(page) }

    override suspend fun ownAnnotations(): Set<AnnotationKey> = withContext(reading) {
        try {
            structure?.let(::ownAnnotations).orEmpty()
        } catch (_: IOException) {
            emptySet()
        } catch (_: PdfFormatException) {
            emptySet()
        }
    }

    override suspend fun canBeWritten(): Boolean = withContext(reading) { structure?.isSound == true }

    override suspend fun isSigned(): Boolean = withContext(reading) { guide?.isSigned() == true }

    override fun close() {
        scope.launch(reading) { file.close() }
    }
}

/** That of a DjVu, on a thread at a time of its own; it can't be printed yet (stage 7d). [file] is this one's own, closed with it; [scope] outlives the screen: closing waits for what is being read. */
class DjvuDocumentGuide(private val file: DocumentFile, private val scope: CoroutineScope) : DocumentGuide {
    private val reading = Dispatchers.IO.limitedParallelism(1)
    private val guide by lazy(LazyThreadSafetyMode.NONE) { DjvuGuide(DjvuFile.read(file)) }

    /** Null for what can't be read. */
    private suspend fun <T> read(block: DjvuGuide.() -> T): T? = withContext(reading) {
        try {
            guide.block()
        } catch (_: DjvuFormatException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    override suspend fun mayPrint(): Boolean = false

    override suspend fun info(): DocumentInfo = read { info() } ?: DocumentInfo()

    override suspend fun contents(): Contents = read { contents() } ?: Contents.NONE

    override suspend fun links(page: Int): List<PageLink> = read { links(page) }.orEmpty()

    /** Every page is judged as a scan (LOGIKA §5j, V8). */
    override suspend fun pictures(page: Int): List<PageBox> = SCAN

    override fun close() {
        scope.launch(reading) { file.close() }
    }

    companion object {
        val SCAN = listOf(PageBox(0.0, 0.0, 1.0, 1.0))
    }
}
