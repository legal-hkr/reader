package sh.hnet.reader.document

import java.io.FileNotFoundException
import sh.hnet.reader.djvu.DjvuFile
import sh.hnet.reader.djvu.DjvuFormatException
import sh.hnet.reader.djvu.DjvuProblem
import sh.hnet.reader.structure.ByteSource
import sh.hnet.reader.structure.PdfStructure

/** Why a file can't be opened, as far as the reader can do something with it (SPEC §6.7). */
enum class OpenProblem {
    DAMAGED,
    EMPTY,
    NOT_SUPPORTED,
    PROTECTION_UNKNOWN,

    /** A DjVu encrypted for one program only. */
    PROTECTED_DJVU,

    /** A DjVu that is only the list of its pages, each of them a file of its own. */
    IN_PARTS,
    PASSWORD_UNSUPPORTED,
    ACCESS_ENDED,
    GONE,

    /** Only the details say what. */
    OTHER;

    companion object {
        /** The app that has the file didn't give it. */
        fun ofAccess(error: Exception): OpenProblem = when (error) {
            is SecurityException -> ACCESS_ENDED
            is FileNotFoundException -> GONE
            else -> OTHER
        }

        /** What is in the file couldn't be opened. The system says the same for all of these, so the file itself is asked. */
        fun ofContent(file: ByteSource): OpenProblem = when {
            file.size == 0L -> EMPTY
            DocumentFormat.of(file) == DocumentFormat.DJVU -> ofDjvu(file)
            !PdfStructure.isPdf(file) -> NOT_SUPPORTED
            PdfStructure.read(file)?.protection == PdfStructure.Protection.UNKNOWN -> PROTECTION_UNKNOWN
            else -> DAMAGED
        }

        private fun ofDjvu(file: ByteSource): OpenProblem = try {
            DjvuFile.read(file)
            // It can be read, so what went wrong was something else
            OTHER
        } catch (e: DjvuFormatException) {
            when (e.problem) {
                DjvuProblem.DAMAGED -> DAMAGED
                DjvuProblem.IN_PARTS -> IN_PARTS
                DjvuProblem.PROTECTED -> PROTECTED_DJVU
            }
        }
    }
}
