package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream

/** Reads objects one after another from a place in the file. */
class PdfParser(private val input: PdfInput, var position: Long) {
    fun skipSpace() {
        while (true) {
            val byte = input[position]
            when {
                byte == '%'.code -> while (input[position] != -1 && input[position] != '\n'.code && input[position] != '\r'.code) position++
                byte != -1 && isSpace(byte) -> position++
                else -> return
            }
        }
    }

    /** Takes [word] when it stands here. */
    fun take(word: String): Boolean {
        skipSpace()
        if (!input.startsWith(word, position)) return false
        val after = input[position + word.length]
        if (word.last().isLetter() && after != -1 && !isSpace(after) && !isDelimiter(after)) return false
        position += word.length
        return true
    }

    /** A whole number without a sign, or null, and then the position stays. */
    fun integer(): Long? {
        skipSpace()
        val start = position
        var value = 0L
        while (input[position] in '0'.code..'9'.code && position - start < 18) {
            value = value * 10 + (input[position] - '0'.code)
            position++
        }
        return if (position == start) null else value
    }

    fun value(depth: Int = 0): PdfObject {
        if (depth > MOST_DEPTH) throw PdfFormatException("Nested too deep")
        skipSpace()
        val byte = input[position]
        return when {
            byte == '/'.code -> name()
            byte == '('.code -> text()
            byte == '<'.code -> if (input[position + 1] == '<'.code) dictionary(depth) else hexadecimal()
            byte == '['.code -> array(depth)
            byte in '0'.code..'9'.code -> reference() ?: number()
            byte == '+'.code || byte == '-'.code || byte == '.'.code -> number()
            take("true") -> PdfBoolean(true)
            take("false") -> PdfBoolean(false)
            take("null") -> PdfNull
            else -> throw PdfFormatException("No object at $position")
        }
    }

    /** "12 0 obj" and what follows; [Indirect] says which object it is. */
    fun indirect(): Indirect {
        val number = integer() ?: throw PdfFormatException("No object number at $position")
        val generation = integer() ?: throw PdfFormatException("No generation at $position")
        if (!take("obj")) throw PdfFormatException("No object at $position")
        skipSpace()
        val start = position
        val value = value()
        if (value is PdfDictionary && take("stream")) {
            // The bytes begin after the end of this line
            if (input[position] == '\r'.code) position++
            if (input[position] == '\n'.code) position++
            return Indirect(number.toInt(), generation.toInt(), PdfStream(value, position, generation.toInt()), start)
        }
        return Indirect(number.toInt(), generation.toInt(), value, start)
    }

    /** [start]: where the value itself begins. */
    class Indirect(val number: Int, val generation: Int, val value: PdfObject, val start: Long)

    /** Where a part of the file begins, and where it has ended. */
    class Span(val start: Long, val end: Long)

    /** Where the values of the dictionary that begins here stand, each with its key; the position stays at the dictionary's closing signs. */
    fun entries(): List<Pair<String, Span>> {
        if (!take("<<")) throw PdfFormatException("No dictionary at $position")
        val entries = ArrayList<Pair<String, Span>>()
        while (true) {
            skipSpace()
            if (input[position] == '>'.code) return entries
            if (input[position] != '/'.code) throw PdfFormatException("No key at $position")
            entries += name().value to span()
        }
    }

    /** Where the items of the array that begins here stand. */
    fun items(): List<Span> {
        if (!take("[")) throw PdfFormatException("No array at $position")
        val items = ArrayList<Span>()
        while (!take("]")) items += span()
        return items
    }

    private fun span(): Span {
        skipSpace()
        val start = position
        value()
        return Span(start, position)
    }

    private fun reference(): PdfReference? {
        val start = position
        val number = integer()
        val generation = if (number != null && isSpace(input[position])) integer() else null
        if (generation != null && take("R")) return PdfReference(number!!.toInt(), generation.toInt())
        position = start
        return null
    }

    private fun number(): PdfNumber {
        val text = StringBuilder()
        while (true) {
            val byte = input[position]
            if (byte == -1 || isSpace(byte) || isDelimiter(byte)) break
            if (text.length < 40) text.append(byte.toChar())
            position++
        }
        return PdfNumber(text.toString().toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw PdfFormatException("Not a number at $position"))
    }

