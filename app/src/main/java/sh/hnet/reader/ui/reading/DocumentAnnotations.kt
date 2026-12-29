package sh.hnet.reader.ui.reading

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import sh.hnet.reader.annotations.Annotation
import sh.hnet.reader.annotations.AnnotationKey
import sh.hnet.reader.annotations.Drawing
import sh.hnet.reader.annotations.Edits
import sh.hnet.reader.annotations.ForeignMark
import sh.hnet.reader.annotations.Highlight
import sh.hnet.reader.annotations.HighlighterInk
import sh.hnet.reader.annotations.Ink
import sh.hnet.reader.annotations.PageScale
import sh.hnet.reader.annotations.PenInk
import sh.hnet.reader.annotations.PenWidth
import sh.hnet.reader.annotations.Steps
import sh.hnet.reader.annotations.bounds
import sh.hnet.reader.annotations.drawing
import sh.hnet.reader.annotations.erasing
import sh.hnet.reader.annotations.goesOn
import sh.hnet.reader.annotations.linesUnder
import sh.hnet.reader.annotations.marking
import sh.hnet.reader.annotations.movedBy
import sh.hnet.reader.annotations.thinned
import sh.hnet.reader.annotations.without
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.AnnotatedPage
import sh.hnet.reader.structure.PageDrawing
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.structure.PageMark
import sh.hnet.reader.text.Passage

/** An annotation that is in the file. [canChange]: not one that another program made in a way the app doesn't know. [isInPicture]: the system draws it with its page; all others are drawn over it by the app. */
class FileAnnotation(val annotation: Annotation, val canChange: Boolean, val isInPicture: Boolean)

/** A page as the file has it; [width] and [height] in points. */
class FilePage(val width: Double, val height: Double, val annotations: List<FileAnnotation>) {
    companion object {
        fun of(page: Int, found: AnnotatedPage) = FilePage(found.width, found.height, found.annotations.map { one ->
            val key = AnnotationKey(page, one.place)
            when (one) {
                // One without a color is drawn by the system in the highlighter's usual one
                is PageHighlight -> FileAnnotation(Highlight(key, one.lines, one.color ?: HighlighterInk.YELLOW.color, one.hasNote), one.canChange, isInPicture = true)
                is PageDrawing -> FileAnnotation(Drawing(key, one.lines, one.color, one.width, one.opacity, isStraight = one.isInk), one.canChange, isInPicture = !one.isInk)
                is PageMark -> FileAnnotation(ForeignMark(key, one.kind, one.boxes, one.lines, one.color, one.opacity), one.canChange, isInPicture = one.kind == PageMark.Kind.STAMP)
            }
        })
    }
}

/** What one finger does (SPEC §6.12.2). With [SELECT] a tap selects an annotation, what is selected can be dragged, and anywhere else the page moves (the owner, 29 Dec 2026). */
enum class Tool { SELECT, HIGHLIGHTER, PEN, ERASER }

/** What a pointer that has just come down may begin: one of the tools' work, or moving the drawing that is selected. */
enum class Hand { MARK, DRAW, ERASE, MOVE }

/**
 * The annotations of a document while they are changed (SPEC §6.12, LOGIKA §5i, A8). What is new is drawn over the page; what is changed in the file is first taken off the page ([hidden]) and then drawn in the same way. Kept with the document, so it survives a turn. Everything belongs to the main thread.
 */
@Stable
class DocumentAnnotations(private val document: DocumentState, private val scope: CoroutineScope) {
    /** The frame with the tools is open. */
    var isOpen by mutableStateOf(false)
        private set

    /** They go into a copy: the document can't be written over, or the user doesn't want that. */
    var toCopy by mutableStateOf(false)
        private set

    /** The file is being written: nothing changes until it is. */
    var isSaving by mutableStateOf(false)

    var tool by mutableStateOf(Tool.HIGHLIGHTER)
        private set

    var ink by mutableStateOf(HighlighterInk.YELLOW)
    var penInk by mutableStateOf(PenInk.RED)
    var penWidth by mutableStateOf(PenWidth.MEDIUM)

    var steps by mutableStateOf(Steps(Edits()))
        private set

    val edits: Edits get() = steps.now

