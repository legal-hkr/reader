package sh.hnet.reader.pages

/** A place where the search has found something: the index of its first character on the page. */
data class Match(val page: Int, val start: Int)

/**
 * What a search has found so far, numbered from where the reader is (LOGIKA §5g, W3): from character [start] of [page] to the end of the document, then from its beginning. A number is given only once all pages before are searched, so it never changes, in whatever order they come. These numbers are the way to go; what people see is a match's place in the document ([placeOf]).
 */
class Findings(private val pageCount: Int, private val page: Int = 0, private val start: Int = 0) {
    private val found = arrayOfNulls<IntArray>(pageCount)

    // The way begins and ends on the reader's page, with two parts of it. ends[i]: how many matches lie before the ith stretch
    private val stretches = pageCount + 1
    private val ends = IntArray(stretches + 1)
    private var counted = 0

    val size: Int get() = ends[counted]

    /** How many of them stand before the reader's place: they have the last numbers. */
    val before: Int get() = ends[counted] - ends[minOf(counted, pageCount - page)]

    /** Where the match with a [number] stands among those found so far, in the document's order. */
    fun placeOf(number: Int): Int = (number + before) % size

    /** The number of the match at a [place] among those found so far. */
    fun numberAt(place: Int): Int = (place - before).mod(size)

    /** Whether the place of a match won't change any more: all before it are found. */
    fun isPlaced(number: Int): Boolean = counted == stretches || number >= size - before || page == 0 && start == 0

    /** Where the matches on a page begin; null while it isn't searched. */
    fun on(page: Int): IntArray? = found[page]

    fun put(page: Int, starts: IntArray) {
        found[page] = starts
        while (counted < stretches) {
            val part = part(counted) ?: return
            ends[counted + 1] = ends[counted] + part.count()
            counted++
        }
    }

    private fun pageOf(stretch: Int): Int = (page + stretch) % pageCount

    /** Which matches of its page belong to a stretch. */
    private fun part(stretch: Int): IntRange? {
        val starts = found[pageOf(stretch)] ?: return null
        val split = starts.count { it < start }
        return when (stretch) {
            0 -> split until starts.size
            stretches - 1 -> 0 until split
            else -> starts.indices
        }
    }

    operator fun get(number: Int): Match {
        require(number in 0 until size) { "No match $number of $size" }
        var low = 0
        var high = counted - 1
        while (low < high) {
            val middle = (low + high) / 2
            if (ends[middle + 1] > number) high = middle else low = middle + 1
        }
        val page = pageOf(low)
        return Match(page, checkNotNull(found[page])[checkNotNull(part(low)).first + number - ends[low]])
    }

    /** The pages still to be searched, in the order of the numbers. */
    fun missing(): IntArray = (0 until pageCount).map(::pageOf).filter { found[it] == null }.toIntArray()

    /** The same matches numbered from another place. */
    fun from(page: Int, start: Int): Findings = Findings(pageCount, page, start).also { next -> found.forEachIndexed { at, starts -> if (starts != null) next.put(at, starts) } }

    /** What is known already of a narrower search: the pages without a match have none for it either. */
    fun narrowed(page: Int, start: Int): Findings = Findings(pageCount, page, start).also { next -> found.forEachIndexed { at, starts -> if (starts?.isEmpty() == true) next.put(at, starts) } }
}
