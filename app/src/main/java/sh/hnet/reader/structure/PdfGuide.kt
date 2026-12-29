package sh.hnet.reader.structure

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.ContentsEntry
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.LinkTarget
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.structure.PdfStructure.Companion.attempt

/**
 * What leads around a document (LOGIKA §5c): its table of contents and the links on its pages. The system gives no contents, and of the links only some: not those that have a destination without an action, nor those that lead to a whole page. Whatever is damaged is left out. For one thread at a time, as [structure].
 */
class PdfGuide(private val structure: PdfStructure) {
    /** What a page has from the nodes over it, unless it has its own. */
    private class Inherited(val media: PdfObject?, val crop: PdfObject?, val turn: PdfObject?, val resources: PdfObject?) {
        fun with(node: PdfDictionary) = Inherited(node["MediaBox"] ?: media, node["CropBox"] ?: crop, node["Rotate"] ?: turn, node["Resources"] ?: resources)
    }

    private val root = structure.root

    // By the number of the page's object
    private val numbers = HashMap<Int, Int>()
    val pages: List<PdfPage> by lazy(LazyThreadSafetyMode.NONE) { readPages() }
    private val names: Map<String, PdfObject> by lazy(LazyThreadSafetyMode.NONE) { readNames() }

    /** The older way of naming places. */
    private val oldNames: PdfDictionary? by lazy(LazyThreadSafetyMode.NONE) { dictionary(root?.get("Dests")) }

    private fun resolve(value: PdfObject?): PdfObject? = attempt { structure.resolve(value) }

    private fun dictionary(value: PdfObject?): PdfDictionary? = resolve(value) as? PdfDictionary

    private fun array(value: PdfObject?): List<PdfObject>? = (resolve(value) as? PdfArray)?.items

    private fun number(value: PdfObject?): Double? = (resolve(value) as? PdfNumber)?.value

    private fun name(value: PdfObject?): String? = (resolve(value) as? PdfName)?.value

    // The pages