    /** Whether there is anything to save, a stroke just made too. */
    val isChanged: Boolean get() = !edits.isEmpty || lifted.isNotEmpty()

    val canUndo: Boolean get() = steps.canUndo || lifted.isNotEmpty()

    var selected by mutableStateOf<AnnotationKey?>(null)
        private set

    /** Those in the file that this app has put there; null until they are known. */
    private var own by mutableStateOf<Set<AnnotationKey>?>(null)
    private var finding: Job? = null

    /** Whether there is anything for [clear] to do. */
    val canClear: Boolean get() = own?.let { lifted.isNotEmpty() || edits.clearing(it) != edits } == true

    /** Whether a finger may draw or drag from the very edge of the screen. */
    val takesEdges by derivedStateOf { isOpen && (tool != Tool.SELECT || chosen is Drawing) }

    /** Those of the file that aren't in the pictures of its pages now. */
    var hidden by mutableStateOf<Set<AnnotationKey>>(emptySet())

    /** What [hidden] is to be: all that is changed, and a drawing that is selected, as it may be dragged at any moment. Those once hidden stay so, as they are drawn over the page all the same; only a stamp the app can't draw comes back when it isn't removed after all. */
    val toHide by derivedStateOf {
        if (isSaving) return@derivedStateOf hidden
        val back = hidden.filterTo(HashSet()) { (inFile(it)?.annotation as? ForeignMark)?.kind == PageMark.Kind.STAMP }
        val dragged = selected?.takeIf { inFile(it)?.annotation is Drawing }
        hidden - back + (edits.touched + setOfNotNull(dragged)).filter { inFile(it)?.isInPicture != false }
    }

    /** A stylus works: then a finger moves the page. */
    private var byStylus = false

    fun open(toCopy: Boolean, edits: Edits = Edits()) {
        isOpen = true
        this.toCopy = toCopy
        tool = if (edits.isEmpty) Tool.HIGHLIGHTER else Tool.SELECT
        byStylus = false
        steps = Steps(edits)
        selected = null
        own = null
        finding?.cancel()
        finding = scope.launch { own = document.guide.ownAnnotations() }
    }

    /** What has been done is in the file, or isn't wanted any more. What is hidden stays so until the pages are drawn from the file again. */
    fun drop() {
        cancel()
        lifted.toList().forEach { it.cancel() }
        steps = Steps(Edits())
        selected = null
    }

    fun close() {
        drop()
        isOpen = false
    }

    /** After a file couldn't be written: as it was before. */
    fun takeBack(steps: Steps<Edits>) {
        this.steps = steps
    }

    /** What couldn't be taken off the pages can't be changed: it is as if nobody had tried. All else stays. */
    fun giveUp() {
        val failed = toHide - hidden
        steps = steps.changed { it.without(failed) }
        selected = null
    }

    // What is on the pages

    private fun inFile(key: AnnotationKey): FileAnnotation? = document.annotatedPage(key.page)?.annotations?.firstOrNull { it.annotation.key == key }

    /** The annotations drawn over the picture of a [page], with what is under way; the topmost last. */
    fun drawnOn(page: Int): List<Annotation> {
        val shown = withStroke
        val inFile = document.annotatedPage(page)?.annotations.orEmpty()
        val untouched = inFile.filter { (it.annotation.key in hidden || !it.isInPicture) && it.annotation.key !in shown.touched }.map { it.annotation }
        // Changed, but still in the picture as they were
        val stale = inFile.filter { it.isInPicture && it.annotation.key !in hidden && it.annotation.key in shown.touched }.map { it.annotation }.filterIsInstance<Highlight>()
        val own = shown.changed.filter { it.key.page == page }.mapNotNull { one ->
            if (one !is Highlight) return@mapNotNull one
            // Given another color by hand: it changes at once when the page has
            if (one.key == selected && stale.any { it.key == one.key }) return@mapNotNull null
            // Highlights would be darker over themselves: until those are taken off the picture, only what is new is drawn
            val drawn = stale.filter { it.color == one.color }.flatMap { it.lines }
            one.copy(lines = one.lines.without(drawn)).takeIf { it.lines.isNotEmpty() }
        }
        return untouched + own
    }

