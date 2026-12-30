package sh.hnet.reader.djvu

// The numbers of a DjVu file: unsigned, the highest byte first

internal fun ByteArray.unsigned(at: Int): Int = this[at].toInt() and 0xFF

internal fun ByteArray.unsigned16(at: Int): Int = unsigned(at) shl 8 or unsigned(at + 1)

internal fun ByteArray.unsigned32(at: Int): Long = unsigned16(at).toLong() shl 16 or unsigned16(at + 2).toLong()
