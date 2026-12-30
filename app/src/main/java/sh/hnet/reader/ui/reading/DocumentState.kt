package sh.hnet.reader.ui.reading

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as PixelColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Velocity
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import sh.hnet.reader.BuildConfig
import sh.hnet.reader.document.DocumentFormat
import sh.hnet.reader.document.DocumentGuide
import sh.hnet.reader.document.DocumentSource
import sh.hnet.reader.document.PageSize
import sh.hnet.reader.document.PageText
import sh.hnet.reader.document.TextSetter
import sh.hnet.reader.document.pixels
import sh.hnet.reader.document.showsAnnotations
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.Demand
import sh.hnet.reader.pages.Frame
import sh.hnet.reader.pages.Jump
import sh.hnet.reader.pages.Margins
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageEngine
import sh.hnet.reader.pages.PageLayout
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.PageLook
import sh.hnet.reader.pages.Picture
import sh.hnet.reader.pages.PictureKey
import sh.hnet.reader.pages.Piece
import sh.hnet.reader.pages.Pixels
import sh.hnet.reader.pages.Place
import sh.hnet.reader.pages.RenderPlan
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.pages.Thumbnails
import sh.hnet.reader.pages.Viewport
import sh.hnet.reader.pages.WayBack
import sh.hnet.reader.pages.Work
import sh.hnet.reader.pages.linkUnder
import sh.hnet.reader.pages.printOn
import sh.hnet.reader.text.ReadingColumn
import sh.hnet.reader.text.Word
import sh.hnet.reader.ui.components.ErrorDetails

/**
 * An open document and where the reader is in it. Lives in the view model, so a turn or another theme doesn't open the document again. Everything here belongs to the main thread, except [next] and [needed], which the engine calls on its own.
 *
 * @param saved The place to open it at, [savedPage] the page that was read there
 * @param guide What leads around the document; closed with it
 * @param scope The view model's, on the main thread
 * @param dark Whether its pages are dark from the first one on
 * @param margins How its pages are cropped from the first one on; null when they are shown whole
 * @param opened When the opening began ([SystemClock.elapsedRealtime]), for the times of a debug build
 */
@Stable
class DocumentState(source: DocumentSource, guide: DocumentGuide, val pageCount: Int, val firstSize: PageSize, private val saved: Place?, private val savedPage: Int?, private val engine: PageEngine, private val scope: CoroutineScope, dark: Boolean, margins: Margins?, private val opened: Long, texts: TextSetter) : PageEngine.Client {
    private val id = ids.incrementAndGet()

    val format: DocumentFormat = source.format

    /** Whether annotations can be added on this phone (LOGIKA §5i, A12) and to this kind of document (§5j, V11). */
    val takesAnnotations: Boolean get() = format == DocumentFormat.PDF && showsAnnotations

    /** Another one once annotations were saved, or while some of the file are being changed: [renew]. */
    @Volatile
    private var source = source

    var guide by mutableStateOf(guide)
        private set

    @Volatile
    var isClosed = false
        private set
    private var layout = PageLayout.of(pageCount, ratio(firstSize)).cropped(margins, emptyMap())

    /** Null until the view has a size. */
    var viewport by mutableStateOf<Viewport?>(null)
        private set

    /** Where a jump has led to, while the view stands there: near the end, or among low pages, another page may cover more of the screen. */
    private var asked by mutableStateOf<Spot?>(null)

    val currentPage by derivedStateOf { asked?.page ?: viewport?.currentPage() ?: saved?.page?.coerceIn(0, pageCount - 1) ?: 0 }

    /** The table of contents, an empty one when the document has none; null while it is being read. */
    var contents by mutableStateOf<Contents?>(null)
        private set

    /** The entry of the contents that is being read (LOGIKA §5c, S4). */
    val currentEntry by derivedStateOf { contents?.current(asked, viewport?.spotAt(READING_LINE)) }

    // By pages: those that have been on the screen
    private val links = HashMap<Int, List<PageLink>>()

    /** The annotations the file has, by pages, in the same way. */
    private val annotated = mutableStateMapOf<Int, FilePage>()

    /** The link a finger is on, with its page. */
    var pressed by mutableStateOf<Pair<Int, PageLink>?>(null)

    private val wayBack = WayBack()

    /** Whether Back leads somewhere within the document: always, unless it stands at its beginning with no jump to take back. */
    var canGoBack by mutableStateOf(false)
        private set

    /** Whether there is a jump to take back. */
    var canReturn by mutableStateOf(false)
        private set

    /** The part of the contents sheet used last; null until one is chosen. */
    var part by mutableStateOf<ContentsPart?>(null)

    /** Dark pages (SPEC §6.4). */
    var dark by mutableStateOf(dark)
        private set

    /** What [dark] will be as soon as the pages on the screen are ready for it. */
    private var wantsDark by mutableStateOf(dark)

    /** What of a page isn't turned over in dark pages; read only for them. */
    private val looks = mutableStateMapOf<Int, PageLook>()

    /** How wide the pictures were in which [looks] were found: a small preview hides small photos. */
    private val looksFrom = HashMap<Int, Int>()

    /** How the pages are cropped; null when they are shown whole (LOGIKA §5h, M). */
    var margins by mutableStateOf(margins)
        private set

    /** What [margins] will be as soon as the pages on the screen have been looked at. */
    private var wantsMargins by mutableStateOf(margins)

    /** How the pages could be cropped; null until enough of them have been looked at. */
    var foundMargins by mutableStateOf<Margins?>(null)
        private set
    private var finding: Job? = null

    /** Where there is anything on a page, null for a blank one: only of pages looked at for cropping. */
    private val prints = mutableStateMapOf<Int, PageBox?>()

    /** How wide the pictures were in which [prints] were found: a small one may hide something. */
    private val printsFrom = HashMap<Int, Int>()

    // By the grid that shows them: while the strip takes over from the sheet there are two for a moment
    private val grids = LinkedHashMap<Any, Thumbnails>()

    /** The small pages shown now, by the grid opened last, if any is. */
    private var thumbnails by mutableStateOf<Thumbnails?>(null)

    /** Whether the strip of pages stands beside the page (SPEC §6.10.4). Kept through a turn, not remembered with the document. */
    var beside by mutableStateOf(false)
        private set

    /** The page the strip opens at when the search goes on from the sheet; null for the current one, in the middle. */
    var besideFrom: Int? = null

    /** How many times the strip was opened: each time it begins anew. */
    var besideOpenings by mutableIntStateOf(0)
        private set

    /** Pages that couldn't be drawn, with what the system said. */
    val failures = mutableStateMapOf<Int, ErrorDetails>()

    /** Those whose small picture for the grid couldn't: the page itself may still be fine. */
    val thumbnailFailures = mutableStateSetOf<Int>()

    /** Grows with every new picture, so that drawing reads the memory again. */
    var drawn by mutableIntStateOf(0)
        private set

    /** Moving by itself after a drag. */
    var flinging = false
        private set

    private var moving = false

