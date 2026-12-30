package sh.hnet.reader.djvu

/**
 * The pages of a document needed last, taken apart: a page is painted in many pieces, and taking it apart lasts longer than painting one of them. Used by one thread at a time.
 *
 * @param limit About how many bytes of them are kept; the page needed now is, however large
 */
class DecodedPages(private val decoder: PageDecoder, private val limit: Long) {
    private var painter = PagePainter()

    /** By their numbers, the one needed last at the end. */
    private val pages = LinkedHashMap<Int, PageLayers>(8, 0.75f, true)

    /** The page there was too little memory for the last time. */
    private var lacking: Int? = null

    /** The pages in memory. */
    internal val held: Set<Int> get() = pages.keys.toSet()

    /** Takes one more step towards the whole of a [page], the first being to take it apart; false when there is none left. Throws when nothing of the page can be read. */
    fun refine(page: Int): Boolean {
        val layers = pages[page]
        if (layers == null) {
            layers(page)
            return true
        }
        val goesOn = try {
            layers.refine()
        } catch (e: OutOfMemoryError) {
            // Left half way, the page would go wrong from here on: begun anew, with the memory of the others if there are any
            val isAlone = pages.size == 1
            pages.clear()
            if (isAlone) throw e
            return true
        }
        makeRoom(page)
        return goesOn
    }

    /** Paints a part of a [page] as [PagePainter.paint] does, from what there is of it: of a page not [refine]d the first pieces, enough for a small picture. */
    fun paint(page: Int, into: IntArray, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        val layers = layers(page)
        try {
            painter.paint(layers, into, wide, high, pageWidth, pageHeight, left, top)
        } catch (e: OutOfMemoryError) {
            if (pages.size == 1) throw e
            pages.keys.retainAll(setOf(page))
            painter.paint(layers, into, wide, high, pageWidth, pageHeight, left, top)
        }
        makeRoom(page)
    }

    /** Gives all the memory back; the pages are taken apart again when they are needed. */
    fun clear() {
        pages.clear()
        painter = PagePainter()
    }

    private fun layers(page: Int): PageLayers = pages[page] ?: decode(page).also {
        if (it.isUnreadable) throw if (it.isShort) OutOfMemoryError("No memory for page ${page + 1}") else DjvuFormatException("Nothing on page ${page + 1} can be read")
        pages[page] = it
        makeRoom(page)
    }

    private fun decode(page: Int): PageLayers {
        var layers = decoder.decode(page)
        if (layers.isShort && pages.isNotEmpty()) {
            // Once more with the memory of the others
            pages.clear()
            layers = decoder.decode(page)
        }
        if (!layers.isShort) lacking = null else if (lacking != page) {
            // The app may have more to give back; only the next time a page without some part is better than none
            lacking = page
            throw OutOfMemoryError("No memory for all of page ${page + 1}")
        }
        return layers
    }

    /** Lets go of the pages not needed for the longest time. */
    private fun makeRoom(page: Int) {
        var bytes = pages.values.sumOf { it.bytes }
        val oldest = pages.entries.iterator()
        while (bytes > limit && oldest.hasNext()) {
            val (number, layers) = oldest.next()
            if (number == page) continue
            bytes -= layers.bytes
            oldest.remove()
        }
    }
}