    private fun name(): PdfName {
        position++
        val bytes = ByteArrayOutputStream()
        while (true) {
            val byte = input[position]
            if (byte == -1 || isSpace(byte) || isDelimiter(byte)) break
            val high = if (byte == '#'.code) digit(input[position + 1]) else -1
            val low = if (high >= 0) digit(input[position + 2]) else -1
            if (low >= 0) {
                bytes.write(high * 16 + low)
                position += 3
            } else {
                bytes.write(byte)
                position++
            }
        }
        return PdfName(bytes.toString(Charsets.UTF_8.name()))
    }

    private fun text(): PdfString {
        position++
        val bytes = ByteArrayOutputStream()
        var open = 1
        while (true) {
            val byte = input[position++]
            when (byte) {
                -1 -> throw PdfFormatException("A string without an end")
                '('.code -> {
                    open++
                    bytes.write(byte)
                }
                ')'.code -> {
                    if (--open == 0) return PdfString(bytes.toByteArray())
                    bytes.write(byte)
                }
                '\\'.code -> escape(bytes)
                '\r'.code -> {
                    if (input[position] == '\n'.code) position++
                    bytes.write('\n'.code)
                }
                else -> bytes.write(byte)
            }
            if (bytes.size() > MOST_BYTES) throw PdfFormatException("A string too long")
        }
    }

    private fun escape(bytes: ByteArrayOutputStream) {
        when (val byte = input[position++]) {
            -1 -> Unit
            'n'.code -> bytes.write('\n'.code)
            'r'.code -> bytes.write('\r'.code)
            't'.code -> bytes.write('\t'.code)
            'b'.code -> bytes.write(8)
            'f'.code -> bytes.write(12)
            // A line broken in the file only
            '\r'.code -> if (input[position] == '\n'.code) position++
            '\n'.code -> Unit
            in '0'.code..'7'.code -> {
                var value = byte - '0'.code
                repeat(2) {
                    if (input[position] in '0'.code..'7'.code) value = value * 8 + (input[position++] - '0'.code)
                }
                bytes.write(value and 0xFF)
            }
            else -> bytes.write(byte)
        }
    }

    private fun hexadecimal(): PdfString {
        position++
        val bytes = ByteArrayOutputStream()
        var high = -1
        while (true) {
            val byte = input[position++]
            if (byte == -1) throw PdfFormatException("A string without an end")
            if (byte == '>'.code) break
            val digit = digit(byte)
            if (digit < 0) continue
            if (high < 0) {
                high = digit
            } else {
                bytes.write(high * 16 + digit)
                high = -1
            }
            if (bytes.size() > MOST_BYTES) throw PdfFormatException("A string too long")
        }
        if (high >= 0) bytes.write(high * 16)
        return PdfString(bytes.toByteArray())
    }

    private fun array(depth: Int): PdfArray {
        position++
        val items = ArrayList<PdfObject>()
        while (true) {
            skipSpace()
            if (input[position] == ']'.code) {
                position++
                return PdfArray(items)
            }
            items += value(depth + 1)
            if (items.size > MOST_ITEMS) throw PdfFormatException("An array too long")
        }
    }

    private fun dictionary(depth: Int): PdfDictionary {
        position += 2
        val entries = HashMap<String, PdfObject>()
        while (true) {
            skipSpace()
            if (input[position] == '>'.code) {
                position += if (input[position + 1] == '>'.code) 2 else 1
                return PdfDictionary(entries)
            }
            if (input[position] != '/'.code) throw PdfFormatException("No key at $position")
            val key = name().value
            entries[key] = value(depth + 1)
            if (entries.size > MOST_ITEMS) throw PdfFormatException("A dictionary too long")
        }
    }

    companion object {
        private const val MOST_DEPTH = 64
        private const val MOST_ITEMS = 1_000_000
        private const val MOST_BYTES = 1 shl 20

        fun isSpace(byte: Int): Boolean = byte == 32 || byte == 10 || byte == 13 || byte == 9 || byte == 12 || byte == 0

        fun isDelimiter(byte: Int): Boolean = byte >= 0 && byte.toChar() in "()<>[]{}/%"

        private fun digit(byte: Int): Int = if (byte < 0) -1 else Character.digit(byte, 16)
    }
}