    /** All that can be changed on a page, as it is after [edits]: the topmost last. */
    private fun changeableOn(page: Int, edits: Edits = this.edits): List<Annotation> =
        document.annotatedPage(page)?.annotations.orEmpty().filter { it.canChange && it.annotation.key !in edits.touched }.map { it.annotation } + edits.changed.filter { it.key.page == page }

    private fun highlightsOn(page: Int, edits: Edits) = changeableOn(page, edits).filterIsInstance<Highlight>()

    private fun scaleOf(page: Int): PageScale? = document.viewport?.rect(page)?.let { PageScale(it.width.toDouble(), it.height.toDouble(), it.width / (document.annotatedPage(page)?.width ?: USUAL_WIDTH)) }

    /** How many pixels a point of a page takes on the screen. */
    fun pointOn(page: Int): Double = scaleOf(page)?.point ?: 1.0

    /** The annotation under a finger; [room]: this many pixels beside it are still it. A stamp lies under all others, as it may take the whole page, and is left alone while reading (LOGIKA §5i, P6). */
    fun at(point: Offset, room: Float): AnnotationKey? {
        val page = document.pageAt(point) ?: return null
        val scale = scaleOf(page) ?: return null
        val place = onPage(page, point) ?: return null
        val under = changeableOn(page).filter { it.linesUnder(place, place, room.toDouble(), scale).isNotEmpty() }
        return (under.lastOrNull { !it.isStamp } ?: under.lastOrNull().takeIf { isOpen })?.key
    }

    private val Annotation.isStamp: Boolean get() = this is ForeignMark && kind == PageMark.Kind.STAMP

    /** The one selected, as it is on the screen now. */
    val chosen: Annotation? get() = selected?.let { key -> changeableOn(key.page, withStroke).firstOrNull { it.key == key } }

    /** All the room an annotation takes on its page. */
    fun areaOf(one: Annotation): PageBox = when (one) {
        is Highlight -> one.lines.around()
        is ForeignMark -> one.boxes.around()
        is Drawing -> one.bounds.let { box ->
            val scale = scaleOf(one.key.page)
            val aside = if (scale == null) 0.0 else one.width * scale.point / 2 / scale.width
            val above = if (scale == null) 0.0 else one.width * scale.point / 2 / scale.height
            PageBox(box.left - aside, box.top - above, box.right + aside, box.bottom + above)
        }
    }

    private fun List<PageBox>.around() = PageBox(minOf { it.left }, minOf { it.top }, maxOf { it.right }, maxOf { it.bottom })

    // What the user does

    /** An annotation is only selected with the tool for that in hand. */
    fun select(key: AnnotationKey?) {
        if (isSaving) return
        selected = key
        if (key != null) tool = Tool.SELECT
    }

    fun choose(tool: Tool) {
        if (isSaving) return
        this.tool = tool
        if (tool != Tool.SELECT) selected = null
    }

    fun recolor(ink: Ink) {
        val next = when (val one = chosen) {
            is Highlight -> one.takeIf { it.color != ink.color }?.copy(color = ink.color)
            is Drawing -> one.takeIf { it.color != ink.color }?.copy(color = ink.color)
            is ForeignMark, null -> null
        }
        if (next != null) step(edits.changing(next))
    }

    fun delete() {
        val key = selected ?: return
        selected = null
        step(edits.removing(key))
    }

    /** All that this app has added goes, saved or not, in one step: the document is as it was before. */
    fun clear() {
        cancel()
        scope.launch {
            // One that still waits for its words has to be a step, or Undo couldn't bring it back
            settle()
            val own = own
            if (!isOpen || isSaving || own == null) return@launch
            selected = null
            step(edits.clearing(own))
        }
    }

    fun add(page: Int, lines: List<PageBox>) {
        step(edits.marking(page, lines, ink.color, highlightsOn(page, edits)))
    }

    /** [before]: the waiting strokes that were made before it. */
    private fun step(next: Edits, before: List<Marking> = lifted) {
        if (!isOpen || isSaving) return
        val now = steps.on(next)
        if (now === steps) return
        steps = now
        before.forEach { it.after++ }
    }

