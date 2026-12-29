package sh.hnet.reader.document

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.annotations.AnnotationKey
import sh.hnet.reader.annotations.ownAnnotations
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.structure.AnnotatedPage
import sh.hnet.reader.structure.DocumentInfo
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfGuide
import sh.hnet.reader.structure.PdfStructure

/**
 * What the app reads from an open document's file by itself (SPEC §7.3): what the document says about itself, its table of contents, its links. On a thread at a time of its own, so that it neither waits for the drawing nor holds it up. What can't be read is simply missing.
 *
 * @param file This one's own, closed with it
 * @param scope Outlives the screen: closing waits for what is being read
 */
class DocumentGuide(private val file: DocumentFile, password: String?, private val scope: CoroutineScope) {
    private val reading = Dispatchers.IO.limitedParallelism(1)
    private val structure by lazy(LazyThreadSafetyMode.NONE) { PdfStructure.read(file, password) }
    private val guide by lazy(LazyThreadSafetyMode.NONE) { structure?.let(::PdfGuide) }

    /** A file our own reader can't make out forbids nothing. */
    suspend fun mayPrint(): Boolean = withContext(reading) { structure?.mayPrint ?: true }

    suspend fun info(): DocumentInfo = withContext(reading) { structure?.info() ?: DocumentInfo() }

    suspend fun contents(): Contents = withContext(reading) { guide?.contents() ?: Contents.NONE }

    suspend fun links(page: Int): List<PageLink> = withContext(reading) { guide?.links(page).orEmpty() }

    suspend fun pictures(page: Int): List<PageBox> = withContext(reading) { guide?.pictures(page).orEmpty() }

    /** A page with its annotations, also those of other programs; null when the file can't be made out. */
    suspend fun annotated(page: Int): AnnotatedPage? = withContext(reading) { guide?.annotated(page) }

    /** The annotations this app has put into the file. */
    suspend fun ownAnnotations(): Set<AnnotationKey> = withContext(reading) {
        try {
            structure?.let(::ownAnnotations).orEmpty()
        } catch (_: IOException) {
            emptySet()
        } catch (_: PdfFormatException) {
            emptySet()
        }
    }

    /** Whether annotations can be written into the file: not into one whose tables don't say where everything is, nor into one protected in a way the app doesn't know. */
    suspend fun canBeWritten(): Boolean = withContext(reading) { structure?.isSound == true }

    /** Whether anybody has signed it electronically. */
    suspend fun isSigned(): Boolean = withContext(reading) { guide?.isSigned() == true }

    fun close() {
        scope.launch(reading) { file.close() }
    }
}
