package sh.hnet.reader.ui.reading

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.text.TextLayoutResult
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
import sh.hnet.reader.annotations.TextBox
import sh.hnet.reader.annotations.TextLook
import sh.hnet.reader.annotations.TextMeasure
import sh.hnet.reader.annotations.TextPage
import sh.hnet.reader.annotations.TextSize
import sh.hnet.reader.annotations.bounds
import sh.hnet.reader.annotations.cleanText
import sh.hnet.reader.annotations.drawing
import sh.hnet.reader.annotations.erasing
import sh.hnet.reader.annotations.goesOn
import sh.hnet.reader.annotations.laidOut
import sh.hnet.reader.annotations.lineIn
import sh.hnet.reader.annotations.linesUnder
import sh.hnet.reader.annotations.looksAs
import sh.hnet.reader.annotations.marking
import sh.hnet.reader.annotations.movedBy
import sh.hnet.reader.annotations.textMargin
import sh.hnet.reader.annotations.thinned
import sh.hnet.reader.annotations.widenedTo
import sh.hnet.reader.annotations.without
import sh.hnet.reader.document.TextSetter
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.AnnotatedPage
import sh.hnet.reader.structure.PageDrawing
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.structure.PageMark
import sh.hnet.reader.structure.PageText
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
                is PageText -> FileAnnotation(TextBox(key, one.box, one.text, one.shape.color, one.shape.size, one.shape.hasBackground, one.shape.isFixed), one.canChange, isInPicture = true)
                is PageMark -> FileAnnotation(ForeignMark(key, one.kind, one.boxes, one.lines, one.color, one.opacity), one.canChange, isInPicture = one.kind.isPicture)
            }
        })
    }
}

/** Of another program, and drawn by the system alone: the app can only leave it or take it away. */
private val PageMark.Kind.isPicture: Boolean get() = this == PageMark.Kind.STAMP || this == PageMark.Kind.TEXT

/** What one finger does (SPEC §6.12.2). With [SELECT] a tap selects an annotation, what is selected can be dragged, and anywhere else the page moves (the owner, 29 Dec 2026). */
enum class Tool { SELECT, HIGHLIGHTER, PEN, TEXT, ERASER }

/** What a pointer that has just come down may begin: one of the tools' work, or moving the drawing or the text that is selected, or taking a text by a corner on its left or right side. */
enum class Hand { MARK, DRAW, ERASE, MOVE, WIDEN_LEFT, WIDEN_RIGHT }

/**
 * A text while it is typed (LOGIKA §5i, T5, T6).
 *
 * @param start What it was when that began; an empty one stands where the user has tapped
 * @param isNew It isn't on the page yet
 */
@Stable
class Typing(private val start: TextBox, val isNew: Boolean, val page: TextPage, private val measure: TextMeasure) {
    val key: AnnotationKey get() = start.key
    val field = TextFieldState(start.text)
    private val startLook = TextLook(start.color, TextSize.of(start.size, page.width, page.height), start.hasBackground)
    var look by mutableStateOf(startLook)

    /** As it stands on the page now. */
    val now: TextBox by derivedStateOf { with(field.text.toString()) }

    private fun with(text: String): TextBox {
        val size = if (look.size == startLook.size) start.size else look.size.on(page.width, page.height)
        return start.copy(text = text, color = look.color, size = size, hasBackground = look.hasBackground).laidOut(page, measure)
    }

    /** The edits with it as it is; [edits] themselves when nothing has changed. */
    fun on(edits: Edits): Edits {
        val text = cleanText(field.text)
        return when {
            text.isEmpty() -> if (isNew) edits else edits.removing(key)
            isNew -> edits.changing(with(text).copy(key = edits.newKey(key.page)))
            text == cleanText(start.text) && look == startLook -> edits
            else -> edits.changing(with(text))
        }
    }
}

/**
 * The annotations of a document while they are changed (SPEC §6.12, LOGIKA §5i, A8). What is new is drawn over the page; what is changed in the file is first taken off the page ([hidden]) and then drawn in the same way. Kept with the document, so it survives a turn. Everything belongs to the main thread.
 */
