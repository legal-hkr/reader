package sh.hnet.reader.text

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The column of text under the finger, which a double tap fits to the screen's width (SPEC §5.4). A PDF doesn't say where its columns are, so they are put together from the words:
 *
 * 1. The words of a line are cut where a gap goes on through the lines around it. A wide gap in one line alone is only justified text.
 * 2. From the line under the finger the column grows down and up over the lines that lie over each other, until one reaches into the text beside the column: that is a title or a table over several columns.
 * 3. What was cut but doesn't read as a column of text (the cells of a table, the labels of a form) is taken whole.
 */
object ReadingColumn {
    data class Span(val left: Int, val right: Int)

    /** A line, or the part of it that belongs to one column. [cut]: there is more of the line beside it. */
    private class Piece(val words: List<Word>, val cut: Boolean) {
        val box = words.map { it.box }.reduce(Box::union)
        val letters = words.sumOf { it.letters }
    }

    /** Text that is read in one go: a column, or a table with its rows whole. */
    class Block(val words: List<Word>, val isProse: Boolean)

    /** @return The column's edges, null when there is no text at this place */
    fun at(words: List<Word>, x: Int, y: Int): Span? {
        val lines = lines(words)
        if (lines.isEmpty()) return null
        val pieces = cut(lines)
        val column = grow(pieces, x, y) ?: return null
        if (column.any { it.cut } && !isProse(column)) grow(lines.map { whole(it, cut = false) }, x, y)?.let { return span(it) }
        return span(column)
    }

    /**
     * All of a page's text in the file's own order, by the columns and tables it consists of. It doesn't depend on any point of the page, so the same two places always have the same text between them.
     */
    fun blocks(words: List<Word>): List<Block> {
        val lines = lines(words)
        val pieces = cut(lines)
        val rows = lines.map { whole(it, cut = false) }
        val taken = HashSet<Word>()
        val blocks = ArrayList<Block>()
        for (piece in pieces) {
            if (piece.words.any { it in taken }) continue
            val column = grow(pieces, piece)
            val isProse = column.none { it.cut } || isProse(column)
            val found = if (isProse) column else grow(rows, rows.first { piece.words.first() in it.words })
            val own = found.flatMap { it.words }.filter(taken::add)
            blocks += Block(own.sortedBy { it.from }, isProse)
        }
        // What runs up the page's edge
        words.filter { it !in taken }.groupBy { it.line }.values.mapTo(blocks) { Block(it, isProse = false) }
        return untangled(blocks)
    }

    /** Blocks whose words the file mixes are one: the order is always the file's, a page isn't put in another one by guessing (the owner, 26 Dec 2026). */
    private fun untangled(blocks: List<Block>): List<Block> {
        val whole = mutableListOf<Block>()
        for (block in blocks.sortedBy { it.words.first().from }) {
            var joined = block
            while (whole.isNotEmpty() && whole.last().words.last().from > joined.words.first().from) {
                val before = whole.removeAt(whole.lastIndex)
                joined = Block((before.words + joined.words).sortedBy { it.from }, if (joined.words.size > before.words.size) joined.isProse else before.isProse)
            }
            whole += joined
        }
        return whole
    }

    private fun span(pieces: List<Piece>) = Span(pieces.minOf { it.box.left }, pieces.maxOf { it.box.right })

    private fun whole(line: List<Word>, cut: Boolean) = Piece(line, cut)

    /** The words by lines, from the page's top down, without what runs up the page's edge (a rotated note is one very high line). */
    private fun lines(words: List<Word>): List<List<Word>> {
        val lines = words.groupBy { it.line }.values.map { line -> line to height(line) }
        if (lines.isEmpty()) return emptyList()
        val usual = lines.map { it.second }.sorted()[lines.size / 2]
        return lines.filter { (line, height) -> height <= 4 * usual || line.sumOf { it.letters } < 3 }.map { it.first }.sortedBy { line -> line.minOf { it.box.top } }
    }

    private fun height(line: List<Word>): Int = (line.maxOf { it.box.bottom } - line.minOf { it.box.top }).coerceAtLeast(1)

    private fun cut(lines: List<List<Word>>): List<Piece> {
        val cut = lines.indices.map { at -> cut(lines, at) }
        val pieces = ArrayList<Piece>()
        for ((at, parts) in cut.withIndex()) {
            val height = height(lines[at])
            val near = near(lines, at, NEAR_LINES).flatMap { cut[it] }
            // A bullet, a number in a table, a number of an equation: part of the line it stands in. The short end of a paragraph is no such thing, it starts where the column's other lines do
            fun alone(part: List<Word>): Boolean {
                val box = part.map { it.box }.reduce(Box::union)
                return box.width >= NARROW * height || near.any { other -> abs(other.minOf { it.box.left } - box.left) <= height / 2 + 1 && other.maxOf { it.box.right } - other.minOf { it.box.left } >= NARROW * height }
            }
            val joined = ArrayList<List<Word>>()
            for (part in parts) if (joined.isNotEmpty() && (!alone(part) || !alone(joined.last()))) joined[joined.lastIndex] = joined.last() + part else joined += part
            joined.mapTo(pieces) { whole(it, cut = joined.size > 1) }
        }
        return pieces
    }