    fun undo() {
        if (isSaving) return
        // The last thing done may be a stroke that still waits for the words of its page, unless there are steps made after it
        val last = lifted.lastOrNull()
        if (last != null && last.after == 0) {
            last.cancel()
            lifted -= last
        } else {
            go(steps.undone())
            lifted.forEach { it.after = max(0, it.after - 1) }
        }
    }

    fun redo() {
        if (isSaving || !steps.canRedo) return
        go(steps.redone())
        lifted.forEach { it.after++ }
    }

    private fun go(next: Steps<Edits>) {
        if (isSaving) return
        cancel()
        steps = next
        if (chosen == null) selected = null
    }

    // The tools

    /** A finger or a stylus on its way over a [page]. */
    private abstract class Stroke(val page: Int) {
        /** What there will be if it ends where it is; [edits] themselves when it changes nothing. */
        abstract fun on(edits: Edits): Edits

        /** In fractions of the page. */
        abstract fun moveTo(point: InkPoint)

        open fun cancel() = Unit
    }

    /** The highlighter's: from one point to another. */
    private inner class Marking(page: Int, val from: Offset, val ink: HighlighterInk) : Stroke(page) {
        var to by mutableStateOf(from)
        var text by mutableStateOf<SelectablePage?>(null)

        /** The height of a band on a page without text; 0 until it is known that there is none. */
        var band by mutableDoubleStateOf(0.0)
        var reading: Job? = null

        /** Set once it has ended; and how many steps have been made after it since then. */
        var adding: Job? = null
        var after = 0

        val lines by derivedStateOf {
            val text = text
            if (text != null) linesOf(text) else if (band == 0.0 || from.x == to.x) emptyList() else {
                val top = (from.y - band / 2).coerceIn(0.0, max(0.0, 1 - band))
                listOf(PageBox(min(from.x, to.x).toDouble(), top, max(from.x, to.x).toDouble(), top + band))
            }
        }

        private fun linesOf(on: SelectablePage): List<PageBox> {
            val (one, other) = listOf(from, to).map { place(on, it)?.second ?: return emptyList() }
            return if (one == other) emptyList() else on.linesOf(Passage(min(one, other), max(one, other)))
        }

        /** The word nearest to a point, and the edge of a letter in it. */
        fun place(on: SelectablePage, point: Offset): Pair<Int, Int>? {
            val x = (point.x * on.size.width).roundToInt()
            val item = on.text.nearest(x, (point.y * on.size.height).roundToInt()) ?: return null
            return item to on.text.letterAt(item, x, on.edges[item])
        }

        /** Asks for the letters at the end of the stroke, which are taken as equally wide until then. */
        suspend fun learn(point: Offset) {
            val on = text ?: return
            place(on, point)?.let { document.selection.learn(on, it.first) }
        }

        suspend fun read() {
            val on = document.selection.read(page)
            if (on != null && on.text.items.isNotEmpty()) text = on
            else band = document.heightOf(page)?.let { min(BAND / it, 1.0) } ?: BAND_PART
            learn(from)
        }

        /** Once the words of the page are there, which may be after the finger was lifted. */
        suspend fun add() {
            reading?.join()
            learn(to)
            currentCoroutineContext().ensureActive()
            step(on(edits), before = lifted.takeWhile { it !== this })
        }

        override fun on(edits: Edits) = edits.marking(page, lines, ink.color, highlightsOn(page, edits))

        override fun moveTo(point: InkPoint) {
            to = point.offset
            if (text != null) scope.launch { learn(to) }
        }

        override fun cancel() {
            reading?.cancel()
            adding?.cancel()
        }
    }

    /** The pen's. [goesOn]: the drawing it may be a part of (LOGIKA §5i, P2). */
    private inner class Line(page: Int, from: InkPoint, val goesOn: AnnotationKey?) : Stroke(page) {
        private val points = mutableStateListOf(from)
        private val color = penInk.color
        private val width = penWidth.points
        private val scale = scaleOf(page)
        private val line by derivedStateOf { if (scale == null) points.toList() else points.thinned(LEAST_STEP, scale) }

        fun keyIn(edits: Edits): AnnotationKey = goesOn?.takeIf { edits.goesOn(it, page, color, width) } ?: edits.newKey(page)

        override fun on(edits: Edits) = edits.drawing(keyIn(edits), line, color, width)

        override fun moveTo(point: InkPoint) {
            if (points.size < MOST_POINTS) points += point
        }
    }

