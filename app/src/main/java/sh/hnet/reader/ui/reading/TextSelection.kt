package sh.hnet.reader.ui.reading

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.document.PageSize
import sh.hnet.reader.pages.PageRect
import sh.hnet.reader.text.Box
import sh.hnet.reader.text.NOWHERE
import sh.hnet.reader.text.Passage
import sh.hnet.reader.text.PassageDrag
import sh.hnet.reader.text.SelectableText
import sh.hnet.reader.text.copied

/** The text of a page as it can be selected, with the exact [edges] of the letters asked for so far, by its words. */
@Stable
class SelectablePage(val page: Int, val size: PageSize, val hasWords: Boolean, val text: SelectableText) {
    val edges = mutableStateMapOf<Int, IntArray>()
    val asked = HashSet<Int>()
}

/** What is selected: a [passage] of one page. */
class SelectedText(val on: SelectablePage, val passage: Passage) {
    /** What it covers, line by line, in the page's units. */
    fun boxes(): List<Box> = on.text.boxes(passage, on.edges::get)

    /** The room it takes on the page. */
    val bounds: Box by lazy { boxes().reduce(Box::union) }
}

/** One of the two drops under the ends of the selected text; [pointsLeft]: the top left corner is the one at the text. */
class Handle(val box: Rect, val pointsLeft: Boolean)

/** What a long press has come to. */
enum class LongPress { SELECTED, NOTHING, PICTURE }

/**
 * The text selected in a document (LOGIKA §5f), and the finger that changes it. All points are the page view's own; everything belongs to the main thread. Kept with the document, so it survives a turn.
 */
@Stable
class TextSelection(private val document: DocumentState, private val scope: CoroutineScope) {
    var current by mutableStateOf<SelectedText?>(null)
        private set

    private var drag by mutableStateOf<PassageDrag?>(null)

    /** A finger is changing it. */
    val isChanging: Boolean get() = drag != null

    /** It is on a page beside the one shown alone: nothing of it is to be seen, though the strip of previews may lie where it would be. */
    val isAside: Boolean get() = current?.let { document.viewport?.isAside(it.on.page) } == true

    /** Where the finger is, once it has moved. */
    private var finger by mutableStateOf<Offset?>(null)

    /** From the finger to the point of the text it means: a handle hangs under its line. */
    private var grip = Offset.Zero

    private var read: SelectablePage? = null

    /** A finger rests on the page: by the time it is a long press the words may be there. */
    fun prepare(at: Offset) {
        document.pageAt(at)?.let(document::holdText)
    }

    /** Selects the word under a long press, once the words are read. */
    suspend fun select(at: Offset): LongPress {
        val page = document.pageAt(at) ?: return LongPress.NOTHING
        val on = read(page) ?: return LongPress.NOTHING
        if (on.text.items.isEmpty()) return if (!on.hasWords && document.hasPictures(page)) LongPress.PICTURE else LongPress.NOTHING
        val (x, y) = document.viewport?.rect(page)?.let { onPage(on, it, at) } ?: return LongPress.NOTHING
        val item = on.text.pressed(x, y) ?: return LongPress.NOTHING
        val drag = PassageDrag.ofWord(on.text, item)
        this.drag = drag
        grip = Offset.Zero
        finger = null
        change(SelectedText(on, drag.passage))
        return LongPress.SELECTED
    }

    /** The text of a page; null when it can't be read. */
    suspend fun read(page: Int): SelectablePage? {
        read?.takeIf { it.page == page }?.let { return it }
        val words = document.words(page) ?: return null
        val text = withContext(Dispatchers.Default) { SelectableText(words.words) }
        return SelectablePage(page, words.size, words.words.isNotEmpty(), text).also { read = it }
    }

    /** Takes the handle at a point, the nearer one of two. [size]: how large they are drawn; [reach]: how far from the middle of one the finger may be. */
    fun take(at: Offset, size: Float, reach: Float): Boolean {
        val selected = current ?: return false
        val isEnd = listOf(true, false).mapNotNull { end -> handle(end, size)?.let { end to it.box.center - at } }
            .filter { (_, away) -> abs(away.x) <= reach && abs(away.y) <= reach }
            .minByOrNull { (_, away) -> away.getDistanceSquared() }?.first ?: return false
        val edge = edge(selected, isEnd) ?: return false
        drag = PassageDrag.ofHandle(selected.on.text, selected.passage, isEnd)
        grip = edge.center - at
        finger = null
        return true
    }

