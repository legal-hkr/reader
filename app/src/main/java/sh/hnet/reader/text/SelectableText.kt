package sh.hnet.reader.text

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A passage of a page's text, from the letter [start] up to [end], counted in the order the page is read in. Never empty. */
data class Passage(val start: Int, val end: Int)

/** A place at the edge of a letter: [x] across the page, and the line it stands in from [top] to [bottom]. */
data class Edge(val x: Int, val top: Int, val bottom: Int)

/**
 * The text of a page in the order it is read in ([ReadingColumn.blocks]), as it is selected (LOGIKA §5f): which word is at a point, what lies between two places, where that is on the page. Everything comes from the page's words, so that dragging asks the system for nothing but the letters of the word under the finger.
 */
class SelectableText(words: List<Word>) {
    /** A word with its place in the page's text: its first letter is the [start]th. */
    class Item(val word: Word, val start: Int, val block: Int, val row: Row) {
        val end: Int get() = start + word.letters
    }

    /** A line of one block. [isTurned]: it runs up or down the page, as a note at its edge. */
    class Row(val block: Int, words: List<Word>) {
        val box = words.map { it.box }.reduce(Box::union)
        val isTurned = box.height > 2 * words.maxOf { it.box.height } || words.filter { it.letters >= WIDER_THAN_HIGH }.let { long -> long.isNotEmpty() && long.all { it.box.height > it.box.width } }
    }

    /** Whether the lines of each block are those of running text; a table's aren't. */
    val prose: List<Boolean>
    val items: List<Item>
    private val blocks: List<Pair<Box, List<Item>>>

    init {
        val found = ReadingColumn.blocks(joined(words.filter { it.text.isNotEmpty() && it.letters > 0 }))
        prose = found.map { it.isProse }
        var at = 0
        items = found.flatMapIndexed { block, own ->
            val rows = own.words.groupBy { it.line }.mapValues { (_, line) -> Row(block, line) }
            own.words.map { word -> Item(word, at, block, rows.getValue(word.line)).also { at += word.letters } }
        }
        blocks = items.groupBy { it.block }.values.map { own -> own.map { it.word.box }.reduce(Box::union) to own }
    }

    val whole: Passage? get() = if (items.isEmpty()) null else Passage(0, items.last().end)

    /** The word pressed at a point, null when there is none so near. */
    fun pressed(x: Int, y: Int): Int? {
        val at = nearest(x, y) ?: return null
        val item = items[at]
        val height = min(item.row.box.height, max(item.word.box.width, item.word.box.height)).coerceAtLeast(LEAST_ROOM)
        return at.takeIf { away(x, item.word.box.left, item.word.box.right) <= height && away(y, item.row.box.top, item.row.box.bottom) <= height / 2 }
    }

    /** The word nearest to a point: first the column, then its line at this height, then the word in it. So a finger beside a short line means that line, not a longer one over it. */
    fun nearest(x: Int, y: Int): Int? {
        fun apart(box: Box) = away(x, box.left, box.right).let { it * it } + away(y, box.top, box.bottom).let { it * it }
        val least = blocks.minOfOrNull { apart(it.first) } ?: return null
        val (_, block) = blocks.filter { apart(it.first) == least }.minBy { (_, own) -> own.minOf { apart(it.row.box) } }
        val row = block.map { it.row }.distinct().minWith(compareBy({ away(y, it.box.top, it.box.bottom) }, { away(x, it.box.left, it.box.right) }, { abs(it.box.top + it.box.bottom - 2 * y) }))
        val item = block.filter { it.row === row }.minWith(compareBy({ away(x, it.word.box.left, it.word.box.right) }, { away(y, it.word.box.top, it.word.box.bottom) }, { abs(it.word.box.left + it.word.box.right - 2 * x) }))
        return itemAt(item.start)
    }

    /** The edge of a letter nearest to [x] in a word. [edges]: where its letters begin, and where the last one ends; without them they are taken as equally wide. */
    fun letterAt(item: Int, x: Int, edges: IntArray?): Int {
        val word = items[item].word
        // Which way a turned line runs isn't known: its words are taken whole
        if (items[item].row.isTurned) return items[item].end
        val letter = if (edges != null && edges.size == word.letters + 1) edges.indices.minBy { abs(edges[it] - x) }
        else ((x - word.box.left).toFloat() / word.box.width.coerceAtLeast(1) * word.letters + 0.5f).toInt().coerceIn(0, word.letters)
        return items[item].start + letter
    }

