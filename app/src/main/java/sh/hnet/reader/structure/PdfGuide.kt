package sh.hnet.reader.structure

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.ContentsEntry
import sh.hnet.reader.pages.LinkTarget
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.structure.PdfStructure.Companion.attempt

/**
 * What leads around a document (LOGIKA §5c): its table of contents and the links on its pages. The system gives no contents, and of the links only some: not those that have a destination without an action, nor those that lead to a whole page. Whatever is damaged is left out. For one thread at a time, as [structure].
 */
class PdfGuide(private val structure: PdfStructure) {
    /** A page: its [entry] in the tree, the part of it that is seen, and by how many quarters it is turned clockwise. */
    private class Page(val entry: PdfObject, val left: Double, val bottom: Double, val width: Double, val height: Double, val quarters: Int, val resources: PdfObject?)

    /** What a page has from the nodes over it, unless it has its own. */
    private class Inherited(val media: PdfObject?, val crop: PdfObject?, val turn: PdfObject?, val resources: PdfObject?) {
        fun with(node: PdfDictionary) = Inherited(node["MediaBox"] ?: media, node["CropBox"] ?: crop, node["Rotate"] ?: turn, node["Resources"] ?: resources)
    }

    private val root = structure.root

    // By the number of the page's object
    private val numbers = HashMap<Int, Int>()
    private val pages: List<Page> by lazy(LazyThreadSafetyMode.NONE) { readPages() }
    private val names: Map<String, PdfObject> by lazy(LazyThreadSafetyMode.NONE) { readNames() }

    /** The older way of naming places. */
    private val oldNames: PdfDictionary? by lazy(LazyThreadSafetyMode.NONE) { dictionary(root?.get("Dests")) }

    private fun resolve(value: PdfObject?): PdfObject? = attempt { structure.resolve(value) }

    private fun dictionary(value: PdfObject?): PdfDictionary? = resolve(value) as? PdfDictionary

    private fun array(value: PdfObject?): List<PdfObject>? = (resolve(value) as? PdfArray)?.items

    private fun number(value: PdfObject?): Double? = (resolve(value) as? PdfNumber)?.value

    private fun name(value: PdfObject?): String? = (resolve(value) as? PdfName)?.value

    // The pages

    private fun readPages(): List<Page> {
        val pages = ArrayList<Page>()
        val seen = HashSet<Int>()

        fun walk(entry: PdfObject, above: Inherited, depth: Int) {
            if (pages.size >= MOST_PAGES) return
            val node = dictionary(entry)
            val inherited = node?.let(above::with) ?: above
            val kids = node?.get("Kids")
            if (kids == null) {
                // Also one that can't be read: the system counts it too
                (entry as? PdfReference)?.let { numbers.putIfAbsent(it.number, pages.size) }
                pages += page(entry, inherited)
            } else if (depth < MOST_DEPTH && (entry !is PdfReference || seen.add(entry.number))) {
                array(kids)?.forEach { walk(it, inherited, depth + 1) }
            }
        }
        root?.get("Pages")?.let { walk(it, Inherited(null, null, null, null), 0) }
        return pages
    }

    private fun page(entry: PdfObject, inherited: Inherited): Page {
        val media = box(inherited.media) ?: LETTER
        val crop = box(inherited.crop)
        // As the system cuts it: what the crop leaves of the paper
        val seen = crop?.let { doubleArrayOf(maxOf(it[0], media[0]), maxOf(it[1], media[1]), minOf(it[2], media[2]), minOf(it[3], media[3])) }?.takeIf { it[2] > it[0] && it[3] > it[1] } ?: media
        val quarters = Math.floorMod((number(inherited.turn) ?: 0.0).toInt() / 90, 4)
        return Page(entry, seen[0], seen[1], seen[2] - seen[0], seen[3] - seen[1], quarters, inherited.resources)
    }

    /** Left, bottom, right and top, whichever corners the file names; null when it is no box, or an empty one. */
    private fun box(value: PdfObject?): DoubleArray? {
        val sides = array(value)?.take(4)?.mapNotNull(::number)?.takeIf { it.size == 4 } ?: return null
        return doubleArrayOf(minOf(sides[0], sides[2]), minOf(sides[1], sides[3]), maxOf(sides[0], sides[2]), maxOf(sides[1], sides[3])).takeIf { it[2] > it[0] && it[3] > it[1] }
    }