    private fun readPages(): List<PdfPage> {
        val pages = ArrayList<PdfPage>()
        val seen = HashSet<Int>()
        // Not every entry is an object of its own: lists that hold themselves grow with each level
        var left = MOST_STEPS

        fun walk(entry: PdfObject, above: Inherited, depth: Int) {
            if (pages.size >= MOST_PAGES || --left < 0) return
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

    private fun page(entry: PdfObject, inherited: Inherited): PdfPage {
        val media = box(inherited.media) ?: LETTER
        val crop = box(inherited.crop)
        // As the system cuts it: what the crop leaves of the paper
        val seen = crop?.let { doubleArrayOf(maxOf(it[0], media[0]), maxOf(it[1], media[1]), minOf(it[2], media[2]), minOf(it[3], media[3])) }?.takeIf { it[2] > it[0] && it[3] > it[1] } ?: media
        val quarters = Math.floorMod((number(inherited.turn) ?: 0.0).toInt() / 90, 4)
        return PdfPage(entry, seen[0], seen[1], seen[2] - seen[0], seen[3] - seen[1], quarters, inherited.resources)
    }

    /** Left, bottom, right and top, whichever corners the file names; null when it is no box, or an empty one. */
    private fun box(value: PdfObject?): DoubleArray? {
        val sides = array(value)?.take(4)?.mapNotNull(::number)?.takeIf { it.size == 4 } ?: return null
        return doubleArrayOf(minOf(sides[0], sides[2]), minOf(sides[1], sides[3]), maxOf(sides[0], sides[2]), maxOf(sides[1], sides[3])).takeIf { it[2] > it[0] && it[3] > it[1] }
    }

    // Destinations

    /** Named places: a tree of pairs. All of it is read, so its limits, which some files have wrong, don't matter. */
    private fun readNames(): Map<String, PdfObject> {
        val names = HashMap<String, PdfObject>()
        val seen = HashSet<Int>()
        // As with the pages
        var left = MOST_STEPS

        fun walk(entry: PdfObject?, depth: Int) {
            if (depth > MOST_DEPTH || names.size > MOST_NAMES || --left < 0 || entry is PdfReference && !seen.add(entry.number)) return
            val node = dictionary(entry) ?: return
            array(node["Names"])?.also { left -= it.size }?.chunked(2)?.forEach { pair -> if (pair.size == 2) (resolve(pair[0]) as? PdfString)?.let { names.putIfAbsent(it.key, pair[1]) } }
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

    private fun link(value: PdfObject, page: PdfPage, index: Int): PageLink? {
        val link = dictionary(value)?.takeIf { name(it["Subtype"]) == "Link" } ?: return null
        // Neither one that is hidden nor one only for paper
        if ((number(link["F"]) ?: 0.0).toInt() and HIDDEN != 0) return null
        val whole = box(link["Rect"]) ?: return null
        val target = target(link, index) ?: return null
        // What was cropped off isn't there to be tapped
        val boxes = (lines(link, whole) ?: listOf(whole)).filter { page.shows(it) }.takeIf { it.isNotEmpty() } ?: return null
        return PageLink(boxes.map { page.seen(it) }, target)
    }

    /** The boxes of a link or a highlight that runs over several lines; null when the file gives none, or some that don't lie in the [whole] of it. */
    private fun lines(link: PdfDictionary, whole: DoubleArray, most: Int = MOST_LINES): List<DoubleArray>? {
        val points = array(link["QuadPoints"])?.take(8 * most)?.map { number(it) ?: return null } ?: return null
        val boxes = points.chunked(8).filter { it.size == 8 }.map { quad ->
            val across = quad.filterIndexed { i, _ -> i % 2 == 0 }
            val up = quad.filterIndexed { i, _ -> i % 2 == 1 }
            doubleArrayOf(across.min(), up.min(), across.max(), up.max())
        }
        return boxes.takeIf { all -> all.isNotEmpty() && all.all { it[2] > it[0] && it[3] > it[1] && it[0] >= whole[0] - 1 && it[1] >= whole[1] - 1 && it[2] <= whole[2] + 1 && it[3] <= whole[3] + 1 } }
    }

    // The annotations

    fun annotated(page: Int): AnnotatedPage? = pages.getOrNull(page)?.let { AnnotatedPage(it.seenWidth, it.seenHeight, annotations(page)) }

    /** The annotations on a page as it is seen, those of this app and of others, that can be seen there; only the kinds the app shows or changes. */
    fun annotations(page: Int): List<PageAnnotation> {
        val shown = pages.getOrNull(page) ?: return emptyList()
        val annotations = array(dictionary(shown.entry)?.get("Annots")) ?: return emptyList()
        room = MOST_PARTS
        val answered = annotations.mapNotNullTo(HashSet()) { attempt { (dictionary(it)?.get("IRT") as? PdfReference)?.number } }
        // From the end, where this app's own stand: if there is no room for all, others are left out
        return annotations.indices.reversed().mapNotNull { place -> annotations[place].let { attempt { annotation(it, shown, place, it is PdfReference && it.number in answered) } } }.asReversed()
    }

    // How many more boxes and points the annotations of the page being read may have: many can share one long list
    private var room = 0

    private fun annotation(value: PdfObject, page: PdfPage, place: Int, isAnswered: Boolean): PageAnnotation? {
        val entry = dictionary(value) ?: return null
        val kind = name(entry["Subtype"]).takeIf { it in KINDS } ?: return null
        if ((number(entry["F"]) ?: 0.0).toInt() and HIDDEN != 0) return null
        val whole = box(entry["Rect"]) ?: return null
        // Each counts, also one without boxes or points of its own
        if (room-- <= 0) return null
        val canChange = value is PdfReference
        val opacity = (number(entry["CA"]) ?: 1.0).coerceIn(0.0, 1.0)
        if (kind == "Ink" || kind == "Stamp") {
            if (!page.shows(whole)) return null
            val width = width(entry)
            val lines = if (room > 0) inkLines(entry) else null
            room -= lines?.sumOf { it.size } ?: 0
            // On a page of next to no size a point may be infinitely far
            val seen = lines?.map { line -> line.map { (x, y) -> page.point(x, y) } }?.takeIf { all -> all.all { line -> line.all { it.x.isFinite() && it.y.isFinite() } } }
            // A stamp with lines is this app's; one another program has moved or stretched no longer lies where they do, and is a stamp like any other
            if (lines != null && seen != null && (kind == "Ink" || whole.isAround(lines, width))) return PageDrawing(place, seen, color(entry["C"]) ?: 0, width, opacity, isInk = kind == "Ink", canChange)
            return if (kind == "Stamp") PageMark(place, PageMark.Kind.STAMP, listOf(page.seen(whole)), emptyList(), 0, opacity, canChange) else null
        }
        if (kind == "FreeText") {
            if (!page.shows(whole)) return null
            return text(entry, whole, page, place, canChange) ?: PageMark(place, PageMark.Kind.TEXT, listOf(page.seen(whole)), emptyList(), 0, opacity, canChange)
        }
        val boxes = (lines(entry, whole, MOST_MARKED) ?: listOf(whole)).also { room -= it.size }.filter { page.shows(it) }.takeIf { it.isNotEmpty() }?.map { page.seen(it) } ?: return null
        val color = color(entry["C"])
        if (kind != "Highlight") return PageMark(place, if (kind == "Underline") PageMark.Kind.UNDERLINE else PageMark.Kind.STRIKE_OUT, boxes, textLines(entry, whole, page, isUnder = kind == "Underline"), color ?: 0, opacity, canChange)
        return PageHighlight(place, boxes, color, canChange, hasNote = isAnswered || (resolve(entry["Contents"]) as? PdfString)?.bytes?.isNotEmpty() == true)
    }

    /** A text of this app; null when it is another program's, or that one has made it another. */
    private fun text(entry: PdfDictionary, whole: DoubleArray, page: PdfPage, place: Int, canChange: Boolean): PageText? {
        val (one, other) = page.point(whole[0], whole[1]) to page.point(whole[2], whole[3])
        val box = PageBox(minOf(one.x, other.x), minOf(one.y, other.y), maxOf(one.x, other.x), maxOf(one.y, other.y))
        val written = (resolve(entry["DA"]) as? PdfString)?.let { String(it.bytes, Charsets.ISO_8859_1).trim().split(SPACE) }.orEmpty()
        val at = written.indexOf("rg")
        val ink = if (at < 3) null else color(PdfArray(written.subList(at - 3, at).map { PdfNumber(it.toDoubleOrNull() ?: return null) }))
        val shape = textShape(array(entry[TEXT_SHAPE])?.map(::resolve), box.width * page.seenWidth, box.height * page.seenHeight, ink, hasBackground = array(entry["C"])?.isNotEmpty() == true) ?: return null
        val text = (resolve(entry["Contents"]) as? PdfString)?.let { PdfTexts.lines(it.bytes) }?.takeIf { it.isNotBlank() } ?: return null
        return PageText(place, box, text, shape, canChange)
    }

    /** The object that draws the annotation at [place] of a [page]; null when it is none of its own. */
    fun lookOf(page: Int, place: Int): Int? = attempt { ((dictionary(dictionary(array(dictionary(pages.getOrNull(page)?.entry)?.get("Annots"))?.getOrNull(place))?.get("AP"))?.get("N")) as? PdfReference)?.number }

    /** The lines under a text or through it: they go as the text does, which may be turned. */
    private fun textLines(entry: PdfDictionary, whole: DoubleArray, page: PdfPage, isUnder: Boolean): List<PageMark.Line> {
        val (left, bottom, right, top) = whole
        // As with the boxes: corners that don't lie in the annotation are of no use
        val quads = if (lines(entry, whole, MOST_MARKED) == null) emptyList() else array(entry["QuadPoints"]).orEmpty().take(8 * MOST_MARKED).map { number(it) ?: 0.0 }.chunked(8).filter { it.size == 8 }
        return quads.ifEmpty { listOf(listOf(left, top, right, top, left, bottom, right, bottom)) }.map { quad ->
            val (a, b, c, d) = quad.chunked(2).map { (x, y) -> InkPoint(x, y) }
            // Most programs name the corners as one writes, the upper two and then the lower two; the standard has them go around from the lower left one
            val goesAround = (b.x - a.x) * (d.x - c.x) + (b.y - a.y) * (d.y - c.y) < 0
            val (upper, lower) = if (goesAround) (d to c) to (a to b) else (a to b) to (c to d)
            val height = hypot(upper.first.x - lower.first.x, upper.first.y - lower.first.y)
            val up = if (isUnder) TEXT_LINE else 0.5
            fun at(low: InkPoint, high: InkPoint) = page.point(low.x + (high.x - low.x) * up, low.y + (high.y - low.y) * up)
            PageMark.Line(at(lower.first, upper.first), at(lower.second, upper.second), TEXT_LINE * height)
        }
    }

    /** How thick an annotation's lines are, in points. */
    private fun width(entry: PdfDictionary): Double = (dictionary(entry["BS"])?.let { number(it["W"]) } ?: array(entry["Border"])?.getOrNull(2)?.let(::number) ?: 1.0).coerceIn(0.0, MOST_WIDTH)

    /** The points of a drawing's lines, in the page's own coordinates; null when it has none, or too many to be drawn with each frame. */
    private fun inkLines(entry: PdfDictionary): List<List<Pair<Double, Double>>>? {
        var left = MOST_POINTS
        val lines = array(entry["InkList"])?.mapNotNull { line ->
            val numbers = array(line).orEmpty()
            left -= numbers.size / 2
            if (left < 0) return null
            numbers.chunked(2).filter { it.size == 2 }.map { (x, y) -> (number(x) ?: return null) to (number(y) ?: return null) }.also { points -> if (points.any { (x, y) -> abs(x) > FAR || abs(y) > FAR }) return null }.takeIf { it.isNotEmpty() }
        }
        return lines?.takeIf { it.isNotEmpty() }
    }

    private fun DoubleArray.isAround(lines: List<List<Pair<Double, Double>>>, width: Double): Boolean {
        val points = lines.flatten()
        val sides = doubleArrayOf(points.minOf { it.first } - width / 2, points.minOf { it.second } - width / 2, points.maxOf { it.first } + width / 2, points.maxOf { it.second } + width / 2)
        return indices.all { abs(this[it] - sides[it]) <= 1 }
    }

    /** 0xRRGGBB; null when none is named. */
    private fun color(value: PdfObject?): Int? {
        val parts = array(value)?.map { (number(it) ?: return null).coerceIn(0.0, 1.0) } ?: return null
        val (red, green, blue) = when (parts.size) {
            1 -> List(3) { parts[0] }
            3 -> parts
            4 -> parts.take(3).map { (1 - it) * (1 - parts[3]) }
            else -> return null
        }
        return listOf(red, green, blue).fold(0) { color, part -> color shl 8 or (part * 255).roundToInt() }
    }

    /** How many annotations a page has, of every kind. */
    fun annotationCount(page: Int): Int = array(dictionary(pages.getOrNull(page)?.entry)?.get("Annots"))?.size ?: 0

    /** Whether anybody has signed the document: a field for a signature may also stand empty. */
    fun isSigned(): Boolean {
        val seen = HashSet<Int>()
        // As with the pages
        var left = MOST_STEPS
        fun signed(entry: PdfObject, inherited: String?, depth: Int): Boolean {
            if (depth > MOST_DEPTH || --left < 0 || entry is PdfReference && !seen.add(entry.number)) return false
            val field = dictionary(entry) ?: return false
            val kind = name(field["FT"]) ?: inherited
            return kind == "Sig" && dictionary(field["V"]) != null || array(field["Kids"])?.any { signed(it, kind, depth + 1) } == true
        }
        return array(dictionary(root?.get("AcroForm"))?.get("Fields"))?.any { signed(it, null, 0) } == true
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

        /** Entries looked at in one of the file's trees. */
        const val MOST_STEPS = 1_000_000

        /** The annotations of a page with all their boxes and points. */
        const val MOST_PARTS = 500_000
        const val MOST_ENTRIES = 20_000
        const val ENTRIES_AT_ONCE = 32
        const val MOST_LINKS = 5_000
        const val MOST_LINES = 64

        /** A highlight may lie over a whole page of a table. */
        const val MOST_MARKED = 10_000
        const val MOST_POINTS = 100_000
        const val MOST_WIDTH = 100.0

        /** No page reaches so far, in points. */
        const val FAR = 1_000_000.0

        /** A line under a text or through it, as a part of the text's height. */
        const val TEXT_LINE = 0.06

        /** The annotations the app shows or changes. */
        val KINDS = setOf("Highlight", "Underline", "StrikeOut", "Ink", "Stamp", "FreeText")
        val SPACE = Regex("\\s+")
        const val LONGEST_TITLE = 500
        const val NO_TITLE = "…"

        /** The flags of an annotation that isn't on the screen: hidden, not for viewing. */
        const val HIDDEN = 0b100010

        /** What a page without a size counts as, for the system too. */
        val LETTER = doubleArrayOf(0.0, 0.0, 612.0, 792.0)
    }
}
