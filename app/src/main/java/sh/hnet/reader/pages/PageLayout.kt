package sh.hnet.reader.pages

/**
 * The pages one under another, in widths of a page (every page is as wide as the view): how high each one is and where it starts, without the gaps. A page whose size hasn't been read yet counts as the first one. Immutable: sizes read later make a new layout.
 */
class PageLayout private constructor(private val ratios: DoubleArray, private val known: BooleanArray) {
    val count: Int get() = ratios.size

    private val tops = DoubleArray(ratios.size + 1).also { tops -> ratios.forEachIndexed { i, ratio -> tops[i + 1] = tops[i] + ratio } }

    /** Height of the page for a width of 1. */
    fun ratio(page: Int): Double = ratios[page]

    /** Where the page starts; for [count], where the last one ends. */
    fun top(page: Int): Double = tops[page]

    fun isKnown(page: Int): Boolean = known[page]

    /** This layout with the sizes of more pages (height by width). */
    fun with(sizes: Map<Int, Double>): PageLayout {
        val nextRatios = ratios.copyOf()
        val nextKnown = known.copyOf()
        sizes.forEach { (page, ratio) ->
            nextRatios[page] = ratio
            nextKnown[page] = true
        }
        return PageLayout(nextRatios, nextKnown)
    }

    companion object {
        /** A document of [count] pages of which only the first one's size is known. */
        fun of(count: Int, firstRatio: Double): PageLayout {
            require(count > 0) { "A document has at least one page" }
            return PageLayout(DoubleArray(count) { firstRatio }, BooleanArray(count) { it == 0 })
        }
    }
}