    /** A point of the page's own coordinates as it is seen: across and down, from 0 to 1. What a turned page doesn't get from a missing coordinate is null. */
    private fun Page.seen(x: Double?, y: Double?): Pair<Double?, Double?> {
        val right = x?.let { ((it - left) / width).coerceIn(0.0, 1.0) }
        val up = y?.let { ((it - bottom) / height).coerceIn(0.0, 1.0) }
        return when (quarters) {
            0 -> right to up?.let { 1 - it }
            1 -> up to right
            2 -> right?.let { 1 - it } to up
            else -> up?.let { 1 - it } to right?.let { 1 - it }
        }
    }

    // Destinations

    /** Named places: a tree of pairs. All of it is read, so its limits, which some files have wrong, don't matter. */
    private fun readNames(): Map<String, PdfObject> {
        val names = HashMap<String, PdfObject>()
        val seen = HashSet<Int>()

        fun walk(entry: PdfObject?, depth: Int) {
            if (depth > MOST_DEPTH || names.size > MOST_NAMES || entry is PdfReference && !seen.add(entry.number)) return
            val node = dictionary(entry) ?: return
            array(node["Names"])?.chunked(2)?.forEach { pair -> if (pair.size == 2) (resolve(pair[0]) as? PdfString)?.let { names.putIfAbsent(it.key, pair[1]) } }
            array(node["Kids"])?.forEach { walk(it, depth + 1) }
        }
        walk(dictionary(root?.get("Names"))?.get("Dests"), 0)
        return names
    }

    private val PdfString.key: String get() = String(bytes, Charsets.ISO_8859_1)

    private fun spot(destination: PdfObject?, steps: Int = 0): Spot? {
        if (steps > MOST_DEPTH) return null
        return when (val value = resolve(destination)) {
            is PdfArray -> explicit(value.items)
            is PdfDictionary -> value["D"]?.let { spot(it, steps + 1) }
            is PdfString -> (names[value.key] ?: oldNames?.get(String(value.bytes, Charsets.UTF_8)))?.let { spot(it, steps + 1) }
            is PdfName -> (oldNames?.get(value.value) ?: names[String(value.value.toByteArray(), Charsets.ISO_8859_1)])?.let { spot(it, steps + 1) }
            else -> null
        }
    }

    /** A page and how it is to be shown; of that only the place on it counts, the zoom stays the reader's. */
    private fun explicit(items: List<PdfObject>): Spot? {
        // Read first: it fills the numbers
        val all = pages
        val index = when (val page = items.firstOrNull()) {
            is PdfReference -> numbers[page.number]
            is PdfNumber -> page.value.toInt()
            else -> null
        }?.takeIf { it in all.indices } ?: return null
        val (x, y) = when (name(items.getOrNull(1))) {
            "XYZ" -> number(items.getOrNull(2)) to number(items.getOrNull(3))
            "FitH", "FitBH" -> null to number(items.getOrNull(2))
            "FitV", "FitBV" -> number(items.getOrNull(2)) to null
            "FitR" -> number(items.getOrNull(2)) to number(items.getOrNull(5))
            else -> null to null
        }
        val (across, down) = all[index].seen(x, y)
        // The very edge is what programs write when they mean nothing by it
        return Spot(index, down ?: 0.0, across?.takeIf { it > 0 && it < 1 })
    }

    // The contents

    /** Lets others in on the same thread now and then ([yield]): in a big document it takes a while, and a link is waited for. */
    suspend fun contents(): Contents {
        yield()
        val entries = ArrayList<ContentsEntry>()
        val seen = HashSet<Int>()

        suspend fun walk(first: PdfObject?, level: Int) {
            var next = first
            while (next != null && entries.size < MOST_ENTRIES) {
                if (entries.size % ENTRIES_AT_ONCE == 0) yield()
                if (next is PdfReference && !seen.add(next.number)) return
                val item = dictionary(next) ?: return
                val title = (resolve(item["Title"]) as? PdfString)?.let { PdfTexts.text(it.bytes) }?.take(LONGEST_TITLE)
                val at = entries.size
                entries += ContentsEntry(title ?: NO_TITLE, level, (attempt { target(item, page = null) } as? LinkTarget.Inside)?.spot)
                if (level < MOST_DEPTH - 1) walk(item["First"], level + 1)
                // Neither a name nor anything under it: nothing to show
                if (title == null && entries.size == at + 1) entries.removeAt(at)
                next = item["Next"]
            }
        }
        attempt { walk(dictionary(root?.get("Outlines"))?.get("First"), 0) }
        // The end of the coroutine is an exception too, and nothing to go on after
        currentCoroutineContext().ensureActive()
        return Contents(entries)
    }

    // The links

