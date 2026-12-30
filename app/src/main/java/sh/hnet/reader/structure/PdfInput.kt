package sh.hnet.reader.structure

import java.io.IOException

/** A file read at any place in it. */
interface ByteSource {
    val size: Long

    /** Fills as much of [buffer] as it can from [at]; returns how much that was, 0 or less at the end. */
    fun read(buffer: ByteArray, at: Long): Int
}

/** The bytes of a file one by one, read in blocks. */
class PdfInput(private val source: ByteSource) {
    val size: Long = source.size

    private val block = ByteArray(1 shl 15)
    private var blockStart = -1L
    private var blockSize = 0

    /** The byte at [at], -1 outside the file. */
    operator fun get(at: Long): Int {
        if (at < 0 || at >= size) return -1
        if (blockStart < 0 || at < blockStart || at >= blockStart + blockSize) {
            // A little before the place too: a parser sometimes steps back
            blockStart = (at - 64).coerceAtLeast(0)
            blockSize = 0
            while (blockStart + blockSize <= at) {
                val piece = if (blockSize == 0) block else ByteArray(block.size - blockSize)
                val count = source.read(piece, blockStart + blockSize)
                if (count <= 0) return -1
                if (piece !== block) piece.copyInto(block, blockSize, 0, count)
                blockSize += count
            }
        }
        return block[(at - blockStart).toInt()].toInt() and 0xFF
    }

    fun bytes(at: Long, count: Int): ByteArray {
        val bytes = ByteArray(count.toLong().coerceIn(0, (size - at).coerceAtLeast(0)).toInt())
        var done = 0
        while (done < bytes.size) {
            val piece = if (done == 0) bytes else ByteArray(bytes.size - done)
            val read = source.read(piece, at + done)
            if (read <= 0) return bytes.copyOf(done)
            if (piece !== bytes) piece.copyInto(bytes, done, 0, read)
            done += read
        }
        return bytes
    }

    /** Where [text] stands first from [from] up to [until], -1 when nowhere. */
    fun find(text: String, from: Long, until: Long = size): Long {
        var at = from.coerceAtLeast(0)
        while (at + text.length <= until.coerceAtMost(size)) {
            if (startsWith(text, at)) return at
            at++
        }
        return -1
    }

    fun findLast(text: String, from: Long, until: Long): Long {
        var at = from
        while (at >= until.coerceAtLeast(0)) {
            if (startsWith(text, at)) return at
            at--
        }
        return -1
    }

    fun startsWith(text: String, at: Long): Boolean = text.indices.all { this[at + it] == text[it].code }
}

/** The first [size] bytes of another source. */
class BeginningSource(private val source: ByteSource, override val size: Long) : ByteSource {
    override fun read(buffer: ByteArray, at: Long): Int = if (at >= size) 0 else source.read(buffer, at).coerceAtMost((size - at).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
}

/** A file that fails when it ends before the size it had: where a missing part would look like a damaged one, and nobody would be told. */
class WholeSource(private val source: ByteSource) : ByteSource {
    override val size: Long = source.size

    override fun read(buffer: ByteArray, at: Long): Int = source.read(buffer, at).also { if (it <= 0 && at < size && buffer.isNotEmpty()) throw IOException("The file ended after $at of $size bytes") }
}

/** A file held in memory: an object stream, a test. */
class ByteArraySource(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(buffer: ByteArray, at: Long): Int {
        if (at >= bytes.size) return 0
        val count = minOf(buffer.size, bytes.size - at.toInt())
        bytes.copyInto(buffer, 0, at.toInt(), at.toInt() + count)
        return count
    }
}
