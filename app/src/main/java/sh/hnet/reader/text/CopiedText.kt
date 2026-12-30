package sh.hnet.reader.text

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A passage as it goes to the clipboard (LOGIKA §5f, Z10): a PDF knows only lines, so those of a paragraph are put together again. A line was ended on purpose when the next one's first word would still have fitted in it, when there is more room under it than under the others, before an item of a list, a line that begins as far in as first lines do, and a centered one.
 */
fun SelectableText.copied(passage: Passage): String = buildString {
    val lines = Lines(this@copied)
    var last: SelectableText.Item? = null
    for (at in itemAt(passage.start)..itemAt(passage.end - 1)) {
        val item = items[at]
        val signs = letters(item.word).subList(max(0, passage.start - item.start), min(item.word.letters, passage.end - item.start))
        val word = signs.joinToString("").replace(SOFT_HYPHEN, "")
        last?.let { before ->
            when {
                // A word divided at the line's end; "Bielsko-" before "Biała" and "2026-" before "2027" have a hyphen of their own
                goesOn(at - 1) -> if (word.firstOrNull()?.isLowerCase() == true && endsWith('-')) setLength(length - 1)
                before.row === item.row || lines.isSameHeight(before, item) -> append(' ')
                !lines.endsParagraph(before, item) -> if (!endsWithHyphen() && !(isWithoutSpaces(before.word.text) && isWithoutSpaces(word))) append(' ')
                else -> append('\n')
            }
        }
        append(word.replace(BROKEN.toChar(), '-'))
        last = item
    }
}

private val SOFT_HYPHEN = 0xAD.toChar().toString()

/** Chinese and Japanese are written without spaces between words. */
fun isWithoutSpaces(text: String): Boolean = text.codePoints().anyMatch(::isWithoutSpaces)

/** Also their punctuation, the long vowel mark and the wide forms of other signs, which belong to no script. */
fun isWithoutSpaces(sign: Int): Boolean = sign in 0x3001..0x303F || sign in 0x30A0..0x30FF || sign in 0xFF01..0xFF9F || sign in 0xFFE0..0xFFE6 ||
    Character.UnicodeScript.of(sign).let { it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA }

/** Whether nothing stands between two signs that a file has apart: both are written without spaces, or one of them is and the other is a digit, as in a date. */
fun areTogether(one: Int, other: Int): Boolean = if (isWithoutSpaces(one)) isWithoutSpaces(other) || Character.isDigit(other) else Character.isDigit(one) && isWithoutSpaces(other)

private fun StringBuilder.endsWithHyphen(): Boolean = length > 1 && last() == '-' && this[length - 2].isLetter()

private class Lines(private val text: SelectableText) {
    private class Line(val box: Box, words: List<SelectableText.Item>) {
        // On a very dense page a whole line is one "word"
        private val tokens = words.take(2).flatMap { it.word.text.split(' ') }
        val first = tokens.first()
        val second = tokens.getOrNull(1).orEmpty()
        val last = words.last().word.text.substringAfterLast(' ')
        val firstWidth = words.first().word.let { it.box.width * first.length / it.text.length }
        val isCapitals = words.none { item -> item.word.text.any(Char::isLowerCase) }
    }

    private val blocks = text.items.groupBy { it.block }.mapValues { (_, own) -> own.groupBy { it.row }.map { (row, words) -> row to Line(row.box, words) } }
    private val places = blocks.values.flatMap { lines -> lines.mapIndexed { at, (row, _) -> row to at } }.toMap()

    /** How far apart the lines of a block usually are. */
    private val pitches = blocks.mapValues { (_, lines) -> lines.zipWithNext { (_, one), (_, next) -> next.box.bottom - one.box.bottom }.filter { it > 0 }.sorted().let { if (it.isEmpty()) null else it[(it.size - 1) / 2] } }

