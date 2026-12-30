package sh.hnet.reader.djvu

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import sh.hnet.reader.text.BROKEN
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.FoldedText
import sh.hnet.reader.text.Found
import sh.hnet.reader.text.Word
import sh.hnet.reader.text.isWithoutSpaces

/** Letters without a space between them, with a place for each. */
internal class Token(val signs: IntArray, val boxes: List<Box>) {
    val box: Box get() = boxes.reduce(Box::union)
    val text: String get() = String(signs, 0, signs.size)
}

/**
 * The text of a page (specification, 8.3.5) as the system gives that of a PDF: each character has an index, a space and a line's end between words too. The places are in units of about a point, [width] and [height] of them on the page, since what tells columns and paragraphs apart counts in those.
 *
 * @param lines In the order of the file, none of them empty
 */
class TextLayer internal constructor(val width: Int, val height: Int, lines: List<List<Token>>) {
    val words: List<Word>

    /** The place of each line. */
    val lines: List<Box> = lines.map { line -> line.map { it.box }.reduce(Box::union) }

    // By the indexes: the characters, their places (none between words), the lines they are in
    private val signs: IntArray
    private val boxes: Array<Box?>
    private val rows: IntArray

    private val folded by lazy(LazyThreadSafetyMode.NONE) { FoldedText(signs) }

    init {
        val most = lines.sumOf { line -> line.sumOf { it.signs.size + 1 } }
        val signs = IntArray(most)
        val boxes = arrayOfNulls<Box>(most)
        val rows = IntArray(most)
        val words = ArrayList<Word>()
        var at = 0
        for ((row, line) in lines.withIndex()) for ((place, token) in line.withIndex()) {
            val before = words.lastOrNull()
            // Where people write without spaces, a file may still have each letter as a word
            if (before != null && (before.line != row || !isWithoutSpaces(before.text) || !isWithoutSpaces(token.text))) {
                rows[at] = before.line
                signs[at++] = if (before.line == row) ' '.code else '\n'.code
            }
            val own = token.signs.copyOf()
            if (place == line.lastIndex && goesOn(own, lines.getOrNull(row + 1)?.first()?.signs)) own[own.lastIndex] = BROKEN
            words += Word(token.box, own.size, row, at, String(own, 0, own.size))
            for (letter in own.indices) {
                rows[at] = row
                boxes[at] = token.boxes[letter]
                signs[at++] = own[letter]
            }
        }
        this.words = words
        this.signs = signs.copyOf(at)
        this.boxes = boxes.copyOf(at)
        this.rows = rows.copyOf(at)
    }

    /** The characters from one index to another, as many of them as there are. */
    fun text(from: Int, until: Int): String = buildString {
        for (at in max(from, 0) until min(until, signs.size)) if (signs[at] == BROKEN) append('-') else appendCodePoint(signs[at])
    }

    /** The places of [count] letters from the index [from] on. */
    fun letters(from: Int, count: Int): List<Box?> = List(count) { boxes.getOrNull(from + it) }

    /** Where [text] stands on the page, whatever its case and accents are, also over a line's end. */
    fun find(text: String): List<Found> = folded.find(text).map { Found(it.first, marks(it), it.last + 1) }

    /** A box for each line, as high as the line. */
    private fun marks(indexes: IntRange): List<Box> = indexes.filter { boxes[it] != null }.groupBy { rows[it] }.map { (row, own) ->
        val box = own.mapNotNull { boxes[it] }.reduce(Box::union)
        val line = lines[row]
        // One that runs up the page is as high as all its words together
        if (line.height > 2 * box.height) box else Box(box.left, line.top, box.right, line.bottom)
    }

    companion object {
        /** An A4's longer side in points. */
        private const val USUAL_SIDE = 842.0
        private const val MOST_BYTES = 4 shl 20

        /** Signs at a line's end that say the word goes on; programs that recognize text have their own. */
        private val HYPHENS = setOf('-'.code, 0xAD, 0x2010, '¬'.code)

        /** Null when the page has no text. Throws a [DjvuFormatException] when it can't be read. */
        fun read(file: DjvuFile, page: Int): TextLayer? {
            val content = file.content(page)
            val chunk = content.first("TXTz") ?: content.first("TXTa") ?: return null
            val bytes = file.bytes(chunk).let { if (chunk.id == "TXTz") Bzz.unpack(it, most = MOST_BYTES) else it }
            val info = file.info(page)
            // Many files have a wrong resolution: no page is taken for a smaller one than an A4, or its letters would be only a few units high
            val scale = min(1.0, max(72.0 / info.resolution, USUAL_SIDE / max(info.width, info.height)))
            val lines = TextReader(bytes, info, scale).lines()
            return if (lines.isEmpty()) null else TextLayer((info.shownWidth * scale).roundToInt().coerceAtLeast(1), (info.shownHeight * scale).roundToInt().coerceAtLeast(1), lines)
        }

        private fun goesOn(last: IntArray, next: IntArray?): Boolean = next != null && last.size > 1 && last.last() in HYPHENS && Character.isLetter(last[last.size - 2]) && Character.isLetter(next.first())
    }
}
