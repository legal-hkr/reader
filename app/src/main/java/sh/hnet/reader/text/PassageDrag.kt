package sh.hnet.reader.text

/**
 * A finger that changes what is selected (LOGIKA §5f, Z2 and Z3), as in Android's text fields: outwards by whole words, back by letters.
 *
 * @param fixed What stays selected: the word that was pressed, or for a handle the empty place at the other end
 * @param byWords The finger that selected the first word is still down: only whole words, back too
 */
class PassageDrag private constructor(private val text: SelectableText, private val fixed: Passage, private val byWords: Boolean, private var end: Int) {
    /** Whether the end of the passage is moved, not its beginning. */
    var movesEnd: Boolean = end >= fixed.end
        private set

    val passage: Passage get() = Passage(minOf(fixed.start, end), maxOf(fixed.end, end))

    // The words last taken whole, and how far the finger has gone in them. Coming back it lets go of their letters
    private var held = text.itemAt(if (movesEnd) end - 1 else end).let { it..it }
    private var reach = end
    private var byLetters = false

    /** The finger is at the letter's edge [place], in the word [item]. */
    fun moveTo(item: Int, place: Int) = move(item, if (text.items[item].row.isTurned) outerEnd(item) else place)

    /** The words of a turned line are taken whole: the end that is further from the one that stands. */
    private fun outerEnd(item: Int): Int = text.items[item].let {
        when {
            it.start >= fixed.start -> it.end
            it.end <= fixed.start -> it.start
            else -> if (movesEnd) it.end else it.start
        }
    }

    private fun move(item: Int, place: Int) {
        if (byWords) {
            val word = text.word(item)
            movesEnd = word.start >= fixed.start
            end = if (movesEnd) maxOf(word.end, fixed.end) else word.start
            return
        }
        val anchor = fixed.start
        // Past the other end the two change places
        val after = if (place == anchor) movesEnd else place > anchor
        if (after != movesEnd) held = IntRange.EMPTY
        fun isFurther(one: Int, other: Int) = if (after) one > other else one < other
        when {
            held.isEmpty() || (if (after) item > held.last else item < held.first) -> {
                val word = text.word(item)
                val edge = if (after) word.end else word.start
                end = if (isFurther(place, edge)) place else edge
                held = minOf(item, text.itemAt(word.start))..maxOf(item, text.itemAt(word.end - 1))
                reach = place
                byLetters = false
            }
            item !in held -> {
                end = place
                held = item..item
                byLetters = true
            }
            byLetters -> end = place
            isFurther(place, end) -> {
                end = place
                reach = place
            }
            isFurther(place, reach) -> reach = place
            isFurther(reach, place) -> {
                end = place
                byLetters = true
            }
        }
        // Never nothing: one letter stays, on the side the finger is on
        if (!isFurther(end, anchor)) end = if (after) anchor + 1 else anchor - 1
        if (end < 0) end = anchor + 1
        if (end > (text.whole?.end ?: 0)) end = anchor - 1
        movesEnd = end > anchor
    }

    /** The finger rests at [place] in the word [item]: the same as before, only measured better. A word taken whole stays whole. */
    fun settle(item: Int, place: Int) {
        if (byWords || item in held && !byLetters) reach = place else moveTo(item, place)
    }

    companion object {
        /** After a long press on the word [item]. */
        fun ofWord(text: SelectableText, item: Int): PassageDrag = text.word(item).let { PassageDrag(text, it, byWords = true, it.end) }

        /** By one of the handles of [passage]. */
        fun ofHandle(text: SelectableText, passage: Passage, isEnd: Boolean): PassageDrag {
            val other = if (isEnd) passage.start else passage.end
            return PassageDrag(text, Passage(other, other), byWords = false, if (isEnd) passage.end else passage.start)
        }
    }
}
