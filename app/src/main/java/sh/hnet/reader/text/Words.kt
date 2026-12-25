package sh.hnet.reader.text

/** A rectangle on a page, in the document's own units, from the page's top left corner. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun union(other: Box) = Box(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))
}

/** A word of a page, or a part of one: where it is, how many letters it has and which line of the text it belongs to. */
data class Word(val box: Box, val letters: Int, val line: Int)

/** What the system says about the text from one index to another: a box for each line of it. Which indexes it took it doesn't say: its answer has only points there. */
class Selected(val text: String, val boxes: List<Box>)

/** Asked of the system in one go: long enough to save calls, short enough for a wrong count to cost little. */
private const val CHUNK = 64

/** A page with more words than this (a page of a phone book) is taken line by line: every word costs a call to the system. */
private const val MOST_WORDS = 5000

/** So many empty answers one after another are the end of the page. */
private const val MOST_EMPTY = 4

/** Stands for the hyphen of a word broken at a line's end: one character of the page, which the system gives as "-", a return and a new line. */
private const val BROKEN = 2

/**
 * The words of a page with their places. The system gives boxes only by lines, and its line runs on through both columns when the file holds the page row by row (tables and forms always do); so the words are asked for one by one.
 *
 * @param select The text between two indexes, one index for each character of the page; both are moved to the page's first and last printed character when they lie outside, and there is no answer for a text without boxes (spaces, line ends, nothing)
 * @return Nulls while there is more to read, so that something else can be done in between, and the words at last
 */
fun readWords(select: (from: Int, until: Int) -> Selected?): Sequence<List<Word>?> = sequence {
    val whole = select(0, Int.MAX_VALUE)
    if (whole == null || whole.text.isBlank()) {
        yield(emptyList())
        return@sequence
    }
    if (whole.text.count { it.isWhitespace() } > MOST_WORDS) {
        yield(whole.boxes.mapIndexed { line, box -> Word(box, whole.text.length / whole.boxes.size, line) })
        return@sequence
    }
    val reader = WordReader(select, printed(whole.text))
    var at = first(select)
    var empty = 0
    while (reader.left > 0 && empty < MOST_EMPTY) {
        yield(null)
        val before = reader.left
        reader.read(at, at + CHUNK)
        empty = if (reader.left == before) empty + 1 else 0
        at += CHUNK
    }
    yield(reader.words)
}

/** The index of the first printed character: nothing is there up to it. */
private fun first(select: (from: Int, until: Int) -> Selected?): Int {
    var some = 1
    while (some < 1 shl 20 && select(0, some) == null) some *= 2
    var none = some / 2
    while (some - none > 1) {
        val middle = (none + some) / 2
        if (select(0, middle) == null) none = middle else some = middle
    }
    return some - 1
}

private fun isBlank(character: Int) = Character.isWhitespace(character) || character == 0xA0

private fun printed(text: String): Int = text.codePoints().filter { !isBlank(it) }.count().toInt()

/** @param left How many printed characters of the page haven't been read yet */
private class WordReader(private val select: (from: Int, until: Int) -> Selected?, var left: Int) {
    val words = ArrayList<Word>()
    private var line = 0

    // Something without boxes was left out, and it may have been a line's end
    private var skipped = false

    fun read(from: Int, until: Int) {
        val chunk = select(from, until)
        if (chunk == null) {
            skipped = true
            return
        }
        val characters = characters(chunk.text, until - from) ?: last(chunk.text, from)
        if (characters != null) {
            left -= printed(chunk.text)
            split(chunk, characters, from)
        } else if (until - from > 1) {
            // The text doesn't go index by index here: smaller and smaller pieces, down to single characters
            val middle = (from + until) / 2
            read(from, middle)
            read(middle, until)
        } else {
            left -= printed(chunk.text)
            if (chunk.text.isNotBlank()) add(chunk, 1)
            if ('\n' in chunk.text) line++
        }
    }

    /** The characters of a text by their indexes; null when there aren't [count] of them. */
    private fun characters(text: String, count: Int): IntArray? {
        val all = text.codePoints().toArray()
        if (all.size == count) return all
        val broken = all.indices.filter { isBroken(all, it) }
        if (broken.isEmpty() || all.size - 2 * broken.size != count) return null
        val characters = IntArray(count)
        var at = 0
        for (i in characters.indices) {
            val isBroken = isBroken(all, at)
            characters[i] = if (isBroken) BROKEN else all[at]
            at += if (isBroken) 3 else 1
        }
        return characters
    }

    private fun isBroken(all: IntArray, at: Int) = at + 2 < all.size && all[at] == '-'.code && all[at + 1] == '\r'.code && all[at + 2] == '\n'.code

    /** The page's last characters, from the index [from] on: fewer than were asked for. */
    private fun last(text: String, from: Int): IntArray? {
        if (printed(text) < left) return null
        val length = text.codePointCount(0, text.length)
        val all = text.codePoints().toArray()
        for (count in setOf(length, length - 2 * all.indices.count { isBroken(all, it) })) {
            // Ends there, and not before
            if (select(from, from + count)?.text == text && (count == 1 || select(from, from + count - 1)?.text != text)) return characters(text, count)
        }
        return null
    }

    private fun split(chunk: Selected, characters: IntArray, from: Int) {
        var at = 0
        while (at < characters.size) {
            if (isBlank(characters[at])) {
                if (characters[at] == '\n'.code) line++
                at++
                continue
            }
            val start = at
            while (at < characters.size && !isBlank(characters[at]) && (at == start || characters[at - 1] != BROKEN)) at++
            add(if (start == 0 && at == characters.size) chunk else select(from + start, from + at), at - start)
            if (characters[at - 1] == BROKEN) line++
        }
    }

    private fun add(selected: Selected?, letters: Int) {
        val box = selected?.boxes?.reduceOrNull(Box::union) ?: return
        val last = words.lastOrNull()
        if (skipped && last != null && last.line == line && minOf(last.box.bottom, box.bottom) - maxOf(last.box.top, box.top) < minOf(last.box.height, box.height) / 2) line++
        skipped = false
        words += Word(box, letters, line)
    }
}