    /** The eraser's, [reach] pixels around the finger for lines, which are thin; what covers text goes when the finger is on it. */
    private inner class Erasing(page: Int, private var last: InkPoint, private val reach: Double) : Stroke(page) {
        private val touched = mutableStateMapOf<AnnotationKey, Set<Int>>()

        init {
            moveTo(last)
        }

        override fun on(edits: Edits) = if (touched.isEmpty()) edits else edits.erasing(touched, changeableOn(page, edits))

        override fun moveTo(point: InkPoint) {
            val scale = scaleOf(page) ?: return
            for (one in changeableOn(page)) {
                if (one.isStamp) continue
                val lines = one.linesUnder(last, point, if (one is Drawing) reach else 0.0, scale)
                if (lines.isNotEmpty()) touched[one.key] = touched[one.key].orEmpty() + lines
            }
            last = point
        }
    }

    /** The [drawing] that is selected goes with the finger. */
    private inner class Moving(private val drawing: Drawing, private val from: InkPoint) : Stroke(drawing.key.page) {
        private val shown = shownOf(page)
        private var moved by mutableStateOf(drawing)

        override fun on(edits: Edits) = if (moved === drawing) edits else edits.changing(moved)

        override fun moveTo(point: InkPoint) {
            moved = drawing.movedBy(point.x - from.x, point.y - from.y, shown)
        }
    }

    private var stroke by mutableStateOf<Stroke?>(null)

    /** Strokes of the highlighter that have ended, but wait for the words of their pages. Nothing else waits for them. */
    private val lifted = mutableStateListOf<Marking>()

    /** What there will be if the strokes under way end where they are. */
    private val withStroke by derivedStateOf { (lifted + listOfNotNull(stroke)).fold(edits) { edits, it -> it.on(edits) } }

    /** The drawing the last line of the pen is in, and when that line ended. */
    private var lastDrawn: Pair<AnnotationKey, Long>? = null

    /**
     * What a pointer of a [type] that goes down now does; null: it moves the page.
     *
     * @param room This many pixels around the selected drawing are still it
     * @param least The least size it has for a finger, in pixels
     */
    fun take(at: Offset, type: PointerType, room: Float, least: Float): Hand? {
        val isStylus = type == PointerType.Stylus || type == PointerType.Eraser
        if (isStylus) byStylus = true
        return when {
            !isOpen || isSaving -> null
            isOnChosen(at, room, least) -> Hand.MOVE
            byStylus && !isStylus -> null
            type == PointerType.Eraser -> Hand.ERASE
            else -> when (tool) {
                Tool.HIGHLIGHTER -> Hand.MARK
                Tool.PEN -> Hand.DRAW
                Tool.ERASER -> Hand.ERASE
                Tool.SELECT -> null
            }
        }
    }

    private fun isOnChosen(at: Offset, room: Float, least: Float): Boolean {
        val drawing = chosen as? Drawing ?: return false
        val page = document.viewport?.rect(drawing.key.page) ?: return false
        if (document.pageAt(at) != drawing.key.page) return false
        val area = areaOf(drawing)
        val left = page.left + area.left * page.width
        val right = page.left + area.right * page.width
        val top = page.top + area.top * page.height
        val bottom = page.top + area.bottom * page.height
        val aside = max(room.toDouble(), (least - (right - left)) / 2)
        val above = max(room.toDouble(), (least - (bottom - top)) / 2)
        return at.x in left - aside..right + aside && at.y in top - above..bottom + above
    }

    /** The words of the page a finger has just touched: it may be about to mark them. */
    fun prepare(at: Offset) {
        document.pageAt(at)?.let(document::holdText)
    }