    /** The finger goes on to a point. True when this has changed what is selected. */
    fun moveTo(at: Offset): Boolean {
        val drag = drag ?: return false
        val selected = current ?: return false
        finger = at
        val (item, place) = under(selected.on, at + grip) ?: return false
        drag.moveTo(item, place)
        ask(selected.on, item)
        if (drag.passage == selected.passage) return false
        change(SelectedText(selected.on, drag.passage))
        return true
    }

    /** The word a point means, and the edge of a letter in it. Over another page it is the beginning or the end of this one. */
    private fun under(on: SelectablePage, at: Offset): Pair<Int, Int>? {
        val text = on.text
        val over = document.pageAt(at) ?: on.page
        if (over > on.page) return text.items.lastIndex to text.items.last().end
        if (over < on.page) return 0 to 0
        val (x, y) = document.viewport?.rect(on.page)?.let { onPage(on, it, at) } ?: return null
        val item = text.nearest(x, y) ?: return null
        return item to text.letterAt(item, x, on.edges[item])
    }

    private fun change(selected: SelectedText) {
        current = selected
        // Its ends may lie within words: a comma after the last one isn't selected
        val text = selected.on.text
        val first = text.itemAt(selected.passage.start)
        val last = text.itemAt(selected.passage.end - 1)
        if (selected.passage.start > text.items[first].start) ask(selected.on, first)
        if (selected.passage.end < text.items[last].end) ask(selected.on, last)
    }

    /** Asks where the letters of a word are, for a mark that isn't a selection; returns once it is known. */
    suspend fun learn(on: SelectablePage, item: Int) {
        val word = on.text.items[item].word
        if (word.from == NOWHERE || word.letters < 2 || !on.asked.add(item)) return
        document.letters(on.page, word)?.let { on.edges[item] = it }
    }

    /** Asks the system where the letters of a word are; until it says, they are taken as equally wide. */
    private fun ask(on: SelectablePage, item: Int) {
        val word = on.text.items[item].word
        if (word.from == NOWHERE || word.letters < 2 || !on.asked.add(item)) return
        scope.launch {
            on.edges[item] = document.letters(on.page, word) ?: return@launch
            // The finger hasn't moved, only its place in the word is known better now
            val at = finger ?: return@launch
            val drag = drag ?: return@launch
            val selected = current?.takeIf { it.on === on } ?: return@launch
            val (now, place) = under(on, at + grip) ?: return@launch
            if (now != item) return@launch
            drag.settle(item, place)
            if (drag.passage != selected.passage) change(SelectedText(on, drag.passage))
        }
    }

    /** The finger was lifted. */
    fun end() {
        drag = null
        finger = null
    }

    fun clear() {
        end()
        current = null
    }

    val isWholePage: Boolean get() = current?.let { it.passage == it.on.text.whole } == true

    fun selectPage() {
        val on = current?.on ?: return
        on.text.whole?.let { change(SelectedText(on, it)) }
    }

    /** The page it is on, and the index of its first letter there, as the system counts them; 0 when it isn't known. */
    val beginning: Pair<Int, Int>?
        get() = current?.let { selected ->
            val item = selected.on.text.items[selected.on.text.itemAt(selected.passage.start)]
            selected.on.page to if (item.word.from == NOWHERE) 0 else item.word.from + selected.passage.start - item.start
        }

    /** As it goes to other apps: with whole paragraphs. */
    suspend fun text(): String? = current?.let { withContext(Dispatchers.Default) { it.on.text.copied(it.passage) } }

    // On the screen

    private fun onPage(on: SelectablePage, rect: PageRect, at: Offset): Pair<Int, Int> =
        ((at.x - rect.left) / rect.width * on.size.width).roundToInt() to ((at.y - rect.top) / rect.height * on.size.height).roundToInt()

    /** The edge of the selected text at its end or at its beginning, as high as the line. */
    private fun edge(selected: SelectedText, isEnd: Boolean): Rect? {
        val on = selected.on
        val rect = document.viewport?.rect(on.page) ?: return null
        val edge = on.text.edge(if (isEnd) selected.passage.end else selected.passage.start, isEnd, on.edges::get)
        val x = rect.left + edge.x.toFloat() / on.size.width * rect.width
        return Rect(x, rect.top + edge.top.toFloat() / on.size.height * rect.height, x, rect.top + edge.bottom.toFloat() / on.size.height * rect.height)
    }

