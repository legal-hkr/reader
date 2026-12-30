package sh.hnet.reader.djvu

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.isWithoutSpaces

/**
 * Reads the text of a page and the zones that say where it stands: the page, its columns, regions, paragraphs, lines, words and letters, as far as the program that made the file went. What isn't divided down to letters is divided evenly here. Of damaged zones those before the damage count.
 *
 * @param scale From the page's pixels to the units of the places
 */
internal class TextReader(private val bytes: ByteArray, private val info: DjvuInfo, private val scale: Double) {
    /** Its place is the file's own: before the page is turned, and from the bottom up. [from] and [until]: the bytes of its text. */
    private class Zone(val kind: Int, val left: Int, val bottom: Int, val width: Int, val height: Int, val from: Int, val until: Int) {
        val children = ArrayList<Zone>()
        val right: Int get() = left + width
        val top: Int get() = bottom + height
    }

    private val length = if (bytes.size < HEAD) 0 else min(long(0), bytes.size - HEAD)

    // After the text comes one byte with the version of what follows
    private var at = HEAD + length + 1
    private var left = MOST_ZONES

    /** How many bytes of text the zones may still take: many of them can claim the same ones. */
    private var room = MOST_TEXT

    private val lines = ArrayList<ArrayList<Token>>()

    /** The zone of the line read last; null where the file has no lines. */
    private var line: Zone? = null

    fun lines(): List<List<Token>> {
        if (length > 0) walk(zone(null, null, 0) ?: Zone(PAGE, 0, 0, info.width, info.height, 0, length), null)
        return lines
    }

    private fun long(place: Int): Int = bytes.unsigned(place) shl 16 or bytes.unsigned16(place + 1)

    /** The next zone with all that is in it; null where the data end or make no sense. */
    private fun zone(parent: Zone?, before: Zone?, depth: Int): Zone? {
        if (at + ZONE > bytes.size || --left < 0 || depth > DEEPEST) return null
        val kind = bytes.unsigned(at)
        if (kind !in PAGE..LETTER) return null
        fun number(place: Int) = bytes.unsigned16(at + place) - 0x8000
        var x = number(1)
        var y = number(3)
        val width = max(number(5), 0)
        val height = max(number(7), 0)
        var from = number(9)
        if (before != null) {
            // Pages, paragraphs and lines are counted from the one above, all others from the one beside
            val isBelow = kind == PAGE || kind == PARAGRAPH || kind == LINE
            x += if (isBelow) before.left else before.right
            y = if (isBelow) before.bottom - y - height else before.bottom + y
            from += before.until
        } else if (parent != null) {
            x += parent.left
            y = parent.top - y - height
            from += parent.from
        }
        from = from.coerceIn(0, length)
        val zone = Zone(kind, x, y, width, height, from, min(from + long(at + 11), length))
        val count = long(at + 14)
        at += ZONE
        for (i in 0 until count) zone.children += zone(zone, zone.children.lastOrNull(), depth + 1) ?: break
        return zone
    }

    private fun walk(zone: Zone, above: Zone?) {
        val line = if (zone.kind == LINE) zone else above
        val children = zone.children.filter { it.until > it.from }
        when {
            children.isEmpty() -> divide(zone, line)
            children.all { it.kind == LETTER } -> join(children, line)
            else -> children.forEach { walk(it, line) }
        }
    }

    private fun string(zone: Zone): String {
        val length = min(zone.until - zone.from, room)
        room -= length
        return String(bytes, HEAD + zone.from, length)
    }

    /** A zone that says nothing of the places in it: its lines are taken for equally high, and their letters for equally wide. */
    private fun divide(zone: Zone, line: Zone?) {
        val box = box(zone)
        val rows = string(zone).split(LINE_ENDS).map { signs(it.trim()) }.filter { it.isNotEmpty() }
        rows.forEachIndexed { row, signs -> put(signs, Box(box.left, box.top + box.height * row / rows.size, box.right, box.top + box.height * (row + 1) / rows.size).divided(signs), line, isNew = row > 0) }
    }

    private fun join(letters: List<Zone>, line: Zone?) {
        val signs = ArrayList<Int>()
        val boxes = ArrayList<Box>()
        for ((place, letter) in letters.withIndex()) {
            // Words the file has only in its text
            if (place > 0 && letters[place - 1].until.let { it until min(letter.from, it + FEW) }.any { bytes.unsigned(HEAD + it) <= SPACE }) {
                signs += SPACE
                boxes += box(letter)
            }
            // "fi" may be printed as one
            val own = signs(string(letter))
            signs += own.toList()
            boxes += box(letter).divided(own)
        }
        put(signs.toIntArray(), boxes, line, isNew = false)
    }

