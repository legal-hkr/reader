package sh.hnet.reader.djvu

/** What a number in packed shapes stands for: each kind learns separately (specification, table 7). */
internal enum class Number { RECORD, PAGE, MODEL, WIDTH, HEIGHT, WIDER, HIGHER, LEFT, TOP, NEXT_LEFT, NEXT_BOTTOM, LINE_LEFT, LINE_TOP, COMMENT_LENGTH, COMMENT, SHARED }

/** Numbers as a row of decisions (specification, 11.2.2): the sign, the size, then the value, each decision with a context of its own in a tree that grows as it is used. */
internal class NumberDecoder(private val coder: ZpDecoder) {
    private var contexts = ByteArray(1024)

    /** For each context the ones that follow after no and after yes, 0 when there is none yet. */
    private var after = IntArray(2 * 1024)
    private val roots = IntArray(Number.entries.size)
    private var count = 1

    /** The number being read: what it can still be, and the context of the next decision. */
    private var low = 0
    private var high = 0
    private var context = 0

    fun reset() {
        contexts.fill(0)
        after.fill(0)
        roots.fill(0)
        count = 1
    }

    private fun made(): Int {
        if (count > MOST_CONTEXTS) throw DjvuFormatException("Too many numbers")
        if (count == contexts.size) {
            contexts = contexts.copyOf(2 * count)
            after = after.copyOf(4 * count)
        }
        return count++
    }

    /** A number between [least] and [most]; what these two already decide isn't in the data. */
    fun read(kind: Number, least: Int, most: Int): Int {
        if (roots[kind.ordinal] == 0) roots[kind.ordinal] = made()
        context = roots[kind.ordinal]
        low = least
        high = most
        val negative = !isAtLeast(0)
        if (negative) {
            low = -most - 1
            high = -least - 1
        }
        var limit = 1
        while (isAtLeast(limit)) {
            limit += limit + 1
            if (limit > MOST_LIMIT) throw DjvuFormatException("A number too large")
        }
        // Between half of the limit and the limit: each decision halves what is left
        var range = limit + 1 shr 1
        var value = limit - range
        while (range > 1) {
            range = range shr 1
            if (isAtLeast(value + range)) value += range
        }
        return if (negative) -value - 1 else value
    }

    private fun isAtLeast(limit: Int): Boolean {
        val yes = low >= limit || high >= limit && coder.decode(contexts, context) != 0
        val at = 2 * context + if (yes) 1 else 0
        if (after[at] == 0) {
            // Apart, as a new one may move the whole tree to a larger array
            val next = made()
            after[at] = next
        }
        context = after[at]
        return yes
    }

    private companion object {
        const val MOST_CONTEXTS = 1 shl 21
        const val MOST_LIMIT = 1 shl 20
    }
}
