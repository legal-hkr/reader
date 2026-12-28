package sh.hnet.reader.pages

/**
 * The pages one under another, in widths of what is shown of them (every page is as wide as the view): how high each one is and where it starts, without the gaps. A page whose size hasn't been read yet counts as the first one. With [margins] only a part of each page is shown ([window]); everything else, a place, a link, a word, is still counted on the whole page (LOGIKA §5h, M6). Immutable: sizes read later make a new layout.
 *
 * @param prints Where there is anything on the pages looked at so far, null for a blank one
 */
class PageLayout private constructor(private val ratios: DoubleArray, private val known: BooleanArray, private val margins: Margins? = null, private val prints: Map<Int, PageBox?> = emptyMap()) {
    val count: Int get() = ratios.size

    private val windows = margins?.let { margins -> Array(ratios.size) { margins.window(it, ratios[it], prints[it]) } }

    private val tops = DoubleArray(ratios.size + 1).also { tops -> for (page in ratios.indices) tops[page + 1] = tops[page] + high(page) }

    /** Height of the whole page for a width of 1. */
    fun ratio(page: Int): Double = ratios[page]

    /** What is shown of the page, in fractions of its size. */
    fun window(page: Int): PageBox = windows?.get(page) ?: Margins.WHOLE

    /** Whether something of the page isn't shown. */
    fun isCropped(page: Int): Boolean = window(page) != Margins.WHOLE

    /** Height of what is shown of the page when that is 1 wide, [wide] how wide the whole page is then. */
    fun high(page: Int): Double = window(page).let { (it.bottom - it.top) * ratios[page] / (it.right - it.left) }

    fun wide(page: Int): Double = window(page).let { 1 / (it.right - it.left) }

    /** Where the page starts; for [count], where the last one ends. */
    fun top(page: Int): Double = tops[page]

    fun isKnown(page: Int): Boolean = known[page]

    /** Whether it is certain that nothing on the page is cut: only then it may be drawn (M4). */
    fun isChecked(page: Int): Boolean = margins == null || page in prints

    // From a part of what is shown to one of the whole page, and back. Past 1 it is the gap under the page

    /** The edges of what is shown are those of the page: its top stays the top when more or less of it is shown. */
    fun down(page: Int, shown: Double): Double = when {
        shown < EDGE -> 0.0
        shown > 1 -> shown
        shown > 1 - EDGE -> 1.0
        else -> window(page).let { it.top + shown * (it.bottom - it.top) }
    }

    /** What is cropped at the top or the bottom counts as the edge. */
    fun shownDown(page: Int, down: Double): Double = if (down > 1) down else window(page).let { ((down - it.top) / (it.bottom - it.top)).coerceIn(0.0, 1.0) }

    fun across(page: Int, shown: Double): Double = window(page).let { it.left + shown * (it.right - it.left) }

    fun shownAcross(page: Int, across: Double): Double = window(page).let { (across - it.left) / (it.right - it.left) }

    /** This layout with the sizes of more pages (height by width). */
    fun with(sizes: Map<Int, Double>): PageLayout {
        val nextRatios = ratios.copyOf()
        val nextKnown = known.copyOf()
        sizes.forEach { (page, ratio) ->
            nextRatios[page] = ratio
            nextKnown[page] = true
        }
        return PageLayout(nextRatios, nextKnown, margins, prints)
    }

    /** This layout with its pages cropped to [margins], or whole when they are null; [prints] of the pages looked at so far. */
    fun cropped(margins: Margins?, prints: Map<Int, PageBox?>): PageLayout = PageLayout(ratios, known, margins, if (margins == null) emptyMap() else HashMap(prints))

    companion object {
        private const val EDGE = 1e-9

        /** A document of [count] pages of which only the first one's size is known. */
        fun of(count: Int, firstRatio: Double): PageLayout {
            require(count > 0) { "A document has at least one page" }
            return PageLayout(DoubleArray(count) { firstRatio }, BooleanArray(count) { it == 0 })
        }
    }
}