    /** An equal part for each of [signs], from the right where they are written so, and from the top where Chinese or Japanese is. */
    private fun Box.divided(signs: IntArray): List<Box> = if (signs.size > 1 && height > width && signs.all(::isWithoutSpaces)) List(signs.size) { Box(left, top + height * it / signs.size, right, top + height * (it + 1) / signs.size) } else List(signs.size) { Box(left + width * it / signs.size, top, left + width * (it + 1) / signs.size, bottom) }.let { if (signs.any(::isFromRight)) it.asReversed() else it }

    private fun isFromRight(sign: Int): Boolean = Character.getDirectionality(sign).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }

    /** One for each letter with its accents and for each space. Signs nobody prints are left out: some programs write them for letters they don't know. */
    private fun signs(text: String): IntArray = Normalizer.normalize(withFewMarks(text), Normalizer.Form.NFC).codePoints().map { if (Character.isWhitespace(it) || Character.isSpaceChar(it)) SPACE else it }.filter { !Character.isISOControl(it) }.toArray()

    /** Without what no letter has: putting a long row of marks in order takes minutes. */
    private fun withFewMarks(text: String): String {
        var marks = 0
        fun isTooMany(sign: Int): Boolean {
            marks = if (Character.getType(sign).toByte() in MARKS) marks + 1 else 0
            return marks > MOST_MARKS
        }
        // Nearly every text is left as it is
        if (text.codePoints().noneMatch(::isTooMany)) return text
        marks = 0
        return buildString { text.codePoints().forEach { if (!isTooMany(it)) appendCodePoint(it) } }
    }

    /** Adds the words in [signs] to the lines read so far, to the last one when they stand in it. */
    private fun put(signs: IntArray, boxes: List<Box>, line: Zone?, isNew: Boolean) {
        var begins = isNew || line !== this.line
        this.line = line
        var at = 0
        while (at < signs.size) {
            val start = at
            while (at < signs.size && signs[at] != SPACE) at++
            if (at > start) {
                val token = Token(signs.copyOfRange(start, at), boxes.subList(start, at).toList())
                if (begins || lines.isEmpty() || line == null && !isBeside(lines.last().last().box, token.box)) lines += arrayListOf(token) else lines.last() += token
                begins = false
            }
            at++
        }
    }

    private fun isBeside(one: Box, other: Box): Boolean = min(one.bottom, other.bottom) - max(one.top, other.top) >= min(one.height, other.height) / 2

    /** The place of a zone on the page as it is shown, from its top left corner. */
    private fun box(zone: Zone): Box = when (info.turns) {
        1 -> box(zone.bottom, zone.left, zone.top, zone.right)
        2 -> box(info.width - zone.right, zone.bottom, info.width - zone.left, zone.top)
        3 -> box(info.height - zone.top, info.width - zone.right, info.height - zone.bottom, info.width - zone.left)
        else -> box(zone.left, info.height - zone.top, zone.right, info.height - zone.bottom)
    }

    private fun box(left: Int, top: Int, right: Int, bottom: Int): Box {
        fun across(x: Int) = (x.coerceIn(0, info.shownWidth) * scale).roundToInt()
        fun down(y: Int) = (y.coerceIn(0, info.shownHeight) * scale).roundToInt()
        return Box(across(left), down(top), across(right), down(bottom))
    }

    private companion object {
        /** The length of the text, before it. */
        const val HEAD = 3

        /** The bytes of a zone. */
        const val ZONE = 17
        const val MOST_ZONES = 300_000

        /** Several times the text of a page of a newspaper. */
        const val MOST_TEXT = 400_000
        const val DEEPEST = 16

        /** Bytes after a letter looked at for a space. */
        const val FEW = 8

        /** Marks one after another on a letter. */
        const val MOST_MARKS = 30
        val MARKS = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK)

        // Kinds of zones
        const val PAGE = 1
        const val PARAGRAPH = 4
        const val LINE = 5
        const val LETTER = 7

        const val SPACE = ' '.code

        /** Those of columns, regions and paragraphs too. */
        val LINE_ENDS = Regex("[\\n\\r\\x0B\\f\\x1C-\\x1F]+")
    }
}
