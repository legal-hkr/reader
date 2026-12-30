package sh.hnet.reader.djvu

/** Why a DjVu file can't be opened. */
enum class DjvuProblem {
    DAMAGED,

    /** Its pages lie in files of their own, and the app is given only the one that lists them. */
    IN_PARTS,
    PROTECTED,
}

/** A DjVu file, or a part of it, that can't be made out. */
class DjvuFormatException(message: String, val problem: DjvuProblem = DjvuProblem.DAMAGED) : Exception(message)
