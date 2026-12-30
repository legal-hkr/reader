package sh.hnet.reader.djvu

import sh.hnet.reader.structure.ByteArraySource

/** A part of a DjVu file, as long as an even number of bytes. */
internal fun chunk(name: String, content: ByteArray) = name.toByteArray() + byteArrayOf(0, (content.size shr 16).toByte(), (content.size shr 8).toByte(), content.size.toByte()) + content + ByteArray(content.size % 2)

/** A page of 100 × 60 pixels at 100 dpi with [chunks] on it. */
internal fun page(vararg chunks: ByteArray): DjvuFile = DjvuFile.read(ByteArraySource("AT&T".toByteArray() + chunk("FORM", chunks.fold("DJVU".toByteArray() + chunk("INFO", byteArrayOf(0, 100, 0, 60, 24, 0, 100, 0, 22, 1)), ByteArray::plus))))