    /** How far in the first lines of a block's paragraphs begin; null where they begin at the margin, or the lines after them stand further in. */
    private val indents = blocks.mapValues { (_, lines) ->
        val all = lines.map { it.second }
        val (starts, rest) = all.indices.drop(1).filter { !isCentered(all, it) }.partition { fits(all, it - 1) }
        val first = starts.map { all[it].box.left }.sorted().let { it.getOrNull(it.size / 2) }
        val margin = rest.map { all[it].box.left }.sorted().let { it.getOrNull(it.size / 2) }
        first?.takeIf { margin != null && it > margin + all[0].box.height / 2 }
    }

    /** Cells of a table's row, or a number and its item, that the file holds as lines of their own. */
    fun isSameHeight(one: SelectableText.Item, other: SelectableText.Item): Boolean {
        val a = one.row.box
        val b = other.row.box
        return b.left >= a.left && min(a.bottom, b.bottom) - max(a.top, b.top) > min(a.height, b.height) / 2
    }

    fun endsParagraph(before: SelectableText.Item, after: SelectableText.Item): Boolean {
        if (before.block != after.block || !text.prose[after.block]) return true
        val lines = blocks.getValue(after.block).map { it.second }
        val at = places.getValue(before.row)
        val next = places.getValue(after.row)
        if (next != at + 1) return true
        val one = lines[at].box
        val other = lines[next].box
        val height = max(one.height, other.height)
        val pitch = other.bottom - one.bottom
        val usual = pitches[after.block]
        return when {
            // A sign set higher or lower than its line
            abs(pitch) < height / 2 -> false
            // Up again: the text goes on in another place
            pitch < 0 -> true
            usual != null && pitch > usual + max(2, height / 2) -> true
            isItem(lines[at], lines[next]) -> true
            // As far in as first lines are, after one that isn't, or that doesn't reach the end
            indents[after.block]?.let { abs(other.left - it) <= height / 3 && (abs(one.left - it) > height / 3 || !isFull(lines, at)) } == true -> true
            // A heading over a text, or over another one
            isCentered(lines, next) && (!isCentered(lines, at) || lines[at].isCapitals != lines[next].isCapitals) -> true
            else -> fits(lines, at)
        }
    }

    private fun near(lines: List<Line>, at: Int): IntRange = max(0, at - NEAR)..min(lines.lastIndex, at + NEAR)

    /** A line that ends exactly where another one near it does goes on in the next: the text is justified, or narrower here, as beside a picture. */
    private fun isFull(lines: List<Line>, at: Int): Boolean {
        val line = lines[at].box
        val near = near(lines, at)
        val width = near.maxOf { lines[it].box.right } - near.minOf { lines[it].box.left }
        return line.width > width / 2 && near.any { it != at && abs(lines[it].box.right - line.right) <= 1 }
    }

    private fun isCentered(lines: List<Line>, at: Int): Boolean {
        val box = lines[at].box
        val left = box.left - lines.minOf { it.box.left }
        val right = lines.maxOf { it.box.right } - box.right
        return left > box.height && right > box.height && abs(left - right) <= box.height && !isFull(lines, at)
    }

    /** Whether the first word of the next line had room enough in the line [at]. */
    private fun fits(lines: List<Line>, at: Int): Boolean {
        val line = lines[at].box
        val wanted = lines[at + 1].firstWidth + line.height / 3 + line.height / 2
        return when {
            isFull(lines, at) -> false
            isCentered(lines, at) -> wanted < lines.maxOf { it.box.right } - lines.minOf { it.box.left } - line.width
            else -> wanted < near(lines, at).maxOf { lines[it].box.right } - line.right
        }
    }

    private fun isItem(before: Line, line: Line): Boolean = when {
        line.first in BULLETS -> true
        line.second.isEmpty() -> false
        line.first in DASHES -> before.last.last() in ":;,."
        BRACKETED.matches(line.first) -> true
        else -> NUMBERED.matches(line.first) && line.second.first().isUpperCase()
    }

    private companion object {
        const val NEAR = 3
        val BULLETS = setOf("•", "▪", "◦", "‣", "·", "●", "○", "■", "□", "➢", "✓")
        val DASHES = setOf("-", "–", "—")
        val BRACKETED = Regex("""\(?(\d{1,3}|\p{L})\)""")
        val NUMBERED = Regex("""(\d{1,2}\.)+\d{0,2}|\p{L}\.""")
    }
}
