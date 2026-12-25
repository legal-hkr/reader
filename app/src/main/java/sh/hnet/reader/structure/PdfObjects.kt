package sh.hnet.reader.structure

/** An object of a PDF file, as far as the app reads them. */
sealed interface PdfObject

data object PdfNull : PdfObject

data class PdfBoolean(val value: Boolean) : PdfObject

data class PdfNumber(val value: Double) : PdfObject

data class PdfName(val value: String) : PdfObject

/** A string's bytes, decrypted when the file is encrypted. */
class PdfString(val bytes: ByteArray) : PdfObject

class PdfArray(val items: List<PdfObject>) : PdfObject

class PdfDictionary(val entries: Map<String, PdfObject>) : PdfObject {
    operator fun get(key: String): PdfObject? = entries[key]
}

/** [number] and [generation] of an object kept elsewhere in the file. */
data class PdfReference(val number: Int, val generation: Int) : PdfObject

/** A stream: its dictionary, where its bytes begin and the [generation] of its object, which its protection depends on. */
class PdfStream(val dictionary: PdfDictionary, val start: Long, val generation: Int) : PdfObject

/** The file isn't what the format says. Never reaches the screen: what can't be read is left out. */
class PdfFormatException(message: String) : Exception(message)
