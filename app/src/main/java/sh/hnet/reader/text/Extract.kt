package sh.hnet.reader.text

/** A match with the words around it, as the list of results shows it: the match is what lies between [start] and [end] of [text]. */
class Extract(val text: String, val start: Int, val end: Int) {
    companion object {
        /** So many characters of the page are asked for before the match, and half as many are kept of Chinese and Japanese, twice as wide: it always begins within two lines of the list. */
        const val BEFORE = 40

        /** And so many after the length of what is searched for. */
        const val AFTER = 160

        /**
         * @param before The page's text up to the match, as the system gives it; [cutBefore]: there is more of it
         * @param after The text from the match on, [cutAfter]: this one goes on too
         * @param end Where the match ends in [after]
         */
        fun of(before: String, cutBefore: Boolean, after: String, cutAfter: Boolean, query: String, end: Int = matchEnd(after, query)): Extract {
            val near = nearest(before)
            val isCut = cutBefore || near.length < before.length
            val whole = if (isCut) near.indexOfFirst { it.isWhitespace() }.let { if (it in 0 until near.lastIndex) near.substring(it + 1) else near } else near
            val lead = (if (isCut) "…" else "") + tidy(whole, null, after.firstOrNull()).trimStart()
            val match = tidy(after.substring(0, end), null, after.getOrNull(end))
            val rest = after.substring(end)
            val kept = if (cutAfter) rest.indexOfLast { it.isWhitespace() }.let { if (it > 0) rest.substring(0, it) else rest } else rest
            val tail = tidy(kept, after.getOrNull(end - 1), null).trimEnd() + if (cutAfter) "…" else ""
            return Extract(lead + match + tail, lead.length, lead.length + match.length)
        }

        /** The end of [before] that takes no more room than [BEFORE] letters. */
        private fun nearest(before: String): String {
            var at = before.length
            var room = BEFORE
            while (at > 0) {
                val sign = before.codePointBefore(at)
                room -= if (isWithoutSpaces(sign)) 2 else 1
                if (room < 0) break
                at -= Character.charCount(sign)
            }
            return before.substring(at)
        }

        /** Where the match of [query] ends that [text] begins with: the page may have more spaces than were typed, and a hyphen where a word is broken. */
        internal fun matchEnd(text: String, query: String): Int {
            var at = 0
            var asked = 0
            while (asked < query.length && at < text.length) {
                val broken = brokenAt(text, at)
                when {
                    query[asked].isWhitespace() -> {
                        while (at < text.length && text[at].isWhitespace()) at++
                        asked++
                    }
                    broken > 0 && query[asked] != '-' -> at += broken
                    else -> {
                        at += maxOf(broken, 1)
                        asked++
                    }
                }
            }
            return at
        }

        /** How many characters the hyphen of a word broken at a line's end takes at [at], 0 when there is none. */
        private fun brokenAt(text: String, at: Int): Int {
            if (text[at] != '-') return 0
            var end = at + 1
            while (end < text.length && (text[end] == '\r' || text[end] == '\n')) end++
            return if (end > at + 1) end - at else 0
        }

        private fun Char.isBlank() = isWhitespace() || isISOControl()

        /** In one line, with broken words put together. [previous] and [next]: what stands around the text. */
        private fun tidy(text: String, previous: Char?, next: Char?): String = buildString {
            var at = 0
            while (at < text.length) {
                val broken = brokenAt(text, at)
                if (broken > 0) {
                    // Before a capital letter or a digit the hyphen is the word's own
                    if ((text.getOrNull(at + broken) ?: next)?.isLowerCase() != true) append('-')
                    at += broken
                    continue
                }
                val sign = text[at++]
                if (!sign.isBlank()) {
                    append(sign)
                    continue
                }
                var isLineEnd = sign == '\n' || sign == '\r'
                while (at < text.length && text[at].isBlank()) if (text[at++] in "\r\n") isLineEnd = true
                // A line's end within a script without spaces is no space
                val before = lastOrNull() ?: previous
                val after = text.getOrNull(at) ?: next
                if (!isLineEnd || before == null || after == null || !areTogether(before.code, after.code)) append(' ')
            }
        }
    }
}

/** The match of [query] from the index [start] of a page up to [end], if that is known, with what stands around it. [text]: the page's text from one index to another, with nothing beyond its end. */
fun extract(start: Int, end: Int?, query: SearchQuery, text: (from: Int, until: Int) -> String): Extract {
    val from = (start - Extract.BEFORE).coerceAtLeast(0)
    val length = query.text.length + Extract.AFTER
    val before = if (start > 0) text(from, start) else ""
    val after = text(start, start + length)
    val cutAfter = after.length >= length
    if (end == null) return Extract.of(before, cutBefore = from > 0, after, cutAfter, query.text)
    return Extract.of(before, cutBefore = from > 0, after, cutAfter, query.text, after.offsetByCodePoints(0, (end - start).coerceIn(0, after.codePointCount(0, after.length))))
}
