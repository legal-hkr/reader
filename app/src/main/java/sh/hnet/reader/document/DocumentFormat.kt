package sh.hnet.reader.document

import kotlinx.coroutines.CoroutineScope
import sh.hnet.reader.djvu.DjvuFile
import sh.hnet.reader.structure.ByteSource

/**
 * A kind of document the app opens. Which one a file is, its content says, not its name or the type it was given with (LOGIKA §5j, V6).
 *
 * @param type For copies and for other apps
 * @param extensions Of its files, the usual one first
 */
enum class DocumentFormat(val type: String, val extensions: List<String>) {
    PDF("application/pdf", listOf(".pdf")),
    DJVU("image/vnd.djvu", listOf(".djvu", ".djv"));

    companion object {
        /** The types other apps give such files, for the file picker; the manifest's filters say the same. */
        val TYPES = arrayOf(PDF.type, DJVU.type, "image/x-djvu", "image/x.djvu", "image/djvu")

        /** What isn't a DjVu is left to the system, which says what is wrong with it. */
        fun of(file: ByteSource): DocumentFormat = if (DjvuFile.isDjvu(file)) DJVU else PDF
    }
}

/** This name without its extension, when that is one of [formats]; whatever else follows the last dot belongs to the name. */
fun String.withoutExtension(formats: List<DocumentFormat>): String = dropLast(formats.flatMap { it.extensions }.firstOrNull { endsWith(it, ignoreCase = true) }?.length ?: 0)

/** Opens a document of any format. [file] stays open and the caller's. Throws a [SecurityException] when it has a password and [password] is missing or wrong. */
fun openDocument(file: DocumentFile, password: String? = null): DocumentSource = when (DocumentFormat.of(file)) {
    DocumentFormat.PDF -> openPdf(file, password)
    DocumentFormat.DJVU -> openDjvu(file)
}

/** What the app reads by itself from an open document; [file] is the guide's own, [scope] outlives the screen. */
fun guideTo(format: DocumentFormat, file: DocumentFile, password: String?, scope: CoroutineScope): DocumentGuide = when (format) {
    DocumentFormat.PDF -> PdfDocumentGuide(file, password, scope)
    DocumentFormat.DJVU -> DjvuDocumentGuide(file, scope)
}
