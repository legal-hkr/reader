package sh.hnet.reader.text

import java.text.Normalizer

/** A page's characters as a search compares them, where the app searches by itself: without case and accents, with one space for any number of them and for a line's end. */
class FoldedText(signs: IntArray) {
    /** What is compared, and the index of the character each sign of it comes from. */
    private class Folded(val signs: IntArray, val places: IntArray)

    private val page = fold(signs)

    /** The indexes of the characters each match of [text] takes, one match after another. */
    fun find(text: String): List<IntRange> {
        val wanted = fold(text.codePoints().toArray()).signs.let { if (it.lastOrNull() == SPACE) it.copyOf(it.size - 1) else it }
        val found = ArrayList<IntRange>()
        var at = 0
        while (at < page.signs.size && wanted.isNotEmpty()) {
            val end = match(wanted, at)
            if (end == null) at++ else {
                found += page.places[at]..page.places[end - 1]
                at = end
            }
        }
        return found
    }

    /** Where [wanted] ends if it begins at [from]. */
    private fun match(wanted: IntArray, from: Int): Int? {
        var at = from
        for ((number, sign) in wanted.withIndex()) {
            // The hyphen of a broken word may be looked for, but needn't be
            if (number > 0 && sign != '-'.code && page.signs.getOrNull(at) == BROKEN) at++
            val here = page.signs.getOrNull(at) ?: return null
            if (here != sign && (here != BROKEN || sign != '-'.code)) return null
            at++
        }
        return at
    }

    private companion object {
        const val SPACE = ' '.code

        fun fold(signs: IntArray): Folded {
            val folded = ArrayList<Int>(signs.size)
            val places = ArrayList<Int>(signs.size)
            for ((at, sign) in signs.withIndex()) for (part in fold(sign)) {
                val last = folded.lastOrNull()
                if (part == SPACE && (last == null || last == SPACE || last == BROKEN || isWithin(signs, at))) continue
                folded += part
                places += at
            }
            return Folded(folded.toIntArray(), places.toIntArray())
        }

        /** Whether the line ends at [at] within a text written without spaces. */
        fun isWithin(signs: IntArray, at: Int): Boolean = signs[at] == '\n'.code && at > 0 && at < signs.lastIndex && isWithoutSpaces(signs[at - 1]) && isWithoutSpaces(signs[at + 1])

        fun fold(sign: Int): List<Int> {
            if (sign == BROKEN) return listOf(sign)
            if (Character.isWhitespace(sign) || Character.isSpaceChar(sign)) return listOf(SPACE)
            if (sign < 0x80) return listOf(Character.toLowerCase(sign))
            // An accent that stands alone comes apart into a space and the accent
            return Normalizer.normalize(String(Character.toChars(sign)), Normalizer.Form.NFKD).codePoints().toArray()
                .filter { part -> Character.getType(part).let { it != Character.NON_SPACING_MARK.toInt() && it != Character.FORMAT.toInt() } }
                // By way of the capital: some letters have two small forms
                .map { Character.toLowerCase(Character.toUpperCase(it)) }
        }
    }
}
