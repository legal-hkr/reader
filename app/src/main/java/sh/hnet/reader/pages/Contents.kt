package sh.hnet.reader.pages

import kotlin.math.abs

/** One entry of a table of contents; [level] 0 for the highest ones. Without a [target] it only holds those under it. */
class ContentsEntry(val title: String, val level: Int, val target: Spot?)

/** A document's table of contents (SPEC §6.10.1), in its own order: what is under an entry follows it, with higher levels. */
class Contents(val entries: List<ContentsEntry>) {
    // For each entry the index after the last one under it, and the entry it is under
    private val ends = IntArray(entries.size)
    private val parents = IntArray(entries.size) { -1 }

    init {
        val open = ArrayList<Int>()
        entries.forEachIndexed { i, entry ->
            while (open.isNotEmpty() && entries[open.last()].level >= entry.level) ends[open.removeAt(open.lastIndex)] = i
            open.lastOrNull()?.let { parents[i] = it }
            open += i
        }
        open.forEach { ends[it] = entries.size }
    }

    val isEmpty: Boolean get() = entries.isEmpty()

    /** Whether there are entries under this one. */
    fun hasMore(index: Int): Boolean = ends[index] > index + 1

    /** The entries this one is under. */
    fun above(index: Int): List<Int> = generateSequence(parents[index].takeIf { it >= 0 }) { i -> parents[i].takeIf { it >= 0 } }.toList()

    /** What the list shows with the entries [open] unfolded. */
    fun shown(open: Set<Int>): List<Int> {
        val shown = ArrayList<Int>()
        var i = 0
        while (i < entries.size) {
            shown += i
            i = if (i in open) i + 1 else ends[i]
        }
        return shown
    }

    /** What is unfolded at first: the way to the [current] entry, and a single entry that everything else is under (often the document's title). */
    fun openAtFirst(current: Int?): Set<Int> {
        val path = current?.let { above(it) }.orEmpty().toSet()
        return if (entries.isNotEmpty() && ends[0] == entries.size && hasMore(0)) path + 0 else path
    }

    /** The entry the place [spot] is in: the last one to begin before it, by its place, not by its order; of several that begin at one place, a chapter and its first section or sections that name only a page, the last of them. Null before the first one. */
    fun at(spot: Spot): Int? {
        val here = spot.position + SAME
        var best = -1
        var bestAt = -1.0
        entries.forEachIndexed { i, entry ->
            val at = entry.target?.position ?: return@forEachIndexed
            if (at <= here && at >= bestAt - SAME) {
                best = i
                bestAt = maxOf(at, bestAt)
            }
        }
        return best.takeIf { it >= 0 }
    }

    /** The entry being read: by the reading [line], but right after a jump the entry that begins where it was [asked] to go, though the next one may already be on the screen. At the document's end the place asked for may be below the line. */
    fun current(asked: Spot?, line: Spot?): Int? {
        val stays = asked != null && (line == null || line.position < asked.position || entries.any { it.target != null && abs(it.target.position - asked.position) <= SAME })
        return (if (stays) asked else line)?.let(::at)
    }

    companion object {
        val NONE = Contents(emptyList())

        // What is taken from a file
        const val MOST_ENTRIES = 20_000
        const val LONGEST_TITLE = 500

        /** The title of an entry that has none, but others under it. */
        const val NO_TITLE = "…"
        private const val SAME = 1e-4
    }
}
