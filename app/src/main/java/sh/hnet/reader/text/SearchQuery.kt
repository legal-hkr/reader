package sh.hnet.reader.text

import java.text.Normalizer
import java.util.Locale

/** Something found on a page: the index of its first character there, a box for each line it takes, and the index after its last character; the system doesn't say that one. */
class Found(val start: Int, val boxes: List<Box>, val end: Int? = null)

/**
 * What is searched for (LOGIKA §5g). The system leaves out case and diacritics by itself, takes a line's end for a space and finds a word broken there. But to it ł is no l, and an apostrophe on a keyboard is another one than in print: so it is asked for several spellings.
 */
class SearchQuery private constructor(val text: String) {
    private val plain = text.lowercase(Locale.ROOT).replace(CURLY, STRAIGHT)

    /** Every match of this one holds a match of [other]: where that wasn't found there is nothing to look for. */
    fun narrows(other: SearchQuery): Boolean = other.plain in plain

    /** All the places [search] finds on a page, in the order of its text. */
    fun find(search: (String) -> List<Found>): List<Found> {
        // Who writes ł anywhere means every l
        if (text.any(::isStroked) || text.count(::isPlainL) <= MOST_STROKES) return merged(spellings(text).flatMap(search))
        // A phrase has too many spellings to ask for all of them: of each word only those that are on the page count
        var phrases = listOf("")
        for (word in text.split(' ')) {
            val spellings = spellings(word).let { all -> if (all.size == 1) all else all.filter { search(it).isNotEmpty() } }
            phrases = phrases.flatMap { begun -> spellings.map { if (begun.isEmpty()) it else "$begun $it" } }.take(MOST_PHRASES)
        }
        return merged(phrases.flatMap(search))
    }

    /** In the order of the page; of two matches that share letters the first one stays. */
    private fun merged(found: List<Found>): List<Found> {
        val kept = ArrayList<Found>()
        for (one in found.sortedBy { it.start }) if (kept.isEmpty() || one.start >= (kept.last().end ?: (kept.last().start + text.length))) kept += one
        return kept
    }

    companion object {
        private const val STRAIGHT = '\''
        private const val CURLY = '’'

        /** Up to so many l's a text is searched for in all its spellings at once: each more doubles the work. */
        private const val MOST_STROKES = 3

        /** With more l's than this in a single word only all of them or none are taken for ł. */
        private const val MOST_IN_WORD = 5
        private const val MOST_PHRASES = 64
        private const val LEAST = 2
        private const val MOST_SELECTED = 100
        private val SPACES = Regex("[\\s\\p{Z}]+")

        /** Null while there is too little to search for: two characters, or one of a script where that is a word. */
        fun of(typed: CharSequence): SearchQuery? {
            val text = Normalizer.normalize(typed.replace(SPACES, " ").trim(), Normalizer.Form.NFC)
            return if (text.codePointCount(0, text.length) >= LEAST || text.isNotEmpty() && Character.isIdeographic(text.codePointAt(0))) SearchQuery(text) else null
        }

        /** As much of a selected [text] as goes into the search field. */
        fun shortened(text: String): String = text.replace(SPACES, " ").trim().take(MOST_SELECTED).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

        private fun isStroked(sign: Char): Boolean = sign == 'ł' || sign == 'Ł'

        private fun isPlainL(sign: Char): Boolean = sign == 'l' || sign == 'L'

        /** How [text] may be written on a page, first as it is. */
        internal fun spellings(text: String): List<String> = strokes(text).flatMap { if (STRAIGHT in it || CURLY in it) listOf(it.replace(CURLY, STRAIGHT), it.replace(STRAIGHT, CURLY)) else listOf(it) }

        private fun strokes(text: String): List<String> {
            if (text.any(::isStroked)) return listOf(text)
            val places = text.indices.filter { isPlainL(text[it]) }
            fun stroked(which: List<Int>) = StringBuilder(text).also { for (place in which) it[place] = 'ł' }.toString()
            if (places.size > MOST_IN_WORD) return listOf(text, stroked(places))
            return (0 until (1 shl places.size)).map { bits -> stroked(places.filterIndexed { at, _ -> bits shr at and 1 == 1 }) }
        }
    }
}