    // Each orientation remembers its own zoom while the document is open (SPEC §6.5)
    private val zooms = HashMap<Boolean, Double>()

    // The place the document was opened at or had before a turn, until the reader moves. It can't always be shown at once: near the end of the document another screen has less under it, and pages not measured yet may make the document look shorter than it is
    private var held: Place? = saved

    /** The place the reader had in the continuous view when they changed to one page: it comes back with that view, unless they have moved since. */
    private var before: Place? = null

    /** A jump under way: until it is over, what is drawn is the place it goes to. */
    private var jump: Jump? = null

    /** How far the scroller's thumb is during a jump; it doesn't leap with the pages. */
    private var sweep by mutableStateOf<Double?>(null)

    /** How much of the way through the document is behind, from 0 to 1. */
    val progress: Double get() = sweep ?: viewport?.progress ?: 0.0

    /** What moves the page by itself, a fling or a jump: one at a time, and none under a finger. */
    private var motion: Job? = null

    /** Where a jump goes: the place, and the point that was asked for. */
    private var target by mutableStateOf<Pair<Place, Spot?>?>(null)

    /** [currentPage], during a jump already the one it goes to. */
    val aimedPage by derivedStateOf { target?.let { (place, spot) -> spot?.page ?: jump?.end(layout)?.currentPage() ?: place.page } ?: currentPage }

    /** A jump is on its way. */
    val isJumping: Boolean get() = target != null

    /** The view's size now; what moves the page may still count in the one it began in. */
    private var frame: Frame? = null

    /** The view's size once the strip has opened or closed: pages are drawn for that one only, not for each step on the way. */
    private var rest by mutableStateOf<Frame?>(null)

    /** How wide the soft pages of the view are, 0 while it has no size. */
    val softWidth by derivedStateOf { (rest ?: viewport?.frame)?.let { RenderPlan.softWidth(it) } ?: 0 }

    /** What is to be done when the old place goes from the screen, until it has. */
    private var leaving: (() -> Unit)? = null

    private var calm: Job? = null

    /** Where a double tap's zoom ends, while it runs. */
    private var zoomEnd: Viewport? = null

    val zooming: Boolean get() = zoomEnd != null