@Stable
class DocumentAnnotations(private val document: DocumentState, private val texts: TextSetter, private val scope: CoroutineScope) {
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

    /** How the next text will be written. */
    var textLook by mutableStateOf(TextLook())

    var steps by mutableStateOf(Steps(Edits()))
        private set

    val edits: Edits get() = steps.now

    /** The text that is being typed. */
    var typing by mutableStateOf<Typing?>(null)
        private set

    /** With what is being typed. */
    val unsaved: Edits by derivedStateOf { typing?.on(edits) ?: edits }

    /** Whether there is anything to save, a stroke just made too. */
    val isChanged: Boolean get() = !unsaved.isEmpty || lifted.isNotEmpty()

    val canUndo: Boolean get() = steps.canUndo || lifted.isNotEmpty() || unsaved != edits

    val canRedo: Boolean get() = steps.canRedo && unsaved == edits

    var selected by mutableStateOf<AnnotationKey?>(null)
        private set

    /** Those in the file that this app has put there; null until they are known. */
    private var own by mutableStateOf<Set<AnnotationKey>?>(null)
    private var finding: Job? = null

    /** Whether there is anything for [clear] to do. */
    val canClear: Boolean get() = own?.let { lifted.isNotEmpty() || edits.clearing(it) != edits } == true

    /** Whether a finger may draw or drag from the very edge of the screen. */
    val takesEdges by derivedStateOf { isOpen && typing == null && (tool != Tool.SELECT && tool != Tool.TEXT || chosen.canMove) }

    /** Another program's are only selected, to be removed; a highlight belongs to its lines. */
    private val Annotation?.canMove: Boolean get() = this is Drawing || this is TextBox

    /** Those of the file that aren't in the pictures of its pages now. */
    var hidden by mutableStateOf<Set<AnnotationKey>>(emptySet())

    /** What [hidden] is to be: all that is changed, and a drawing or a text that is selected, as it may be dragged at any moment, or typed anew. Those once hidden stay so, as they are drawn over the page all the same; only what the app can't draw comes back when it isn't removed after all. */
    val toHide by derivedStateOf {
        if (isSaving) return@derivedStateOf hidden
        val back = hidden.filterTo(HashSet()) { inFile(it)?.annotation?.isPicture == true }
        val dragged = selected?.takeIf { inFile(it)?.annotation.canMove }
        hidden - back + (edits.touched + setOfNotNull(dragged, typing?.key?.takeIf { it.place != null })).filter { inFile(it)?.isInPicture != false }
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
        typing = null
        own = null
        finding?.cancel()
        finding = scope.launch { own = document.guide.ownAnnotations() }
    }

    /** What has been done is in the file, or isn't wanted any more. What is hidden stays so until the pages are drawn from the file again. */
    fun drop() {
        cancel()
        lifted.toList().forEach { it.cancel() }
        typing = null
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
        if (typing?.key in failed) typing = null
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
        // Its own field shows it
        val typed = typing?.takeIf { !it.isNew }?.key
        return (untouched + own).filter { it.key != typed }
    }

    /** All that can be changed on a page, as it is after [edits]: the topmost last. */
    private fun changeableOn(page: Int, edits: Edits = this.edits): List<Annotation> =
        document.annotatedPage(page)?.annotations.orEmpty().filter { it.canChange && it.annotation.key !in edits.touched }.map { it.annotation } + edits.changed.filter { it.key.page == page }

    private fun highlightsOn(page: Int, edits: Edits) = changeableOn(page, edits).filterIsInstance<Highlight>()

    private fun scaleOf(page: Int): PageScale? = document.viewport?.rect(page)?.let { PageScale(it.width.toDouble(), it.height.toDouble(), it.width / (document.annotatedPage(page)?.width ?: USUAL_WIDTH)) }

    /** The size of a page in points, and what may be written on. */
    private fun textPage(page: Int): TextPage? = document.annotatedPage(page)?.let { TextPage(it.width, it.height, shownOf(page)) }

    /** The same for a [text] that is there: one that lies on a cropped margin may stay on it. */
    private fun textPage(text: TextBox): TextPage? = textPage(text.key.page)?.let {
        val box = text.box
        TextPage(it.width, it.height, PageBox(min(it.room.left, box.left), min(it.room.top, box.top), max(it.room.right, box.right), max(it.room.bottom, box.bottom)))
    }