    /** The drop at one end, [size] wide and high: outside the text, and on the other side where the screen ends. */
    fun handle(isEnd: Boolean, size: Float): Handle? {
        val selected = current ?: return null
        val view = document.viewport?.takeUnless { isAside } ?: return null
        val edge = edge(selected, isEnd) ?: return null
        val width = view.frame.width
        val toRight = if (isEnd) edge.right + size <= width else edge.left < size
        val left = if (toRight) edge.left else edge.left - size
        val top = edge.bottom + MARK_PART * edge.height
        return Handle(Rect(left, top, left + size, top + size), pointsLeft = toRight)
    }

    /** Where all of it is, with the handles, [size] high. */
    fun area(size: Float): Rect? {
        val selected = current ?: return null
        val on = selected.on
        val rect = document.viewport?.rect(on.page) ?: return null
        fun across(x: Int) = rect.left + x.toFloat() / on.size.width * rect.width
        fun down(y: Int) = rect.top + y.toFloat() / on.size.height * rect.height
        val bounds = selected.bounds
        val end = handle(isEnd = true, size)?.box?.bottom ?: 0f
        return Rect(across(bounds.left), down(bounds.top), across(bounds.right), max(down(bounds.bottom), end))
    }

    /** What the magnifier shows: the line being changed, at the finger. */
    fun lens(): Offset {
        val at = finger ?: return Offset.Unspecified
        val isEnd = drag?.movesEnd ?: return Offset.Unspecified
        val selected = current ?: return Offset.Unspecified
        val edge = edge(selected, isEnd) ?: return Offset.Unspecified
        val on = selected.on
        val rect = document.viewport?.rect(on.page) ?: return Offset.Unspecified
        val line = on.text.items[on.text.itemAt(if (isEnd) selected.passage.end - 1 else selected.passage.start)].row.box
        val left = rect.left + line.left.toFloat() / on.size.width * rect.width
        val right = rect.left + line.right.toFloat() / on.size.width * rect.width
        return Offset((at.x + grip.x).coerceIn(left, max(left, right)), edge.center.y)
    }

    /**
     * How strongly the finger pulls the page on from its edges, from -1 to 1 each way; the closer to an edge of the view, the more, beginning [zone] pixels from it. Never on to another page, and sideways only where the text goes on (LOGIKA §5f, Z5).
     */
    fun pull(zone: Float, side: Float): Offset {
        val at = finger ?: return Offset.Zero
        val selected = current ?: return Offset.Zero
        val view = document.viewport ?: return Offset.Zero
        val on = selected.on
        val rect = view.rect(on.page)
        val paper = view.window(on.page)
        val top = view.frame.top.toFloat()
        val bottom = view.frame.height.toFloat()
        val high = min(zone, (bottom - top) / 5)
        // The toolbar lies over the end of the view: the text comes up from under it
        val low = min(max(zone, view.frame.bottom.toFloat()), (bottom - top) / 3)
        val down = when {
            at.y > bottom - low && paper.bottom > bottom - low -> (at.y - bottom + low) / low
            at.y < top + high && paper.top < top -> (at.y - top - high) / high
            else -> 0f
        }
        val isEnd = drag?.movesEnd == true
        val block = on.text.blockAt(if (isEnd) selected.passage.end - 1 else selected.passage.start)
        val width = view.frame.width.toFloat()
        val across = when {
            at.x > width - side && rect.left + block.right.toFloat() / on.size.width * rect.width > width - side / 2 -> (at.x - width + side) / side
            at.x < side && rect.left + block.left.toFloat() / on.size.width * rect.width < side / 2 -> (at.x - side) / side
            else -> 0f
        }
        return Offset(across.coerceIn(-1f, 1f), down.coerceIn(-1f, 1f))
    }

    /** The page goes on by [step] under the finger that rests at its edge. True when this has changed what is selected. */
    fun pullBy(step: Offset): Boolean {
        val at = finger ?: return false
        return document.drag(-step) != Offset.Zero && moveTo(at)
    }

    companion object {
        /** The mark is this much of a line's height higher than the line at both edges, so that those of two lines meet. */
        const val MARK_PART = 0.12f
    }
}