    // The words of the pages tapped last, for the columns
    private val texts = object : LinkedHashMap<Int, Deferred<PageText?>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Int, Deferred<PageText?>>): Boolean = size > 4
    }

    // The page a finger rests on that may be about to select: a tap that comes to its end in the meantime doesn't drop the words
    private var heldText: Int? = null

    /** The text selected on one of the pages. */
    val selection = TextSelection(this, scope)

    val search = DocumentSearch(this, { this.source }, engine, scope, pageCount)

    /** What the reader adds to the document. */
    val annotations = DocumentAnnotations(this, texts, scope)

    /** Grows when the reader goes to another place in the document, not when the search does. */
    var moves = 0
        private set

    fun place(): Place? = viewport?.let { view -> held?.copy(zoom = view.zoom) ?: view.place() } ?: saved

    /** The place to open the document at next time, with its page: the one on the screen, or the one a jump is on its way to. */
    fun placeToKeep(): Pair<Place, Int>? = target?.let { (place, spot) -> place to (spot?.page ?: place.page) } ?: place()?.let { it to currentPage }

    // For the engine's thread

    @Volatile
    private var demand: Demand? = null

    @Volatile
    private var active = false
    private val measured: MutableSet<Int> = ConcurrentHashMap.newKeySet<Int>().apply { add(0) }
    private val skipped: MutableSet<Piece> = ConcurrentHashMap.newKeySet()

    /** Pieces there was no memory for the first time. */
    private val retried = HashSet<Piece>()

    // Sizes read but not told to the view yet
    private val sizes = HashMap<Int, Double>()
    private var firstPieceLogged = false
    private var slowest = 0L

    /** What is read around the document, for as long as it is open. */
    private val reading = scope.launch {
        launch { contents = this@DocumentState.guide.contents() }
        launch {
            snapshotFlow { this@DocumentState.guide to viewport?.visiblePages() }.collectLatest { (guide, pages) ->
                pages?.forEach { page ->
                    if (page !in links) guide.links(page).let { if (guide === this@DocumentState.guide) links[page] = it }
                    if (page !in annotated) guide.annotated(page)?.let { if (guide === this@DocumentState.guide) annotated[page] = FilePage.of(page, it) }
                }
            }
        }
        // Asked anew after each page: one whose picture went away in the meantime comes again
        launch { while (true) lookAt(snapshotFlow { pageToLookAt() }.filterNotNull().first()) }
        launch { while (true) check(snapshotFlow { pageToCheck() }.filterNotNull().first()) }
    }

    init {
        engine.add(this)
    }

    private fun show(next: Viewport) {
        // An animation starts from an older view; sizes of pages may have been read since, and the bar or the strip may have moved
        val now = frame ?: next.frame
        val shown = if (next.frame == now && next.layout === layout) next else next.into(layout, now)
        viewport = shown
        // Moved by the reader, not by a jump
        if (jump == null) {
            wayBack.readAt(shown.currentPage())
            tellWayBack()
        }
        publish()
    }

    /** What is on the screen, or will be once the jump under way is over. */
    private val shownLast: Viewport? get() = jump?.end(layout) ?: viewport

    /** Whether [place] is the document's beginning. Not what the screen shows: turned, all of a short document may fit, with the place read before the turn still held. */
    fun isStart(place: Place): Boolean = viewport?.isStart(place) ?: (place == Place.START)

    private fun tellWayBack() {
        canReturn = wayBack.last != null
        canGoBack = canReturn || shownLast?.isAtStart == false
    }

    private fun publish() {
        demand = shownLast?.let { Demand(atRest(it), moving, thumbnails, byKeys) }
        engine.wake()
    }

    private fun atRest(view: Viewport): Viewport = rest?.takeIf { it != view.frame }?.let { Viewport.at(layout, it, (held ?: view.place()).copy(zoom = view.zoom)) } ?: view

    // Dark pages

    /** Turns the dark pages on or off, all pages on the screen at once and without a blank one in between. */
    fun darken(value: Boolean) {
        if (wantsDark == value) return
        wantsDark = value
        scope.launch {
            if (value) withTimeoutOrNull(PAGES_WAIT_MILLIS) { snapshotFlow { pageToLookAt(onlyVisible = true) }.first { it == null } }
            if (wantsDark == value) dark = value
        }
    }

    /** What is known of a page for dark pages, null until it is. */
    fun look(page: Int): PageLook? = looks[page]

    /** The next page drawn but not looked at, or only in a much smaller picture than there is now: those on the screen first. */
    private fun pageToLookAt(onlyVisible: Boolean = false): Int? {
        drawn
        if (!wantsDark) return null
        val visible = viewport?.visiblePages() ?: return null
        val others = if (onlyVisible) emptyList() else thumbnails?.shown.orEmpty() + listOf(visible.last + 1, visible.first - 1)
        return (visible + others).firstOrNull { page -> if (page in looks) (looksFrom[page] ?: Int.MAX_VALUE) * 3L / 2 < softWidth && picture(Piece.Soft(page, softWidth)) != null else soft(page) != null }
    }

    /** The view's soft page, else the widest of the others. */
    private fun soft(page: Int): Piece.Soft? =
        Piece.Soft(page, softWidth).takeIf { picture(it) != null } ?: engine.pictures.keys { it.document == id && it.piece.page == page && it.piece is Piece.Soft }.map { it.piece as Piece.Soft }.maxByOrNull { it.width }

    private suspend fun CoroutineScope.lookAt(page: Int) {
        val pictures = async { guide.pictures(page) }
        val known = page in looks
        val soon = withTimeoutOrNull(LOOK_WAIT_MILLIS) { pictures.await() }
        if (soon != null) return lookAt(page, soon, known)
        // A file that takes long to read, a damaged one: until then print, or as it was seen in a smaller picture
        if (!known) looks[page] = PageLook.PLAIN
        looksFrom.remove(page)
        launch { lookAt(page, pictures.await(), known) }
    }

    /** When the page's picture has gone from memory the page is looked at once it is drawn again; until then it stays unknown, or as it was [known]. */
    private suspend fun lookAt(page: Int, pictures: List<PageBox>, known: Boolean) {
        if (pictures.isEmpty()) {
            looks[page] = PageLook.PLAIN
            looksFrom.remove(page)
            return
        }
        val soft = soft(page)
        val image = soft?.let { picture(it) }?.image?.asAndroidBitmap()
        if (image == null) {
            if (known) looksFrom[page] = 0 else looks.remove(page)
            return
        }
        looks[page] = withContext(Dispatchers.Default) { PageLook.of(image.pixels(), pictures) }
        looksFrom[page] = soft.width
    }

    // Cropped margins

    /** Crops the pages, or shows them whole again: the same line stays at the top, at the zoom of 1. Those on the screen are looked at before, so that none is blank in between. */
    fun crop(value: Margins?) {
        if (wantsMargins == value) return
        wantsMargins = value
        scope.launch {
            if (value != null) withTimeoutOrNull(PAGES_WAIT_MILLIS) { snapshotFlow { pageToCheck(onlyVisible = true) }.first { it == null } }
            if (wantsMargins != value || margins == value) return@launch
            margins = value
            finishZoom()
            endJump()
            stopMoving()
            zooms.clear()
            before = before?.copy(zoom = 1.0)
            wayBack.dropZoom()
            val view = viewport
            val place = held ?: view?.place()?.let { if (view.isStart(it)) Place.START else it }
            layout = layout.cropped(value, prints)
            if (view == null || place == null) return@launch
            held = place
            show(Viewport.at(layout, view.frame, place.copy(zoom = 1.0)))
        }
    }

    /** The next page drawn but not looked at: those on the screen first, or those a jump goes to. */
    private fun pageToCheck(onlyVisible: Boolean = false): Int? {
        drawn
        target
        if (wantsMargins == null) return null
        val visible = shownLast?.visiblePages() ?: return null
        val others = if (onlyVisible) emptyList() else listOf(visible.last + 1, visible.first - 1)
        return (visible + others).firstOrNull { (it !in prints || (printsFrom[it] ?: Int.MAX_VALUE) * 3L / 2 < softWidth) && picture(Piece.Soft(it, softWidth)) != null }
    }

    /** Nothing on a page is ever cut: it isn't shown before this (M4). */
    private suspend fun check(page: Int) {
        val width = softWidth
        val image = picture(Piece.Soft(page, width))?.image?.asAndroidBitmap() ?: return
        // The width asked for: the picture of a very long page is narrower, and the page would be looked at again without end
        learn(page, withContext(Dispatchers.Default) { printOn(image.pixels()) }, width)
    }

    private fun learn(page: Int, print: PageBox?, width: Int) {
        if (width < (printsFrom[page] ?: 0)) return
        printsFrom[page] = width
        prints[page] = print
        if (margins != null) layOut(layout.cropped(margins, prints))
    }

    /** How much larger the text gets with [margins] in the view of now, in percent. */
    fun gain(margins: Margins): Int = viewport?.gain(margins) ?: margins.gain

    /** Looks at pages from all of the document for [foundMargins], in turns with the drawing (M2). */
    fun findMargins() {
        if (finding != null) return
        finding = scope.launch {
            val width = snapshotFlow { softWidth }.first { it > 0 }
            val samples = Margins.pagesToLookAt(pageCount).mapNotNull { sample(it, width) }
            foundMargins = withContext(Dispatchers.Default) { Margins.of(samples) }
        }
    }

    private suspend fun sample(page: Int, width: Int): Margins.Sample? = try {
        val (ratio, pixels) = engine.runInSteps(sequence<Pair<Double, Pixels>?> {
            val soft = Piece.Soft(page, width)
            val ratio = ratio(source.size(page))
            val pixels = try {
                (picture(soft)?.image?.asAndroidBitmap() ?: picture(soft, ratio)).pixels()
            } catch (e: OutOfMemoryError) {
                throw IllegalStateException(e)
            }
            // The document may have left the screen, and its memory been given back, while its pages are still looked at
            if (!active) source.trim()
            yield(ratio to pixels)
        })
        val print = withContext(Dispatchers.Default) { printOn(pixels) }
        learn(page, print, width)
        Margins.Sample(page, ratio, print)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A page that can't be drawn has no say in it
        null
    }

    /** The section a page is in, by the entry of the contents read at the reading line when the page has just been opened; null without one. */
    fun sectionOf(page: Int): String? = contents?.run { at(Spot(page, READING_LINE))?.let { entries[it].title }?.takeIf { it.isNotBlank() } }

    /** The pages a [grid] shows; null when it is gone. */
    fun showThumbnails(grid: Any, shown: Thumbnails?) {
        if (shown == null) grids.remove(grid) else grids[grid] = shown
        val last = grids.values.lastOrNull()
        if (thumbnails == last) return
        thumbnails = last
        publish()
    }

    // The strip of pages

    /** Opens the strip where the grid of the contents sheet stands: with the current page second when that one is seen there. */
    fun openBeside() {
        val seen = thumbnails?.shown
        besideFrom = seen?.firstOrNull()?.takeIf { currentPage !in seen }
        besideOpenings++
        beside = true
    }

    fun closeBeside() {
        if (!beside) return
        beside = false
        endTries()
    }

    /** The strip, or the search, is closed: the places looked at from it were one jump. */
    fun endTries() {
        // The last one, still waiting for its page to be drawn, belongs to them
        leaving?.invoke()
        wayBack.triesOver(shownLast?.currentPage() ?: aimedPage)
        // Back where the search began: nothing to go back to
        val step = wayBack.last
        val view = shownLast
        if (step != null && view != null && step.sideways == view.frame.sideways && !Jump(view, placeOf(step, view)).isAway) wayBack.forget()
        tellWayBack()
    }

    private fun setMoving(value: Boolean) {
        if (moving == value) return
        moving = value
        publish()
    }

    // The view

    /** The view has another size, or another room at its edges. [rest]: the one it will have in a moment, when it is on its way there. */
    fun frameChanged(frame: Frame, rest: Frame = frame) {
        val known = this.rest == rest
        this.rest = rest
        if (viewport?.frame == frame) {
            if (!known) publish()
            return
        }
        val before = viewport
        if (before == null) {
            this.frame = frame
            // Written down in the continuous view, perhaps
            if (frame.isAlone) held = held?.let { alone(it, savedPage ?: it.page) }
            return show(Viewport.at(layout, frame, held ?: Place.START))
        }
        // A zoom or a jump goes on while the bar or the strip moves
        if ((target != null || zoomEnd != null) && !before.frame.isTurned(frame)) {
            this.frame = frame
            return show(before)
        }
        finishZoom()
        val old = viewport ?: before
        this.frame = frame
        // A jump is made in the old frame: in the new one it is over
        endJump()
        // The bar comes back over the document's end: that stays clear of the toolbar
        val place = if (old.frame.isAlone != frame.isAlone) otherView(old, frame) else held ?: if (rest.top > old.frame.top && !old.frame.isTurned(rest)) old.placeUnder(rest) else old.place()
        held = place
        zooms[old.frame.sideways] = old.zoom
        val zoom = if (old.frame.sideways == frame.sideways) old.zoom else zooms[frame.sideways] ?: 1.0
        show(old.into(layout, frame, place.copy(zoom = zoom)))
    }

    /** The jump under way, if there is one, is where it was going. */
    private fun endJump() {
        val (place, spot) = target ?: return
        leaving?.invoke()
        stopMoving()
        held = place
        asked = spot
    }

    /** Whether [other] is that of a phone turned, of another window or of the other view, not only with another room for the bar or the strip. */
    private fun Frame.isTurned(other: Frame): Boolean = sideways != other.sideways || height != other.height || isAlone != other.isAlone

    private val Frame.isAlone: Boolean get() = leaf != null

    private fun alone(place: Place, page: Int): Place = if (place.page == page) place else place.copy(page = page, down = 0.0, across = layout.across(page, layout.shownAcross(place.page, place.across)))

    /** The place to keep when the pages are shown the other way: the same page, and the same line of it where it can be seen (LOGIKA §5h, J5). */
    private fun otherView(old: Viewport, frame: Frame): Place {
        val place = held ?: old.place()
        val page = asked?.page ?: old.currentPage()
        // Near the end of the document the page may stand lower than under the top bar
        asked = Spot(page)
        if (frame.isAlone) {
            before = place
            return alone(place, page)
        }
        return before.also { before = null } ?: if (!old.isTop(place)) place else Viewport.at(layout, frame, place).topOf(page)
    }

    /** Moves the page with the finger by [delta]; returns how much of it the page took. */
    fun drag(delta: Offset): Offset {
        val old = viewport ?: return Offset.Zero
        val next = old.movedBy(-delta.x.toDouble(), -delta.y.toDouble())
        if (next.x == old.x && next.y == old.y) return Offset.Zero
        byKeys = false
        moves++
        leavePlace()
        show(next)
        return Offset((old.x - next.x).toFloat(), (old.y - next.y).toFloat())
    }

    // One page at a time

    /** One page is shown at a time (SPEC §6.2.4). */
    val isOnePage: Boolean get() = viewport?.frame?.isAlone == true

    /** Where the pages are, counted in pages. */
    val position: Double get() = viewport?.position ?: 0.0

    /** A page is on its way, or was left half way. */
    val isBetweenPages: Boolean get() = viewport?.isBetweenPages == true

    /** Moves the page with the finger, and from its edge on to the next one; returns how much of [delta] was used, all of it where there is no edge of the document to show. [from]: the page the finger has begun on. */
    fun swipe(delta: Offset, from: Int): Offset {
        val old = viewport ?: return Offset.Zero
        val slid = old.slidBy(-delta.x.toDouble(), -delta.y.toDouble(), from)
        if (slid.view.position != old.position || slid.view.x != old.x || slid.view.y != old.y) {
            moves++
            leavePlace()
            show(slid.view)
        }
        val isAtEdge = slid.view.position <= 0 || slid.view.position >= pageCount - 1
        return Offset(if (isAtEdge) -slid.dx.toFloat() else delta.x, if (slid.view.isBetweenPages) delta.y else -slid.dy.toFloat())
    }

    /** The last page was turned with a key, not with a finger: the next one will be, too. */
    private var byKeys = false

    /** A finger moves the page: keys don't. */
    var isDragged by mutableStateOf(false)

    /** The finger has let go between two pages at [velocity] pixels a second, one quicker than [least] turning the page; [from] and [began] as in [Viewport.pageAfter]. */
    suspend fun settle(velocity: Float, from: Int, began: Double, least: Float, spec: AnimationSpec<Float>) {
        val view = viewport?.takeIf { it.isBetweenPages } ?: return
        byKeys = false
        val page = view.pageAfter(if (velocity < -least) 1 else if (velocity > least) -1 else 0, from, began)
        val way = (page - view.position) * view.step
        val place = view.standing(page)
        // As a part of the way in a second
        move(null, spec, speed = if (abs(way) < 1) 0f else (-velocity / way).toFloat(), to = { place }) { _, _ -> }
        readOn()
    }

    /** A key: to the next page or the one before (LOGIKA §5h, G2, G3). Pressed again on the way it goes on from where that leads. No jump that could be taken back. */
    suspend fun turnPage(isForward: Boolean, spec: AnimationSpec<Float>) {
        // A finger has the page or draws on it, or has just let it go
        if (isDragged || selection.isChanging || annotations.isStroking || isBetweenPages && !isJumping) return
        finishZoom()
        if (isOnePage) {
            val place = shownLast?.pressed(isForward) ?: return
            byKeys = true
            moves++
            move(null, spec, to = { place }) { _, _ -> }
        } else {
            // As the scroller when it is let go (the owner, 28 Dec 2026)
            val page = aimedPage + if (isForward) 1 else -1
            if (page >= pageCount) return
            byKeys = true
            moves++
            goTo(page, spec)
        }
        readOn()
    }

    /** The page was changed by reading on: a jump far behind is forgotten. */
    private fun readOn() {
        wayBack.readAt(currentPage)
        tellWayBack()
    }

    /** Goes to the beginning of [page] at the same zoom, as the scroller does when it is let go: no jump that could be taken back. [from]: where its thumb is, when not at the place left. */
    suspend fun goTo(page: Int, spec: AnimationSpec<Float>, from: Double? = null) {
        val spot = Spot(page.coerceIn(0, pageCount - 1))
        move(spot, spec, from = from, to = { it.placeOf(spot) }) { _, _ -> }
    }

    /** Goes to [spot], which the reader has asked for, and remembers the place left (SPEC §6.8.3); [onLeft] when there is something to go back to. [tries]: one of the pages tried from the strip. */
    suspend fun jumpTo(spot: Spot, spec: AnimationSpec<Float>, tries: Boolean = false, onLeft: () -> Unit = {}) {
        // The strip still takes taps on its way out
        if (tries && !beside) return
        moves++
        val to = spot.copy(page = spot.page.coerceIn(0, pageCount - 1))
        move(to, spec, to = { it.placeOf(to) }) { left, way ->
            if (way.isAway) {
                val landing = way.end(layout).currentPage()
                if (tries) wayBack.tried(left, landing) else wayBack.left(left, landing)
                onLeft()
            }
        }
    }

    /** Brings a [part] of [page] that the search has found to the screen; one that is seen already leaves the page where it is. All of them are one jump until [endTries]. */
    suspend fun reveal(page: Int, part: PageBox, spec: AnimationSpec<Float>, onLeft: () -> Unit) {
        // Found while the reader moves the page: not from under the finger
        snapshotFlow { isDragged }.first { !it }
        finishZoom()
        if (!search.isOpen || viewport?.shows(page, part) != false) return
        move(Spot(page, part.top, part.left), spec, to = { it.placeShowing(page, part) }) { left, way ->
            if (way.isAway) {
                wayBack.tried(left, page)
                onLeft()
            }
        }
    }

    /** Moves the page at once by as much as it takes to see a [part] of it, clear of the bars and the keyboard: the line that is typed. */
    fun follow(page: Int, part: PageBox, aside: Float) {
        // In the one-page view the reader may have turned to another page, and typed on
        viewport?.takeIf { it.isAside(page) }?.let { view ->
            stopMoving()
            stand(view.standing(page), null)
        }
        val (across, down) = viewport?.wayTo(page, part, aside.toDouble()) ?: return
        if (across == 0.0 && down == 0.0) return
        stopMoving()
        drag(Offset(-across.toFloat(), -down.toFloat()))
    }

    /** Back to the very line and zoom the last jump was made from, or without one to the beginning of the document. */
    suspend fun goBack(spec: AnimationSpec<Float>) {
        val step = wayBack.last
        if (step == null) {
            val start = Spot(0)
            move(start, spec, to = { it.placeOf(start) }) { _, _ -> }
            return
        }
        // On its side the phone has another zoom than upright: the line comes back at the one of now
        move(null, spec, to = { placeOf(step, it) }) { _, _ -> wayBack.forget() }
    }

    /** The place of a [step] in the [view] of now, which may show the pages the other way. */
    private fun placeOf(step: WayBack.Step, view: Viewport): Place {
        val place = when {
            view.frame.isAlone -> alone(step.place, step.page)
            // The top of a page that was shown alone
            view.isTop(step.place) -> view.topOf(step.place)
            else -> step.place
        }
        return if (view.frame.sideways == step.sideways) place else place.copy(zoom = view.zoom)
    }

    /**
     * Moves to another place in as short a moment however far it is: [Jump]. Called from the screen's scope, which has the clock for it.
     *
     * @param asked The point that was asked for
     * @param speed How fast it goes already, in parts of the way in a second
     * @param from Where the scroller's thumb sets off, when not from the place left
     * @param onLeave The old place goes from the screen now; not told when the move is stopped before that
     */
    private suspend fun move(asked: Spot?, spec: AnimationSpec<Float>, speed: Float = 0f, from: Double? = null, to: (Viewport) -> Place, onLeave: (WayBack.Step, Jump) -> Unit) {
        stopMoving()
        finishZoom()
        val start = viewport ?: return
        val left = WayBack.Step(held?.copy(zoom = start.zoom) ?: start.place(), start.frame.sideways, currentPage)
        val place = to(start)
        val way = Jump(start, place)
        val me = currentCoroutineContext().job
        motion = me
        // Stopped half way it stays where it is
        leavePlace()
        jump = way
        target = place to asked
        leaving = {
            leaving = null
            onLeave(left, way)
            tellWayBack()
        }
        flinging = true
        tellWayBack()
        publish()
        try {
            // Never onto blank paper: the pages there are drawn while the old place still stands
            if (way.isFar) withTimeoutOrNull(PAGES_WAIT_MILLIS) { snapshotFlow { hasPages(way) }.first { it } }
            leaving?.invoke()
            val since = from ?: start.progress
            val until = way.end(layout).progress
            animate(0f, 1f, initialVelocity = speed, animationSpec = spec) { part, _ ->
                sweep = (since + (until - since) * part).coerceIn(0.0, 1.0)
                show(way.at(layout, part.toDouble()))
            }
            stand(place, asked)
        } finally {
            if (motion === me) stopped()
        }
    }

    /** Whether there is a picture, soft at least, of every page seen where [way] ends. */
    private fun hasPages(way: Jump): Boolean {
        // Read for the flow: a new picture, and sizes told to the view
        drawn
        viewport
        val end = way.end(layout)
        return end.visiblePages().all { it in failures || end.layout.isKnown(it) && end.layout.isChecked(it) && hasPicture(it) }
    }

    /** At [place] until the reader moves: pages above it turning out to be higher or lower don't take it away from there. */
    private fun stand(place: Place, spot: Spot?) {
        val view = viewport ?: return
        held = place
        asked = spot
        show(Viewport.at(layout, view.frame, place))
    }

    /** The reader moves: from now on the place is wherever the view is. */
    private fun leavePlace() {
        held = null
        asked = null
        before = null
    }

    /** A finger on the page or on the scroller: the page stands where it is. */
    fun stopMoving() {
        val moving = motion ?: return
        stopped()
        moving.cancel()
    }

    private fun stopped() {
        motion = null
        target = null
        leaving = null
        jump = null
        sweep = null
        flinging = false
        tellWayBack()
        setMoving(false)
    }

    /** The scroller's thumb at a [part] of the way. While it moves only soft pages are drawn; sharp ones once it rests (SPEC §6.3.1). */
    fun scrollTo(part: Double) {
        stopMoving()
        finishZoom()
        val old = viewport ?: return
        moves++
        leavePlace()
        moving = true
        show(old.atProgress(part))
        calm?.cancel()
        calm = scope.launch {
            delay(CALM_AFTER_MILLIS)
            setMoving(false)
        }
    }

    /** Whether everything on the screen is drawn at its full sharpness. */
    val isSharp: Boolean
        get() {
            drawn
            val view = viewport ?: return false
            return view.visiblePages().all { view.layout.isKnown(it) && view.layout.isChecked(it) } && RenderPlan.tiles(view, extra = 0).all { it in skipped || picture(it) != null }
        }

    val canMoveSideways: Boolean get() = viewport?.isWiderThanRoom == true

    /** Also when it can't, the continuous view shows with a stretch that its end is reached. */
    val canMoveDown: Boolean get() = viewport?.isHigherThanRoom == true

    /** Two fingers: [change] of the zoom, their middle going from [from] to [to]. */
    fun pinch(change: Float, from: Offset, to: Offset) {
        val old = viewport ?: return
        leavePlace()
        moving = true
        show(old.zoomedTo(old.zoom * change, from.x.toDouble(), from.y.toDouble(), to.x.toDouble(), to.y.toDouble()))
    }

    fun pinchEnded() = setMoving(false)

    /** Goes on by itself with the finger's [velocity]; returns how much of it the page used up before the document's edge. */
    suspend fun fling(velocity: Velocity, decay: DecayAnimationSpec<Offset>): Velocity {
        val height = viewport?.frame?.height ?: return Velocity.Zero
        var left = Velocity.Zero
        var last = Offset.Zero
        val me = currentCoroutineContext().job
        motion = me
        flinging = true
        try {
            AnimationState(Offset.VectorConverter, Offset.Zero, Offset(velocity.x, velocity.y)).animateDecay(decay) {
                val step = value - last
                last = value
                val taken = drag(step)
                setMoving(abs(this.velocity.y) > FAST_SCREENS * height)
                val stoppedDown = abs(step.y - taken.y) > EDGE || abs(this.velocity.y) < 1f
                val stoppedAcross = abs(step.x - taken.x) > EDGE || abs(this.velocity.x) < 1f
                if (stoppedDown && stoppedAcross) {
                    left = Velocity(this.velocity.x, this.velocity.y)
                    cancelAnimation()
                }
            }
        } finally {
            // Unless something else moves the page already
            if (motion === me) stopped()
        }
        return velocity - left
    }

    /** The first tap of what may be a double one: by the second, the words of the page are there. */
    fun prepareColumn(at: Offset) {
        val view = viewport ?: return
        if (isAtWidth(view)) pageAt(view, at)?.let(::text)
    }

    /** No second tap came: words still being read aren't needed, unless a stroke of the highlighter waits for them. */
    fun dropColumn() {
        val all = texts.entries.iterator()
        for ((page, text) in all) if (!text.isCompleted && page != heldText && !annotations.waitsFor(page)) {
            text.cancel()
            all.remove()
        }
    }

    /** Begins to read the words of a page a finger rests on, until [releaseText]. */
    fun holdText(page: Int) {
        heldText = page
        text(page)
    }

    /** The finger moves or has gone. The words may still be of use: [dropColumn] drops them. */
    fun releaseText() {
        heldText = null
    }

    /** The words of a page; null when they can't be read, or when the system gives none for any page. */
    suspend fun words(page: Int): PageText? = if (source.givesText) text(page).await()?.takeIf { it.size.width > 0 && it.size.height > 0 } else null

    /** Where the letters of a word of [page] begin; null when the system can't tell. */
    suspend fun letters(page: Int, word: Word): IntArray? = try {
        engine.run { source.letters(page, word.from, word.letters) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The document may have been closed in the meantime
        null
    }

    /** The height of a page in points; null when it can't be read. */
    suspend fun heightOf(page: Int): Int? = try {
        engine.run { source.size(page) }.height.takeIf { it > 0 }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Whether anything on a page is a picture. */
    suspend fun hasPictures(page: Int): Boolean = guide.pictures(page).isNotEmpty()

    /**
     * A double tap: from the width to the column of text under the finger, with [side] pixels at each edge, or closer to the tapped point where there is no text; from any other zoom back to the width (SPEC §6.3.4).
     */
    suspend fun toggleZoom(at: Offset, side: Float, spec: AnimationSpec<Float>) {
        val before = viewport ?: return
        if (!isAtWidth(before)) return zoomTo(1.0, at.x.toDouble(), at.x.toDouble(), at.y.toDouble(), spec)
        val column = withTimeoutOrNull(TEXT_WAIT_MILLIS) { columnAt(before, at) }
        // Turned while the text was read: the finger was somewhere else
        val start = viewport?.takeIf { !before.frame.isTurned(it.frame) } ?: return
        // The page may have moved under the finger with the bar or the strip
        val page = pageAt(before, at) ?: before.currentPage()
        val now = start.rect(page)
        val then = before.rect(page)
        val wider = now.width.toDouble() / then.width
        val x = now.left + (at.x - then.left) * wider
        val y = now.top + (at.y - then.top) * wider
        val zoom = column?.let { start.zoomForColumn(page, it.start, it.endInclusive, side.toDouble()) }
        if (zoom == null) zoomTo(DOUBLE_TAP_ZOOM, x, x, y, spec)
        else zoomTo(zoom, start.acrossOnScreen(page, (column.start + column.endInclusive) / 2), start.frame.width / 2.0, y, spec)
    }

    private fun isAtWidth(view: Viewport): Boolean = abs(view.zoom - 1) < 0.01

    /** Zooms with the point [fromX] going to [toX], at the height of [y]. */
    private suspend fun zoomTo(target: Double, fromX: Double, toX: Double, y: Double, spec: AnimationSpec<Float>) {
        val start = viewport ?: return
        val end = start.zoomedTo(target, fromX, y, toX, y)
        leavePlace()
        zoomEnd = end
        setMoving(true)
        try {
            animate(0f, 1f, animationSpec = spec) { part, _ ->
                if (zoomEnd === end) show(start.zoomedTo(start.zoom + (target - start.zoom) * part, fromX, y, fromX + (toX - fromX) * part, y))
            }
            if (zoomEnd === end) finishZoom()
        } finally {
            if (zoomEnd === end) zoomEnd = null
            setMoving(false)
        }
    }

    /** The link at a point of the screen, with its page; [least] pixels wide and high at least (SPEC §6.8.2). */
    fun linkAt(at: Offset, least: Float): Pair<Int, PageLink>? {
        val view = viewport ?: return null
        val page = pageAt(view, at) ?: return null
        return linkUnder(links[page].orEmpty(), view.rect(page), at.x.toDouble(), at.y.toDouble(), least.toDouble())?.let { page to it }
    }

    /** The annotations a page has in the file; null until they are read. */
    fun annotatedPage(page: Int): FilePage? = annotated[page]

    /** The page at a point of the screen; null between two pages. */
    fun pageAt(at: Offset): Int? = viewport?.let { pageAt(it, at) }

    /** Whether a point of the screen is on what is shown of a [page]. */
    fun isOnPaper(page: Int, at: Offset): Boolean = viewport?.window(page)?.let { at.x >= it.left && at.x <= it.right && at.y >= it.top && at.y <= it.bottom } == true

    private fun pageAt(view: Viewport, at: Offset): Int? = view.pageAt(at.x.toDouble(), at.y.toDouble())

    private fun text(page: Int): Deferred<PageText?> = texts.getOrPut(page) {
        scope.async {
            var from: DocumentSource
            do {
                from = source
                try {
                    val began = SystemClock.elapsedRealtime()
                    return@async engine.runInSteps(from.text(page)).also { if (BuildConfig.DEBUG) Log.d(TIMES, "${it.words.size} words read in ${SystemClock.elapsedRealtime() - began} ms") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A page whose text can't be read is one without text
                    if (BuildConfig.DEBUG) Log.d(TIMES, "words not read: ${e.javaClass.simpleName}")
                }
                // Another source has taken the place of this one while it was read
            } while (from !== source)
            null
        }
    }

    /** The edges of the column at a point of the screen, as fractions of the page's width. */
    private suspend fun columnAt(view: Viewport, at: Offset): ClosedFloatingPointRange<Double>? {
        val page = pageAt(view, at) ?: return null
        val rect = view.rect(page)
        val text = text(page).await()?.takeIf { it.words.isNotEmpty() && it.size.width > 0 && it.size.height > 0 } ?: return null
        val x = (at.x - rect.left) / rect.width * text.size.width
        val y = (at.y - rect.top) / rect.height * text.size.height
        val span = withContext(Dispatchers.Default) { ReadingColumn.at(text.words, x.roundToInt(), y.roundToInt()) } ?: return null
        return span.left.toDouble() / text.size.width..span.right.toDouble() / text.size.width
    }

    /** A turn or a drag during the zoom: it is where it was going, never stuck half way. */
    fun finishZoom() {
        val end = zoomEnd ?: return
        zoomEnd = null
        show(end)
    }

    /** On the screen: only then are pages drawn. */
    fun setActive(value: Boolean) {
        active = value
        if (value) engine.wake() else engine.post(::trim)
    }

    /**
     * Goes on with another file of the same document, on which [pages] look different: what of them is on the screen changes all at once. Throws when that can't be opened, and then everything stays as it was.
     *
     * @param guide What reads the new file, when the annotations have other places in it; null when only the look is another
     * @param open Opens it, on the engine's thread
     * @param onShown In the same moment as the pages change
     */
    suspend fun renew(pages: Set<Int>, guide: DocumentGuide?, open: () -> DocumentSource, onShown: () -> Unit) {
        // What the app draws over the pages by itself mustn't be missing for a moment
        val read = guide?.let { new -> viewport?.visiblePages()?.mapNotNull { page -> new.annotated(page)?.let { page to FilePage.of(page, it) } } }
        val (stale, fresh) = engine.run {
            check(!isClosed) { "The document is closed" }
            val next = open()
            source.close()
            source = next
            val stale = engine.pictures.keys { it.document == id && it.piece.page in pages }
            val needed = needed()
            stale to stale.filter { it in needed }.mapNotNull { key -> redrawn(key.piece)?.let { key to it } }.toMap()
        }
        for (key in stale) {
            val picture = fresh[key]
            // Without a crossfade: there is another picture of the page to be seen, not a sharper one
            if (picture != null) engine.pictures.put(key, Picture(picture.asImageBitmap(), 0), picture.allocationByteCount.toLong()) else engine.pictures.removeAll { it == key }
        }
        if (guide != null) {
            this.guide.close()
            links.clear()
            annotated.clear()
            read?.let(annotated::putAll)
            this.guide = guide
            if (isClosed) guide.close()
        }
        onShown()
        drawn++
        engine.wake()
    }

    private fun redrawn(piece: Piece): Bitmap? = try {
        picture(piece, demand?.viewport?.layout?.ratio(piece.page) ?: ratio(firstSize)).also { it.prepareToDraw() }
    } catch (_: Exception) {
        // Drawn again as any other piece, which also tells what is wrong
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    fun close() {
        isClosed = true
        // It would hold the document in memory for as long as the screen lives
        reading.cancel()
        finding?.cancel()
        search.close()
        guide.close()
        engine.remove(this)
        engine.post {
            source.close()
            engine.pictures.removeAll { it.document == id }
        }
    }

    // Pictures

    fun picture(piece: Piece): Picture? = engine.pictures[PictureKey(id, piece)]

    /** Everything in memory of the page that isn't at the size asked for: shown stretched until the right pieces come. The soft pages first, so they lie lowest, and of them the smallest. */
    fun standIns(page: Int, pageWidth: Int): List<Piece> =
        engine.pictures.keys { it.document == id && it.piece.page == page && (it.piece as? Piece.Tile)?.pageWidth != pageWidth }.map { it.piece }.sortedBy { (it as? Piece.Soft)?.width ?: Int.MAX_VALUE }

    /** The color shown at a point of the screen, from the soft page in memory; blank paper where that isn't drawn yet, null beside the paper. */
    fun colorAt(x: Double, y: Double, colors: PageColors): PixelColor? {
        drawn
        val view = viewport ?: return null
        for (page in view.visiblePages()) {
            val paper = view.window(page)
            if (x < paper.left || x >= paper.right || y < paper.top || y >= paper.bottom) continue
            val rect = view.rect(page)
            if (page in failures) return null
            val image = picture(Piece.Soft(page, RenderPlan.softWidth(view.frame)))?.image?.asAndroidBitmap() ?: return colors.paper
            val across = (x - rect.left) / rect.width
            val down = (y - rect.top) / rect.height
            val color = image[(across * image.width).toInt().coerceIn(0, image.width - 1), (down * image.height).toInt().coerceIn(0, image.height - 1)]
            return colors.shown(color, looks[page], across, down)
        }
        return null
    }

    /** What tells whether [paperOf] would say something else than before: the picture of the page it looks at. */
    fun paperPicture(page: Int): Any? = soft(page)?.let(::picture)

    /** The paper some words are printed on, as it is shown: the color most of its box and of a narrow strip around it has; blank paper where the page isn't drawn yet. */
    fun paperOf(page: Int, box: PageBox, shown: PageColors): PixelColor {
        val image = soft(page)?.let(::picture)?.image?.asAndroidBitmap() ?: return shown.paper
        val strip = (box.bottom - box.top) / 4
        val colors = (0 until PAPER_ROWS).flatMap { row ->
            val y = ((box.top - strip + (box.bottom - box.top + 2 * strip) * (row + 0.5) / PAPER_ROWS) * image.height).toInt().coerceIn(0, image.height - 1)
            (0 until PAPER_COLUMNS).map { column -> image[((box.left + (box.right - box.left) * (column + 0.5) / PAPER_COLUMNS) * image.width).toInt().coerceIn(0, image.width - 1), y] }
        }
        // Shades that differ little, as in a scan, count as one
        return shown.shown(colors.groupBy { it and 0xE0E0E0 }.values.maxBy { it.size }.first(), looks[page], (box.left + box.right) / 2, (box.top + box.bottom) / 2)
    }

    /** Height by width of a page as far as it is known. */
    fun ratio(page: Int): Double = viewport?.layout?.ratio(page) ?: ratio(firstSize)

    /** The best small picture of a page there is: the one [width] pixels wide, else any other of the whole page. */
    fun thumbnail(page: Int, width: Int): Picture? =
        picture(Piece.Soft(page, width)) ?: engine.pictures.keys { it.document == id && it.piece.page == page && it.piece is Piece.Soft }.firstNotNullOfOrNull { engine.pictures[it] }

    /** Whether the page is drawn at all: with cropped margins not before it was looked at. */
    fun isShown(page: Int): Boolean = hasPicture(page) && viewport?.layout?.isChecked(page) != false

    fun hasPicture(page: Int): Boolean = engine.pictures.keys { it.document == id && it.piece.page == page }.isNotEmpty()

    // On the engine's thread

    override fun needed(): Set<PictureKey> {
        val now = demand ?: return emptySet()
        val view = now.viewport
        val softWidth = RenderPlan.softWidth(view.frame)
        val pages = view.visiblePages()
        val soft = ((pages.first - 1)..(pages.last + 1)).map { Piece.Soft(it, softWidth) }
        val tiles = if (active) RenderPlan.ahead(view, engine.tileLimit, now.byKeys) else emptyList()
        val small = now.thumbnails?.let { grid -> grid.pages(pageCount).map { Piece.Soft(it, grid.width) } }.orEmpty()
        return (soft + tiles + small).mapTo(HashSet()) { PictureKey(id, it) }
    }

    override fun trim() = source.trim()

    override fun next(): Runnable? {
        val now = demand?.takeIf { active } ?: return null
        val visible = now.viewport.visiblePages()
        val small = now.thumbnails?.pages(pageCount).orEmpty()
        if (sizes.isNotEmpty() && (sizes.size >= SIZES_AT_ONCE || measured.size == pageCount || sizes.keys.any { it in visible.first - 1..visible.last + 1 } || small.any { it in sizes })) tellSizes()
        val work = RenderPlan.next(now, has = { it in skipped || PictureKey(id, it) in engine.pictures }, measured = { it in measured }, tileLimit = engine.tileLimit)
        // The sizes of pages far away can wait for the search, nothing else does
        if (work == null || work is Work.Measure && work.page !in visible.first - 1..visible.last + 1 && work.page !in small) search.next()?.let { return it }
        return when (work) {
            null -> null
            is Work.Measure -> Runnable { measure(work.page) }
            is Work.Draw -> Runnable { draw(work.piece, now.viewport.layout.ratio(work.piece.page)) }
        }
    }

    private fun measure(page: Int) {
        // A page that can't be opened counts as A4, and says so when it is drawn
        sizes[page] = runCatching { ratio(source.size(page)) }.getOrDefault(ratio(PageSize(0, 0)))
        measured += page
    }

    /** At once for the pages in view, the rest in batches: each telling lays the document out again. */
    private fun tellSizes() {
        val told = HashMap(sizes)
        sizes.clear()
        scope.launch {
            layOut(layout.with(told))
        }
    }

    /** More is known of the pages: what is on the screen stays there. */
    private fun layOut(next: PageLayout) {
        layout = next
        val view = viewport ?: return
        show(held?.let { Viewport.at(layout, view.frame, it.copy(zoom = view.zoom)) } ?: view)
    }

    private fun draw(piece: Piece, ratio: Double) {
        val began = SystemClock.elapsedRealtime()
        try {
            // One step, then the engine asks again: the reader may be on another page by now
            if (piece is Piece.Tile && source.refine(piece.page)) return
            val bitmap = picture(piece, ratio)
            retried -= piece
            bitmap.prepareToDraw()
            engine.pictures.put(PictureKey(id, piece), Picture(bitmap.asImageBitmap(), System.nanoTime()), bitmap.allocationByteCount.toLong())
            scope.launch {
                if (isOfView(piece)) failures.remove(piece.page) else thumbnailFailures.remove(piece.page)
                drawn++
            }
        } catch (e: Exception) {
            failed(piece, e)
        } catch (e: OutOfMemoryError) {
            // The engine asks for it once more, with the memory of what isn't on the screen
            engine.makeRoom()
            if (!retried.add(piece)) failed(piece, e)
            return
        }
        if (BuildConfig.DEBUG) logTime(piece, began)
    }

    private fun picture(piece: Piece, ratio: Double): Bitmap = when (piece) {
        is Piece.Soft -> {
            val height = (piece.width * ratio).roundToInt().coerceAtLeast(1)
            // A page 3 m long: softer still, not a picture of 15 MB
            val less = min(1.0, SOFT_HEIGHT / height)
            val width = (piece.width * less).roundToInt().coerceAtLeast(1)
            val fitted = (height * less).roundToInt().coerceAtLeast(1)
            paper(width, fitted).also { source.draw(piece.page, it, width, fitted, 0, 0) }
        }
        is Piece.Tile -> {
            val pageHeight = (piece.pageWidth * ratio).roundToInt().coerceAtLeast(1)
            val left = piece.column * RenderPlan.TILE
            val top = piece.row * RenderPlan.TILE
            paper((piece.pageWidth - left).coerceIn(1, RenderPlan.TILE), (pageHeight - top).coerceIn(1, RenderPlan.TILE)).also { source.draw(piece.page, it, piece.pageWidth, pageHeight, left, top) }
        }
    }

    private fun paper(width: Int, height: Int): Bitmap = createBitmap(width, height).apply { eraseColor(Color.WHITE) }

    /** Not tried again while the document is open. Without a tile the page stays soft; without the soft page there is nothing to show. */
    private fun failed(piece: Piece, error: Throwable) {
        skipped += piece
        if (piece is Piece.Soft) scope.launch { if (isOfView(piece)) failures[piece.page] = ErrorDetails("", error.describe()) else thumbnailFailures += piece.page }
    }

    /** Whether the page view shows it, not only a grid. */
    private fun isOfView(piece: Piece): Boolean = piece !is Piece.Soft || softWidth == 0 || piece.width == softWidth

    /** Times only, in a debug build only: nothing about the document (LOGIKA §6). */
    private fun logTime(piece: Piece, began: Long) {
        val now = SystemClock.elapsedRealtime()
        if (!firstPieceLogged) {
            firstPieceLogged = true
            Log.d(TIMES, "first picture ${now - opened} ms after opening, drawn in ${now - began} ms")
        }
        if (now - began > slowest) {
            slowest = now - began
            Log.d(TIMES, "slowest so far $slowest ms (${piece.javaClass.simpleName})")
        }
    }

    companion object {
        const val TIMES = "ReaderTimes"
        private const val DOUBLE_TAP_ZOOM = 2.5

        // The zoom doesn't wait longer for the words of a page: a heavy one may be being drawn
        private const val TEXT_WAIT_MILLIS = 600L

        // Nor a jump for pages that take long: those come in as blank paper
        private const val PAGES_WAIT_MILLIS = 400L
        private const val LOOK_WAIT_MILLIS = 400L
        private const val SOFT_HEIGHT = 4096.0
        private const val FAST_SCREENS = 3f

        /** The part of the height below the top bar at which the reader is taken to read. */
        private const val READING_LINE = 1.0 / 3
        private const val PAPER_ROWS = 7
        private const val PAPER_COLUMNS = 24
        private const val EDGE = 0.5f
        private const val CALM_AFTER_MILLIS = 150L
        private const val SIZES_AT_ONCE = 16
        private val ids = AtomicInteger()

        /** Height by width; a page without a size gets A4's. */
        private fun ratio(size: PageSize): Double = if (size.width > 0 && size.height > 0) size.height.toDouble() / size.width else 1.4142
    }
}

/** What went wrong, for the details dialog. */
fun Throwable.describe(): String = generateSequence(this) { it.cause }.take(5).joinToString("\n") { "${it.javaClass.name}: ${it.message.orEmpty()}" }