    /** The lines of a text, in [sh.hnet.reader.structure.TEXT_UNITS] to a point. */
    fun lettersOf(text: TextBox): TextLayoutResult = texts.set(text.text, text.size, text.lineIn(textPage(text.key.page) ?: TextPage(USUAL_WIDTH, USUAL_WIDTH)))

    /** The [text] in a box this phone's letters fit in: it may have been written on another phone, or before the system was set to other fonts. */
    private fun fitting(text: TextBox): TextBox {
        val on = textPage(text) ?: return text
        val room = (text.box.height * on.unitsDown).roundToInt() - 2 * textMargin(text.size)
        return if (texts.measure(text.text, text.size, text.lineIn(on)).height > room + 1) text.laidOut(on, texts::measure) else text
    }

    /** Where the cursor is in the text being typed, on its page. */
    fun cursorIn(typing: Typing): PageBox {
        val now = typing.now
        val cursor = lettersOf(now).getCursorRect(typing.field.selection.end.coerceIn(0, now.text.length))
        val margin = textMargin(now.size)
        fun across(units: Float) = now.box.left + (margin + units) / typing.page.unitsAcross
        fun down(units: Float) = now.box.top + (margin + units) / typing.page.unitsDown
        return PageBox(across(cursor.left), down(cursor.top), across(cursor.right), down(cursor.bottom))
    }

    /** How many pixels a point of a page takes on the screen. */
    fun pointOn(page: Int): Double = scaleOf(page)?.point ?: 1.0

    /** The annotation under a finger; [room]: this many pixels beside it are still it. Another program's stamp or text lies under all others, as it may take the whole page, and is left alone while reading (LOGIKA §5i, P6). */
    fun at(point: Offset, room: Float): AnnotationKey? {
        val page = document.pageAt(point) ?: return null
        val scale = scaleOf(page) ?: return null
        val place = onPage(page, point) ?: return null
        val under = changeableOn(page).filter { it.linesUnder(place, place, room.toDouble(), scale).isNotEmpty() }
        return (under.lastOrNull { !it.isPicture } ?: under.lastOrNull().takeIf { isOpen })?.key
    }

    private val Annotation.isPicture: Boolean get() = this is ForeignMark && kind.isPicture

    /** The one selected, as it is on the screen now. */
    val chosen: Annotation? get() = selected?.let { key -> changeableOn(key.page, withStroke).firstOrNull { it.key == key } }

    /** All the room an annotation takes on its page. */
    fun areaOf(one: Annotation): PageBox = when (one) {
        is Highlight -> one.lines.around()
        is ForeignMark -> one.boxes.around()
        is TextBox -> one.box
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
        endTyping()
        selected = key
        if (key != null) tool = Tool.SELECT
    }

    fun choose(tool: Tool) {
        if (isSaving) return
        endTyping()
        this.tool = tool
        if (tool != Tool.SELECT) selected = null
    }

    fun recolor(ink: Ink) {
        val next = when (val one = chosen) {
            is Highlight -> one.takeIf { it.color != ink.color }?.copy(color = ink.color)
            is Drawing -> one.takeIf { it.color != ink.color }?.copy(color = ink.color)
            is TextBox -> one.takeIf { it.color != ink.color }?.copy(color = ink.color)?.let(::fitting)
            is ForeignMark, null -> null
        }
        if (next != null) step(edits.changing(next))
    }

    // Texts

    /** A tap means a text now. */
    val writes: Boolean get() = isOpen && !isSaving && tool == Tool.TEXT

