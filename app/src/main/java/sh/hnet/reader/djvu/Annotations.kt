package sh.hnet.reader.djvu

import java.io.ByteArrayOutputStream

/** The notation of a page's annotations (specification, 8.3.4): lists in parentheses, in them words, numbers, texts in quotation marks and other lists. */
internal sealed interface Annotation {
    class Text(val text: String) : Annotation

    /** A word or a number. */
    class Name(val name: String) : Annotation

    class Listed(val items: List<Annotation>) : Annotation {
        val name: String? get() = (items.firstOrNull() as? Name)?.name
    }

    companion object {
        private const val MOST = 200_000
        private const val DEEPEST = 64
        private const val ESCAPED = "abtnvfr\"\\01234567"

        /** The lists in [bytes], as many as can be read. */
        fun read(bytes: ByteArray): List<Listed> {
            // Two rules for what a backslash means: when it makes no sense by the newer one, the older one counts
            val isNew = !hasUnknownEscape(bytes)
            val open = ArrayDeque(listOf(ArrayList<Annotation>()))
            var at = 0
            var left = MOST
            while (at < bytes.size && left-- > 0) {
                when (val sign = bytes[at].toInt().toChar()) {
                    '(' -> {
                        if (open.size > DEEPEST) break
                        open += ArrayList<Annotation>()
                        at++
                    }
                    ')' -> {
                        if (open.size > 1) open.removeLast().let { open.last() += Listed(it) }
                        at++
                    }
                    '"' -> {
                        val text = ByteArrayOutputStream()
                        at = readText(bytes, at + 1, text, isNew)
                        open.last() += Text(text.toByteArray().decodeToString())
                    }
                    else -> if (isBlank(sign)) at++ else {
                        val from = at
                        while (at < bytes.size && bytes[at].toInt().toChar().let { !isBlank(it) && it !in "()\"" }) at++
                        open.last() += Name(String(bytes, from, at - from))
                    }
                }
            }
            return open.first().filterIsInstance<Listed>()
        }

        private fun isBlank(sign: Char) = sign.code in 0..' '.code

        /** Puts the bytes of the text that begins at [from] into [text]; returns where what follows it begins. */
        private fun readText(bytes: ByteArray, from: Int, text: ByteArrayOutputStream, isNew: Boolean): Int {
            var at = from
            while (at < bytes.size) {
                val sign = bytes[at++].toInt()
                if (sign == '"'.code) return at
                val next = bytes.getOrNull(at)?.toInt()?.toChar()
                if (sign != '\\'.code || next == null || !isNew && next != '"') {
                    text.write(sign)
                } else if (next in '0'..'7') {
                    var value = 0
                    val end = minOf(at + 3, bytes.size)
                    while (at < end && bytes[at] in '0'.code..'7'.code) value = value * 8 + bytes[at++] - '0'.code
                    text.write(value)
                } else {
                    at++
                    text.write(
                        when (next) {
                            'a' -> 7
                            'b' -> 8
                            't' -> 9
                            'n' -> 10
                            'v' -> 11
                            'f' -> 12
                            'r' -> 13
                            else -> next.code
                        }
                    )
                }
            }
            return at
        }

        private fun hasUnknownEscape(bytes: ByteArray): Boolean {
            var isText = false
            var at = 0
            while (at < bytes.size) {
                val sign = bytes[at++].toInt()
                if (sign == '"'.code) isText = !isText
                else if (isText && sign == '\\'.code && at < bytes.size && bytes[at++].toInt().toChar() !in ESCAPED) return true
            }
            return false
        }
    }
}