    /**
     * @param at Where the pointer came down, at [time] of the system's clock
     * @param reach How far around it the eraser takes lines, in pixels
     */
    fun begin(hand: Hand, at: Offset, time: Long, reach: Float) {
        val page = (if (hand == Hand.MOVE) selected?.page else document.pageAt(at)) ?: return
        val from = onPage(page, at) ?: return
        // Beside the paper there is nothing to draw on; the highlighter may begin there, as text is marked from its margin
        if (hand == Hand.DRAW && !document.isOnPaper(page, at)) return
        val drawing = chosen as? Drawing
        if (hand != Hand.MOVE) selected = null
        stroke = when (hand) {
            Hand.MARK -> Marking(page, from.offset, ink).also { it.reading = scope.launch { it.read() } }
            Hand.DRAW -> Line(page, from, lastDrawn?.takeIf { (_, ended) -> time - ended <= ONE_DRAWING_MILLIS }?.first)
            Hand.ERASE -> Erasing(page, from, reach.toDouble())
            Hand.MOVE -> Moving(drawing ?: return, from)
        }
    }

    /** [between]: where else the pointer has been since it was last asked. */
    fun moveTo(at: Offset, between: List<Offset> = emptyList()) {
        val stroke = stroke ?: return
        if (stroke is Line) for (point in between) onPage(stroke.page, point)?.let(stroke::moveTo)
        onPage(stroke.page, at)?.let(stroke::moveTo)
    }

    /** The finger was lifted at [time]: what it has done stays. */
    fun finish(time: Long) {
        val stroke = stroke ?: return
        this.stroke = null
        if (stroke is Marking) {
            lifted += stroke
            stroke.adding = scope.launch {
                try {
                    stroke.add()
                } finally {
                    lifted -= stroke
                }
            }
            return
        }
        if (stroke is Line) lastDrawn = stroke.keyIn(edits) to time
        val next = stroke.on(edits)
        if (next !== edits) step(next)
    }

    /** Waits for the strokes that have ended. */
    suspend fun settle() {
        while (true) (lifted.firstOrNull() ?: return).adding?.join()
    }

    /** It wasn't meant: another finger came down with it. */
    fun cancel() {
        stroke?.cancel()
        stroke = null
    }

    /** A point of the screen in fractions of a page, at the edge of what is shown of it when the point is beside that. */
    private fun onPage(page: Int, at: Offset): InkPoint? = document.viewport?.rect(page)?.let {
        val shown = shownOf(page)
        InkPoint(((at.x - it.left) / it.width).toDouble().coerceIn(shown.left, shown.right), ((at.y - it.top) / it.height).toDouble().coerceIn(shown.top, shown.bottom))
    }

    /** What is shown of a page: its margins may be cropped. */
    private fun shownOf(page: Int): PageBox {
        val view = document.viewport?.takeIf { it.layout.isCropped(page) } ?: return WHOLE
        val whole = view.rect(page)
        val seen = view.window(page)
        return PageBox((seen.left - whole.left).toDouble() / whole.width, (seen.top - whole.top).toDouble() / whole.height, (seen.right - whole.left).toDouble() / whole.width, (seen.bottom - whole.top).toDouble() / whole.height)
    }

    private val InkPoint.offset: Offset get() = Offset(x.toFloat(), y.toFloat())

    private companion object {
        /** On a page without text (SPEC §6.12.2), in points; and as a part of a page whose size isn't known. */
        const val BAND = 12.0
        const val BAND_PART = 0.015

        /** The width of a page whose file says nothing about it yet, in points: A4. */
        const val USUAL_WIDTH = 595.0
        val WHOLE = PageBox(0.0, 0.0, 1.0, 1.0)

        /** Points of a line closer than this on the screen, in pixels, add nothing to it. */
        const val LEAST_STEP = 1.5

        /** Of one line: more than anybody draws. */
        const val MOST_POINTS = 50_000

        /** Lines drawn within this time of one another are one drawing (SPEC §6.12.2). */
        const val ONE_DRAWING_MILLIS = 1000L
    }
}

/** The lines of a passage as they are highlighted: a little higher than the text, as the mark of the selection. */
fun SelectablePage.linesOf(passage: Passage): List<PageBox> = text.boxes(passage, edges::get).map { box ->
    val part = box.partOf(size)
    val room = TextSelection.MARK_PART * (part.bottom - part.top)
    part.copy(top = max(0.0, part.top - room), bottom = min(1.0, part.bottom + room))
}