    /** The line cut at its gaps that the lines around it have too. */
    private fun cut(lines: List<List<Word>>, at: Int): List<List<Word>> {
        val line = lines[at]
        val height = height(line)
        val near = near(lines, at, 2)
        val parts = ArrayList<List<Word>>()
        var part = arrayListOf(line.first())
        for ((before, word) in line.zipWithNext()) {
            val from = before.box.right
            val until = word.box.left
            // Backwards: the text went on in another place without a new line
            val apart = until < from - height || until - from >= height && near.count { isOpen(lines[it], from, until, height) } >= min(2, near.size) && near.isNotEmpty()
            if (apart) {
                parts += part
                part = arrayListOf(word)
            } else {
                part += word
            }
        }
        parts += part
        return parts
    }

    /** Whether the line leaves most of the gap free. */
    private fun isOpen(line: List<Word>, from: Int, until: Int, height: Int): Boolean {
        var free = from
        for (box in line.map { it.box }.filter { it.right > from && it.left < until }.sortedBy { it.left }) {
            if (box.left - free >= 0.6 * height) return true
            free = max(free, box.right)
        }
        return until - free >= 0.6 * height
    }

    /** Up to [count] lines above and as many below, no further away than a few lines. */
    private fun near(lines: List<List<Word>>, at: Int, count: Int): List<Int> {
        val top = lines[at].minOf { it.box.top }
        val height = height(lines[at])
        return ((at - count)..(at + count)).filter { it != at && it in lines.indices && abs(lines[it].minOf { word -> word.box.top } - top) <= 3 * count * height }
    }

    private fun grow(pieces: List<Piece>, x: Int, y: Int): List<Piece>? {
        val seed = pieces.filter { x >= it.box.left - it.box.height && x <= it.box.right + it.box.height }
            .map { it to max(0, max(it.box.top - y, y - it.box.bottom)) }
            .filter { (piece, distance) -> distance <= 1.5 * piece.box.height }
            .minByOrNull { it.second }?.first ?: return null
        return grow(pieces, seed)
    }

    private fun grow(pieces: List<Piece>, seed: Piece): List<Piece> {
        // Each piece once: a line of dashes is so flat that it lies under itself
        val column = linkedSetOf(seed)
        var box = seed.box

        fun follow(down: Boolean) {
            var edge = if (down) column.maxBy { it.box.bottom } else column.minBy { it.box.top }
            while (true) {
                val next = pieces.filter { piece -> piece !in column && (if (down) piece.box.top >= edge.box.top + edge.box.height / 2 else piece.box.bottom <= edge.box.bottom - edge.box.height / 2) && isOver(piece.box, box) }
                    .minByOrNull { if (down) it.box.top else -it.box.bottom } ?: return
                val gap = if (down) next.box.top - edge.box.bottom else edge.box.top - next.box.bottom
                if (gap > LARGEST_GAP * max(next.box.height, edge.box.height) || reachesBeside(next.box, box, column, pieces)) return
                column += next
                box = box.union(next.box)
                edge = next
            }
        }
        // Down first: by then the column knows its neighbors, and a title above it is told from its own heading. Then down again with what was found above
        follow(down = true)
        follow(down = false)
        follow(down = true)
        return column.toList()
    }

    /** Over each other by more than 60 % of the narrower one. */
    private fun isOver(one: Box, other: Box): Boolean = min(one.right, other.right) - max(one.left, other.left) > 0.6 * min(one.width, other.width)

    /** Whether [next] goes over text that stands beside the column's lines. */
    private fun reachesBeside(next: Box, column: Box, lines: Collection<Piece>, pieces: List<Piece>): Boolean {
        if (next.left >= column.left - 1 && next.right <= column.right + 1) return false
        return pieces.any { beside ->
            val box = beside.box
            (box.left >= column.right || box.right <= column.left) &&
                min(next.right, box.right) - max(next.left, box.left) > min(0.2 * box.width, 2.0 * box.height) &&
                lines.any { min(it.box.bottom, box.bottom) - max(it.box.top, box.top) > 0.5 * min(it.box.height, box.height) }
        }
    }

    /** Lines of text mostly go to the column's end; labels and cells have any length. Fewer than three lines say nothing. */
    private fun isProse(column: List<Piece>): Boolean {
        if (column.size < 3) return true
        val span = span(column)
        val widths = column.map { it.box.width }.sorted()
        return widths[widths.size / 2] >= 0.6 * (span.right - span.left) && column.sumOf { it.letters } / column.size >= 12
    }

    private const val NARROW = 3
    private const val NEAR_LINES = 3
    private const val LARGEST_GAP = 2.5
}