    fun links(page: Int): List<PageLink> {
        val shown = pages.getOrNull(page) ?: return emptyList()
        val annotations = array(dictionary(shown.entry)?.get("Annots")) ?: return emptyList()
        return annotations.take(MOST_LINKS).mapNotNull { attempt { link(it, shown, page) } }
    }

    private fun link(value: PdfObject, page: Page, index: Int): PageLink? {
        val link = dictionary(value)?.takeIf { name(it["Subtype"]) == "Link" } ?: return null
        // Neither one that is hidden nor one only for paper
        if ((number(link["F"]) ?: 0.0).toInt() and HIDDEN != 0) return null
        val whole = box(link["Rect"]) ?: return null
        val target = target(link, index) ?: return null
        // What was cropped off isn't there to be tapped
        val boxes = (lines(link, whole) ?: listOf(whole)).filter { page.shows(it) }.takeIf { it.isNotEmpty() } ?: return null
        return PageLink(boxes.map { page.seen(it) }, target)
    }

    /** The boxes of a link that runs over several lines; null when the file gives none, or some that don't lie in the [whole] of it. */
    private fun lines(link: PdfDictionary, whole: DoubleArray): List<DoubleArray>? {
        val points = array(link["QuadPoints"])?.take(8 * MOST_LINES)?.map { number(it) ?: return null } ?: return null
        val boxes = points.chunked(8).filter { it.size == 8 }.map { quad ->
            val across = quad.filterIndexed { i, _ -> i % 2 == 0 }
            val up = quad.filterIndexed { i, _ -> i % 2 == 1 }
            doubleArrayOf(across.min(), up.min(), across.max(), up.max())
        }
        return boxes.takeIf { all -> all.isNotEmpty() && all.all { it[2] > it[0] && it[3] > it[1] && it[0] >= whole[0] - 1 && it[1] >= whole[1] - 1 && it[2] <= whole[2] + 1 && it[3] <= whole[3] + 1 } }
    }

    private fun Page.shows(box: DoubleArray): Boolean = box[0] < left + width && box[2] > left && box[1] < bottom + height && box[3] > bottom

    private fun Page.seen(box: DoubleArray): PageBox {
        val (x0, y0) = seen(box[0], box[1])
        val (x1, y1) = seen(box[2], box[3])
        return PageBox(minOf(x0!!, x1!!), minOf(y0!!, y1!!), maxOf(x0, x1), maxOf(y0, y1))
    }

    // The pictures

    /** Where pictures lie on a page as it is seen: photos, drawings kept as pictures, scans. None when its orders can't be read. */
    fun pictures(page: Int): List<PageBox> {
        val shown = pages.getOrNull(page) ?: return emptyList()
        return attempt { PictureFinder(::resolve, structure::content).find(dictionary(shown.entry)?.get("Contents"), shown.resources) }.orEmpty().filter { shown.shows(it) }.map { shown.seen(it) }
    }

    /** Where a link on [page], or an entry of the contents, leads; null when that isn't said, or isn't there. */
    private fun target(owner: PdfDictionary, page: Int?): LinkTarget? {
        fun inside(destination: PdfObject?) = spot(destination)?.let { LinkTarget.Inside(it) }
        resolve(owner["Dest"])?.takeIf { it != PdfNull }?.let { return inside(it) }
        val action = dictionary(owner["A"]) ?: return null
        return when (name(action["S"])) {
            "GoTo" -> inside(action["D"])
            "URI" -> (resolve(action["URI"]) as? PdfString)?.let { LinkTarget.Address(PdfTexts.address(it.bytes)) }
            "Named" -> when (name(action["N"])) {
                "FirstPage" -> 0
                "LastPage" -> pages.lastIndex
                "NextPage" -> page?.plus(1)
                "PrevPage" -> page?.minus(1)
                else -> null
            }?.takeIf { it in pages.indices }?.let { LinkTarget.Inside(Spot(it)) }
            null -> null
            else -> LinkTarget.NotSupported
        }
    }

    private companion object {
        const val MOST_DEPTH = 32
        const val MOST_PAGES = 200_000
        const val MOST_NAMES = 200_000
        const val MOST_ENTRIES = 20_000
        const val ENTRIES_AT_ONCE = 32
        const val MOST_LINKS = 5_000
        const val MOST_LINES = 64
        const val LONGEST_TITLE = 500
        const val NO_TITLE = "…"

        /** The flags of an annotation that isn't on the screen: hidden, not for viewing. */
        const val HIDDEN = 0b100010

        /** What a page without a size counts as, for the system too. */
        val LETTER = doubleArrayOf(0.0, 0.0, 612.0, 792.0)
    }
}