    /** The page was tapped with the tool for texts: one that is there is typed on, [room] pixels beside it too, else a new one begins with its first line under the finger. */
    fun write(at: Offset, room: Float) {
        if (!writes) return
        val page = document.pageAt(at) ?: return
        val scale = scaleOf(page) ?: return
        val place = onPage(page, at) ?: return
        changeableOn(page).lastOrNull { it is TextBox && it.linesUnder(place, place, room.toDouble(), scale).isNotEmpty() }?.let { return type(it as TextBox) }
        val on = textPage(page) ?: return
        if (!document.isOnPaper(page, at)) return
        val size = textLook.size.on(on.width, on.height)
        val margin = textMargin(size)
        val left = place.x - margin / on.unitsAcross
        val top = place.y - (margin + texts.measure("", size, width = 1).height / 2.0) / on.unitsDown
        typing = Typing(TextBox(AnnotationKey(page), PageBox(left, top, left, top), "", textLook.color, size, textLook.hasBackground), isNew = true, on, texts::measure)
    }

    /** The text that is selected is typed on. */
    fun edit() {
        if (!isSaving) (chosen as? TextBox)?.let(::type)
    }

    private fun type(text: TextBox) {
        val on = textPage(text) ?: return
        selected = null
        typing = Typing(text, isNew = false, on, texts::measure)
    }

    /** What was typed stays, as one step; without a change there is none. */
    fun endTyping() {
        val next = unsaved
        typing = null
        step(next)
    }

    /** Another look for the text being typed, if there is one, and for those to come. */
    fun changeText(change: (TextLook) -> TextLook) {
        if (isSaving) return
        typing?.let { it.look = change(it.look) }
        textLook = change(textLook)
    }

    fun delete() {
        val key = selected ?: return
        selected = null
        step(edits.removing(key))
    }