    /** The whole word of an item, also when it goes on in the next line, without the signs around it: a comma isn't meant when a word is. */
    fun word(item: Int): Passage {
        var first = item
        var last = item
        while (first > 0 && goesOn(first - 1)) first--
        while (last < items.lastIndex && goesOn(last)) last++
        val signs = (first..last).flatMap { at -> letters(items[at].word) }
        val start = signs.indexOfFirst(::isLetter)
        if (start < 0) return Passage(items[first].start, items[last].end)
        return Passage(items[first].start + start, items[first].start + signs.indexOfLast(::isLetter) + 1)
    }

    /** Whether a word divided at its line's end goes on in the next item: in the same text, or at the top of the next column. At the end of a page the file may go on with its number or a footnote. */
    fun goesOn(item: Int): Boolean {
        val one = items[item]
        val next = items.getOrNull(item + 1) ?: return false
        return one.word.isBroken && Character.isLetter(next.word.text.codePointAt(0)) && (next.block == one.block || next.row.box.top < one.row.box.top)
    }

    /** The room of the text around a letter: its column, or the table it is in. */
    fun blockAt(letter: Int): Box = blocks[items[itemAt(letter)].block].first

    /** The item of the letter that begins at a place. */
    fun itemAt(letter: Int): Int {
        val found = items.binarySearchBy(letter) { it.start }
        return (if (found >= 0) found else -found - 2).coerceIn(items.indices)
    }

    /** Where a passage begins, or ends. */
    fun edge(place: Int, isEnd: Boolean, edges: (Int) -> IntArray?): Edge {
        val at = itemAt(if (isEnd) place - 1 else place)
        val item = items[at]
        if (item.row.isTurned) return item.word.box.let { Edge(if (isEnd) it.right else it.left, it.top, it.bottom) }
        return Edge(across(item.word, place - item.start, edges(at)), item.row.box.top, item.row.box.bottom)
    }

    /** What a passage covers of the page, line by line. */
    fun boxes(passage: Passage, edges: (Int) -> IntArray?): List<Box> {
        val boxes = ArrayList<Box>()
        var row: Row? = null
        for (at in itemAt(passage.start)..itemAt(passage.end - 1)) {
            val item = items[at]
            val word = item.word
            val isWhole = passage.start <= item.start && passage.end >= item.end
            val left = if (isWhole) word.box.left else across(word, passage.start - item.start, edges(at))
            val right = if (isWhole) word.box.right else across(word, passage.end - item.start, edges(at))
            val box = if (item.row.isTurned) word.box else Box(min(left, right), item.row.box.top, max(left, right), item.row.box.bottom)
            val last = boxes.lastOrNull()
            // The cells of a table stay apart
            if (last != null && row === item.row && max(box.left - last.right, last.left - box.right) <= WIDEST_SPACE * item.row.box.height) boxes[boxes.lastIndex] = last.union(box) else boxes += box
            row = item.row
        }
        return boxes
    }

    private fun across(word: Word, letter: Int, edges: IntArray?): Int = when {
        edges != null && edges.size == word.letters + 1 -> edges[letter.coerceIn(edges.indices)]
        letter <= 0 -> word.box.left
        letter >= word.letters -> word.box.right
        else -> word.box.left + word.box.width * letter / word.letters
    }

    private companion object {
        /** In the page's units: around print so small that a finger can't tell. */
        const val LEAST_ROOM = 6
        const val WIDEST_SPACE = 3

        /** Upright, a word of so many letters is wider than it is high. */
        const val WIDER_THAN_HIGH = 4

        fun away(at: Int, from: Int, until: Int): Int = max(0, max(from - at, at - until))

        fun isLetter(sign: String): Boolean = sign.isNotEmpty() && Character.isLetterOrDigit(sign.codePointAt(0))

        /** Words read in two parts, put together again. */
        fun joined(words: List<Word>): List<Word> {
            val joined = ArrayList<Word>()
            for (word in words) {
                val last = joined.lastOrNull()
                if (last != null && last.from != NOWHERE && (last.from + last.letters == word.from || word.goesOn) && last.line == word.line && !last.isBroken) {
                    // What lies between them has an index, but no text
                    val signs = letters(last) + List(word.from - last.from - last.letters) { "" } + letters(word)
                    joined[joined.lastIndex] = Word(last.box.union(word.box), signs.size, last.line, last.from, last.text + word.text, last.goesOn, signs)
                }
                else joined += word
            }
            return joined
        }
    }
}

/** The text of each letter of a word: usually one character, but a letter of the page may stand for two ("fi"). */
fun letters(word: Word): List<String> {
    word.signs?.let { return it }
    val signs = word.text.codePoints().toArray()
    if (signs.size == word.letters) return signs.map { String(Character.toChars(it)) }
    return List(word.letters) { if (it == 0) word.text else "" }
}
