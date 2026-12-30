package sh.hnet.reader.djvu

import java.io.ByteArrayOutputStream

/** The general packing of a DjVu file (specification, appendix 4): the directory, the contents, texts and palettes. */
internal object Bzz {
    private const val MOST_IN_BLOCK = 4 shl 20
    private const val CONTEXTS = 260

    /** @param most The most bytes it may unpack to; more throws a [DjvuFormatException] */
    fun unpack(data: ByteArray, from: Int = 0, most: Int = 16 shl 20): ByteArray {
        val coder = ZpDecoder(data, from)
        val contexts = ByteArray(CONTEXTS)
        val out = ByteArrayOutputStream()
        while (true) {
            val size = coder.bits(24)
            if (size == 0) return out.toByteArray()
            if (size > MOST_IN_BLOCK || out.size() + size - 1 > most) throw DjvuFormatException("Too much is packed")
            val block = ByteArray(size)
            val marker = readBlock(coder, contexts, block)
            out.write(sortBack(block, marker), 0, size - 1)
        }
    }

    private fun ZpDecoder.bits(count: Int): Int {
        var value = 0
        repeat(count) { value = value shl 1 or decode() }
        return value
    }

    /** Fills [block] with the sorted bytes; returns where among them the end of the text stands. */
    private fun readBlock(coder: ZpDecoder, contexts: ByteArray, block: ByteArray): Int {
        // How fast the past is forgotten
        val speed = if (coder.decode() == 0) 0 else if (coder.decode() == 0) 1 else 2
        // The bytes, the lately frequent ones first
        val order = ByteArray(256) { it.toByte() }
        val frequencies = IntArray(4)
        var added = 4
        var rank = 3
        var marker = -1
        for (i in block.indices) {
            rank = coder.rank(contexts, minOf(rank, 2))
            if (rank == 256) {
                marker = i
                continue
            }
            val byte = order[rank]
            block[i] = byte
            added += added shr speed
            if (added > 0x10000000) {
                added = added shr 24
                for (j in frequencies.indices) frequencies[j] = frequencies[j] shr 24
            }
            val frequency = added + if (rank < 4) frequencies[rank] else 0
            var k = rank
            if (k > 3) {
                order.copyInto(order, 4, 3, k)
                k = 3
            }
            while (k > 0 && frequency >= frequencies[k - 1]) {
                order[k] = order[k - 1]
                frequencies[k] = frequencies[k - 1]
                k--
            }
            order[k] = byte
            frequencies[k] = frequency
        }
        if (marker < 1) throw DjvuFormatException("A packed block without its end")
        return marker
    }

    /** Where the next byte stands in the order; 256 is the end of the text. */
    private fun ZpDecoder.rank(contexts: ByteArray, last: Int): Int {
        if (decode(contexts, last) != 0) return 0
        if (decode(contexts, 3 + last) != 0) return 1
        var context = 6
        for (bits in 1..7) {
            if (decode(contexts, context) != 0) {
                var value = 1
                repeat(bits) { value = value shl 1 or decode(contexts, context + value) }
                return value
            }
            context += 1 shl bits
        }
        return 256
    }

    /** The Burrows-Wheeler transform backwards: one byte more than the text has, at its end. */
    private fun sortBack(sorted: ByteArray, marker: Int): ByteArray {
        val counts = IntArray(256)
        val ranks = IntArray(sorted.size) { if (it == marker) 0 else counts[sorted[it].toInt() and 0xFF]++ }
        var first = 1
        for (i in counts.indices) {
            val count = counts[i]
            counts[i] = first
            first += count
        }
        val text = ByteArray(sorted.size)
        var at = 0
        for (i in sorted.size - 2 downTo 0) {
            val byte = sorted[at]
            text[i] = byte
            at = counts[byte.toInt() and 0xFF] + ranks[at]
        }
        if (at != marker) throw DjvuFormatException("A packed block doesn't fit together")
        return text
    }
}