    /** All that this app has added goes, saved or not, in one step: the document is as it was before. */
    fun clear() {
        endTyping()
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
        endTyping()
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
        if (isSaving) return
        endTyping()
        if (!steps.canRedo) return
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
                if (one.isPicture) continue
                val lines = one.linesUnder(last, point, if (one is Drawing) reach else 0.0, scale)
                if (lines.isNotEmpty()) touched[one.key] = touched[one.key].orEmpty() + lines
            }
            last = point
        }
    }

    /** The drawing or the text that is selected goes with the finger. */
    private inner class Moving(private val one: Annotation, private val from: InkPoint) : Stroke(one.key.page) {
        private val shown = shownOf(page)
        private var moved by mutableStateOf(one)

        override fun on(edits: Edits) = if (moved === one) edits else edits.changing(moved)

        override fun moveTo(point: InkPoint) {
            val across = point.x - from.x
            val down = point.y - from.y
            moved = when (one) {
                is Drawing -> one.movedBy(across, down, shown)
                is TextBox -> one.movedBy(across, down, shown)
                else -> one
            }
        }
    }

    /** A side of the [text] that is selected goes with the finger, and its lines break anew. */
    private inner class Widening(private val text: TextBox, private val isLeft: Boolean, private val on: TextPage, private val from: InkPoint) : Stroke(text.key.page) {
        private var now by mutableStateOf(text)

        override fun on(edits: Edits) = if (now === text) edits else edits.changing(now)

        override fun moveTo(point: InkPoint) {
            now = text.widenedTo((if (isLeft) text.box.left else text.box.right) + point.x - from.x, isLeft, on, texts::measure)
        }
    }

    private var stroke by mutableStateOf<Stroke?>(null)

    /** Strokes of the highlighter that have ended, but wait for the words of their pages. Nothing else waits for them. */
    private val lifted = mutableStateListOf<Marking>()

    /** A finger draws, marks, erases or moves something now. */
    val isStroking: Boolean get() = stroke != null

    /** The highlighter is or was on this page, and its words aren't read yet: without them the stroke would come to nothing. */
    fun waitsFor(page: Int): Boolean = lifted.any { it.page == page } || (stroke as? Marking)?.page == page

    /** What there will be if the strokes under way end where they are. */
    private val withStroke by derivedStateOf { (lifted + listOfNotNull(stroke)).fold(edits) { edits, it -> it.on(edits) } }

    /** The drawing the last line of the pen is in, and when that line ended. */
    private var lastDrawn: Pair<AnnotationKey, Long>? = null

    /**
     * What a pointer of a [type] that goes down now does; null: it moves the page.
     *
     * @param room This many pixels around what is selected are still it
     * @param least The least size it, and each of its handles, has for a finger, in pixels
     */
    fun take(at: Offset, type: PointerType, room: Float, least: Float): Hand? {
        val isStylus = type == PointerType.Stylus || type == PointerType.Eraser
        if (isStylus) byStylus = true
        return when {
            !isOpen || isSaving || typing != null -> null
            chosen is TextBox && handleAt(at, room, least) != null -> handleAt(at, room, least)
            isOnChosen(at, room, least) -> Hand.MOVE
            byStylus && !isStylus -> null
            type == PointerType.Eraser -> Hand.ERASE
            else -> when (tool) {
                Tool.HIGHLIGHTER -> Hand.MARK
                Tool.PEN -> Hand.DRAW
                Tool.ERASER -> Hand.ERASE
                Tool.SELECT, Tool.TEXT -> null
            }
        }
    }

    /** Where what is selected is on the screen, if it can be moved. */
    private fun chosenArea(): Rect? {
        val one = chosen.takeIf { it.canMove } ?: return null
        val page = document.viewport?.rect(one.key.page) ?: return null
        val area = areaOf(one)
        return Rect((page.left + area.left * page.width).toFloat(), (page.top + area.top * page.height).toFloat(), (page.left + area.right * page.width).toFloat(), (page.top + area.bottom * page.height).toFloat())
    }

    private fun isOnChosen(at: Offset, room: Float, least: Float): Boolean {
        val area = chosenArea() ?: return false
        if (document.pageAt(at) != selected?.page) return false
        return Rect(area.left - max(room, (least - area.width) / 2), area.top - max(room, (least - area.height) / 2), area.right + max(room, (least - area.width) / 2), area.bottom + max(room, (least - area.height) / 2)).contains(at)
    }

    /** Which corner of the selected text a finger has taken. The middle of the text is never one, however small it is: there it is moved. */
    private fun handleAt(at: Offset, room: Float, least: Float): Hand? {
        val area = chosenArea() ?: return null
        val inside = min(least / 3, area.width / 4)
        if (at.x > area.left + inside && at.x < area.right - inside) return null
        val isLeft = at.x < area.center.x
        val corners = area.inflate(room).run { if (isLeft) listOf(topLeft, bottomLeft) else listOf(topRight, bottomRight) }
        return (if (isLeft) Hand.WIDEN_LEFT else Hand.WIDEN_RIGHT).takeIf { corners.any { (it - at).getDistance() <= least / 2 } }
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
        val isOfChosen = hand == Hand.MOVE || hand == Hand.WIDEN_LEFT || hand == Hand.WIDEN_RIGHT
        val page = (if (isOfChosen) selected?.page else document.pageAt(at)) ?: return
        val from = onPage(page, at) ?: return
        // Beside the paper there is nothing to draw on; the highlighter may begin there, as text is marked from its margin
        if (hand == Hand.DRAW && !document.isOnPaper(page, at)) return
        val chosen = chosen
        if (!isOfChosen) selected = null
        stroke = when (hand) {
            Hand.MARK -> Marking(page, from.offset, ink).also { it.reading = scope.launch { it.read() } }
            Hand.DRAW -> Line(page, from, lastDrawn?.takeIf { (_, ended) -> time - ended <= ONE_DRAWING_MILLIS }?.first)
            Hand.ERASE -> Erasing(page, from, reach.toDouble())
            Hand.MOVE -> Moving(chosen?.takeIf { it.canMove } ?: return, from)
            Hand.WIDEN_LEFT, Hand.WIDEN_RIGHT -> (chosen as? TextBox ?: return).let { Widening(it, isLeft = hand == Hand.WIDEN_LEFT, textPage(it) ?: return, from) }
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

    /** Ends the typing, and waits for the strokes that have ended. */
    suspend fun settle() {
        endTyping()
        // Those of a draft may be older than the fonts of now; one that is only moved keeps its letters
        val fitted = edits.texts.associateWith { text -> if ((inFile(text.key)?.annotation as? TextBox)?.let(text::looksAs) == true) text else fitting(text) }
        if (fitted.any { (old, new) -> old != new }) steps = steps.changed { edits -> edits.copy(texts = edits.texts.map { fitted[it] ?: it }) }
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
