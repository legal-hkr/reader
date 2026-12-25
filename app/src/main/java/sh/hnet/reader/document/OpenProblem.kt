package sh.hnet.reader.document

import java.io.FileNotFoundException
import sh.hnet.reader.structure.ByteSource
import sh.hnet.reader.structure.PdfStructure

/** Why a file can't be opened, as far as the reader can do something with it (SPEC §6.7). */
enum class OpenProblem {
    DAMAGED,
    EMPTY,
    NOT_SUPPORTED,
    PROTECTION_UNKNOWN,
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

        /** The system couldn't open what is in the file. It says the same for all of these, so the file itself is asked. */
        fun ofContent(file: ByteSource): OpenProblem = when {
            file.size == 0L -> EMPTY
            !PdfStructure.isPdf(file) -> NOT_SUPPORTED
            PdfStructure.read(file)?.protection == PdfStructure.Protection.UNKNOWN -> PROTECTION_UNKNOWN
            else -> DAMAGED
        }
    }
}
