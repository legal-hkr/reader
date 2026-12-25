package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream

/** The older ways of packing a stream, besides the usual one. What is damaged ends where the damage is. */
internal object PdfFilters {
    /** Five characters for four bytes, up to "~>". */
    fun ascii85(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size * 4 / 5)
        var value = 0L
        var count = 0
        for (byte in bytes) {
            val code = byte.toInt() and 0xFF
            when {
                PdfParser.isSpace(code) -> continue
                code == 'z'.code && count == 0 -> repeat(4) { out.write(0) }
                code in '!'.code..'u'.code -> {
                    value = value * 85 + (code - '!'.code)
                    if (++count == 5) {
                        for (shift in 24 downTo 0 step 8) out.write((value shr shift).toInt())
                        value = 0
                        count = 0
                    }
                }
                else -> break
            }
        }
        // The last group may be short: one character more than it has bytes
        if (count > 1) {
            repeat(5 - count) { value = value * 85 + 84 }
            for (i in 0 until count - 1) out.write((value shr (24 - 8 * i)).toInt())
        }
        return out.toByteArray()
    }

    /** Two digits for a byte, up to ">". */
    fun hexadecimal(bytes: ByteArray): ByteArray {
        val digits = bytes.takeWhile { it != '>'.code.toByte() }.map { Character.digit(it.toInt(), 16) }.filter { it >= 0 }
        return ByteArray((digits.size + 1) / 2) { (digits[2 * it] * 16 + digits.getOrElse(2 * it + 1) { 0 }).toByte() }
    }

    /** @param early Whether codes get longer one code sooner than they have to, as nearly all files have it */
    fun lzw(bytes: ByteArray, early: Boolean, most: Long): ByteArray {
        val out = ByteArrayOutputStream(bytes.size * 2)
        // Each entry is an earlier one and a byte more
        val before = IntArray(LZW_CODES)
        val last = ByteArray(LZW_CODES) { it.toByte() }
        val lengths = IntArray(LZW_CODES) { 1 }
        val turned = ByteArray(LZW_CODES)
        var next = LZW_FIRST
        var width = 9
        var previous = -1
        var bits = 0
        var held = 0

        fun first(code: Int): Byte {
            var at = code
            while (lengths[at] > 1) at = before[at]
            return last[at]
        }
        for (byte in bytes) {
            held = held shl 8 or (byte.toInt() and 0xFF)
            bits += 8
            if (bits < width) continue
            bits -= width
            val code = held shr bits and (1 shl width) - 1
            held = held and (1 shl bits) - 1
            if (code == LZW_END) break
            if (code == LZW_CLEAR) {
                next = LZW_FIRST
                width = 9
                previous = -1
                continue
            }
            if (code > next || code == next && previous < 0 || previous < 0 && code > 255) break
            if (previous >= 0 && next < LZW_CODES) {
                before[next] = previous
                last[next] = first(if (code == next) previous else code)
                lengths[next] = lengths[previous] + 1
                next++
            } else if (code >= next) {
                break
            }
            val length = lengths[code]
            var at = code
            for (i in length - 1 downTo 0) {
                turned[i] = last[at]
                at = before[at]
            }
            out.write(turned, 0, length)
            if (out.size() > most) throw PdfFormatException("A stream too long")
            previous = code
            if (next + (if (early) 1 else 0) >= 1 shl width && width < 12) width++
        }
        return out.toByteArray()
    }

    private const val LZW_CODES = 4096
    private const val LZW_CLEAR = 256
    private const val LZW_END = 257
    private const val LZW_FIRST = 258
}
