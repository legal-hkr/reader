package sh.hnet.reader.ui.reading

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sh.hnet.reader.annotations.Edits
import sh.hnet.reader.annotations.Highlight
import sh.hnet.reader.annotations.HighlightKey
import sh.hnet.reader.annotations.HighlighterInk
import sh.hnet.reader.annotations.Steps
import sh.hnet.reader.annotations.marking
import sh.hnet.reader.annotations.without
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.PageHighlight
import sh.hnet.reader.text.Passage

/** A highlight that is in the file. [canChange]: not one that another program made in a way the app doesn't know. */
class FileHighlight(val highlight: Highlight, val canChange: Boolean) {
    companion object {
        /** One without a color is drawn by the system in the highlighter's usual one. */
        fun of(page: Int, found: PageHighlight) = FileHighlight(Highlight(HighlightKey(page, found.place), found.lines, found.color ?: HighlighterInk.YELLOW.color, found.hasNote), found.canChange)
    }
}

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

    /** The highlighter is in hand: one finger marks. Without it one finger moves the page. */
    var marks by mutableStateOf(true)

    var ink by mutableStateOf(HighlighterInk.YELLOW)

    var steps by mutableStateOf(Steps(Edits()))
        private set

    val edits: Edits get() = steps.now

    /** Whether there is anything to save, a stroke just made too. */
    val isChanged: Boolean get() = !edits.isEmpty || lifted.isNotEmpty()

    val canUndo: Boolean get() = steps.canUndo || lifted.isNotEmpty()

    var selected by mutableStateOf<HighlightKey?>(null)
        private set

    /** Those of the file that aren't in the pictures of its pages now. */
    var hidden by mutableStateOf<Set<HighlightKey>>(emptySet())

    /** Those changed that are still to be taken off the pages. */
    val toHide by derivedStateOf { if (isSaving) emptySet() else edits.touched - hidden }

    /** A stylus marks: then a finger moves the page. */
    private var byStylus = false

    fun open(toCopy: Boolean, edits: Edits = Edits()) {
        isOpen = true
        this.toCopy = toCopy
        marks = edits.isEmpty
        byStylus = false
        steps = Steps(edits)
        selected = null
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
        val failed = toHide
        steps = steps.changed { it.without(failed) }
        selected = null
    }

    // What is on the pages

    /** The highlights drawn over the picture of a [page], with those under way. */
    fun drawnOn(page: Int): List<Highlight> {
        val shown = withStrokes
        val inFile = document.highlightsOf(page).map { it.highlight }
        val untouched = inFile.filter { it.key in hidden && it.key !in shown.touched }
        // Changed, but still in the picture as they were: until they are taken off it, only what is new is drawn
        val stale = inFile.filter { it.key !in hidden && it.key in shown.touched }
        val own = shown.highlights.filter { it.key.page == page }.mapNotNull { one ->
            // Given another color by hand: it changes at once when the page has
            if (one.key == selected && stale.any { it.key == one.key }) return@mapNotNull null
            val drawn = stale.filter { it.color == one.color }.flatMap { it.lines }
            one.copy(lines = one.lines.without(drawn)).takeIf { it.lines.isNotEmpty() }
        }
        return untouched + own
    }

    /** All that can be changed on a page, as it is after [edits]: the topmost last. */
    private fun changeableOn(page: Int, edits: Edits = this.edits): List<Highlight> =
        document.highlightsOf(page).filter { it.canChange && it.highlight.key !in edits.touched }.map { it.highlight } + edits.highlights.filter { it.key.page == page }

    /** The highlight under a finger; [room]: this many pixels beside its lines are still it. */
    fun at(point: Offset, room: Float): HighlightKey? {
        val page = document.pageAt(point) ?: return null
        val rect = document.viewport?.rect(page) ?: return null
        val x = (point.x - rect.left).toDouble() / rect.width
        val y = (point.y - rect.top).toDouble() / rect.height
        val aside = room.toDouble() / rect.width
        val above = room.toDouble() / rect.height
        return changeableOn(page).lastOrNull { one -> one.lines.any { x in it.left - aside..it.right + aside && y in it.top - above..it.bottom + above } }?.key
    }

    val chosen: Highlight? get() = selected?.let { key -> changeableOn(key.page).firstOrNull { it.key == key } }

    // What the user does

    fun select(key: HighlightKey?) {
        if (!isSaving) selected = key
    }

    fun recolor(ink: HighlighterInk) {
        val highlight = chosen ?: return
        if (highlight.color != ink.color) step(edits.changing(highlight.copy(color = ink.color)))
    }

    fun delete() {
        val key = selected ?: return
        selected = null
        step(edits.removing(key))
    }

    fun add(page: Int, lines: List<PageBox>, ink: HighlighterInk = this.ink) {
        step(edits.marking(page, lines, ink.color, changeableOn(page)))
    }

    private fun step(next: Edits) {
        if (isOpen && !isSaving) steps = steps.on(next)
    }

    fun undo() {
        if (isSaving) return
        // The last thing done may be a stroke that still waits for the words of its page
        val last = lifted.lastOrNull() ?: return go(steps.undone())
        last.cancel()
        lifted -= last
    }

    fun redo() = go(steps.redone())

    private fun go(next: Steps<Edits>) {
        if (isSaving) return
        cancel()
        steps = next
        if (chosen == null) selected = null
    }

    // The highlighter

    /** A finger or a stylus on its way over a [page], from one point to another, in fractions of the page. */
    private inner class Stroke(val page: Int, val from: Offset, val ink: HighlighterInk) {
        var to by mutableStateOf(from)
        var text by mutableStateOf<SelectablePage?>(null)

        /** The height of a band on a page without text; 0 until it is known that there is none. */
        var band by mutableDoubleStateOf(0.0)
        var reading: Job? = null
        var adding: Job? = null
        private var isCanceled = false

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

        /** Once the words of the page are there, which may be after the finger was lifted. */
        suspend fun add() {
            reading?.join()
            learn(to)
            if (!isCanceled) add(page, lines, ink)
        }

        fun cancel() {
            isCanceled = true
            reading?.cancel()
            adding?.cancel()
        }
    }

    private var stroke by mutableStateOf<Stroke?>(null)

    /** Strokes that have ended, but wait for the words of their pages. */
    private val lifted = mutableStateListOf<Stroke>()

    /** What the strokes under way will have done, if they end where they are. */
    private val withStrokes by derivedStateOf { (lifted + listOfNotNull(stroke)).fold(edits) { edits, it -> edits.marking(it.page, it.lines, it.ink.color, changeableOn(it.page, edits)) } }

    /** Whether a pointer that goes down now marks. */
    fun takes(isStylus: Boolean): Boolean {
        if (isStylus) byStylus = true
        return isOpen && marks && !isSaving && (isStylus || !byStylus)
    }

    /** The words of the page a finger has just touched: it may be about to mark them. */
    fun prepare(at: Offset) {
        document.pageAt(at)?.let(document::holdText)
    }

    fun begin(at: Offset) {
        val page = document.pageAt(at) ?: return
        val from = onPage(page, at) ?: return
        selected = null
        val stroke = Stroke(page, from, ink)
        this.stroke = stroke
        stroke.reading = scope.launch {
            val on = document.selection.read(page)
            if (on != null && on.text.items.isNotEmpty()) stroke.text = on
            else stroke.band = document.heightOf(page)?.let { min(BAND / it, 1.0) } ?: BAND_PART
            stroke.learn(from)
        }
    }

    fun moveTo(at: Offset) {
        val stroke = stroke ?: return
        val to = onPage(stroke.page, at) ?: return
        stroke.to = to
        if (stroke.text != null) scope.launch { stroke.learn(to) }
    }

    /** The finger was lifted: what it has marked stays. */
    fun finish() {
        val stroke = stroke ?: return
        this.stroke = null
        lifted += stroke
        stroke.adding = scope.launch {
            try {
                stroke.add()
            } finally {
                lifted -= stroke
            }
        }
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

    /** A point of the screen in fractions of a page, at its edge when the point is beside it. */
    private fun onPage(page: Int, at: Offset): Offset? = document.viewport?.rect(page)?.let { Offset(((at.x - it.left) / it.width).coerceIn(0f, 1f), ((at.y - it.top) / it.height).coerceIn(0f, 1f)) }

    private companion object {
        /** On a page without text (SPEC §6.12.2), in points; and as a part of a page whose size isn't known. */
        const val BAND = 12.0
        const val BAND_PART = 0.015
    }
}

/** The lines of a passage as they are highlighted: a little higher than the text, as the mark of the selection. */
fun SelectablePage.linesOf(passage: Passage): List<PageBox> = text.boxes(passage, edges::get).map { box ->
    val part = box.partOf(size)
    val room = TextSelection.MARK_PART * (part.bottom - part.top)
    part.copy(top = max(0.0, part.top - room), bottom = min(1.0, part.bottom + room))
}
