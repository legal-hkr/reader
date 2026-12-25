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
import sh.hnet.reader.document.DocumentGuide
import sh.hnet.reader.document.DocumentSource
import sh.hnet.reader.document.PageSize
import sh.hnet.reader.document.PageText
import sh.hnet.reader.document.pixels
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.Demand
import sh.hnet.reader.pages.Frame
import sh.hnet.reader.pages.Jump
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageEngine
import sh.hnet.reader.pages.PageLayout
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.PageLook
import sh.hnet.reader.pages.Picture
import sh.hnet.reader.pages.PictureKey
import sh.hnet.reader.pages.Piece
import sh.hnet.reader.pages.Place
import sh.hnet.reader.pages.RenderPlan
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.pages.Thumbnails
import sh.hnet.reader.pages.Viewport
import sh.hnet.reader.pages.WayBack
import sh.hnet.reader.pages.Work
import sh.hnet.reader.pages.linkUnder
import sh.hnet.reader.text.ReadingColumn
import sh.hnet.reader.ui.components.ErrorDetails

/**
 * An open document and where the reader is in it. Lives in the view model, so a turn or another theme doesn't open the document again. Everything here belongs to the main thread, except [next] and [needed], which the engine calls on its own.
 *
 * @param guide What leads around the document; closed with it
 * @param scope The view model's, on the main thread
 * @param dark Whether its pages are dark from the first one on
 * @param opened When the opening began ([SystemClock.elapsedRealtime]), for the times of a debug build
 */
@Stable
class DocumentState(private val source: DocumentSource, val guide: DocumentGuide, val pageCount: Int, val firstSize: PageSize, private val saved: Place?, private val engine: PageEngine, private val scope: CoroutineScope, dark: Boolean, private val opened: Long) : PageEngine.Client {
    private val id = ids.incrementAndGet()
    private var layout = PageLayout.of(pageCount, ratio(firstSize))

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

    /** The small pages a grid shows now, if one is open. */
    private var thumbnails by mutableStateOf<Thumbnails?>(null)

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

    /** A jump under way: until it is over, what is drawn is the place it goes to. */
    private var jump: Jump? = null

    /** How far the scroller's thumb is during a jump; it doesn't leap with the pages. */
    private var sweep by mutableStateOf<Double?>(null)

    /** How much of the way through the document is behind, from 0 to 1. */
    val progress: Double get() = sweep ?: viewport?.progress ?: 0.0

    /** What moves the page by itself, a fling or a jump: one at a time, and none under a finger. */
    private var motion: Job? = null

    /** Where a jump goes: the place, and the point that was asked for. */
    private var target: Pair<Place, Spot?>? = null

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

    // Sizes read but not told to the view yet
    private val sizes = HashMap<Int, Double>()
    private var firstPieceLogged = false
    private var slowest = 0L

    /** What is read around the document, for as long as it is open. */
    private val reading = scope.launch {
        launch { contents = guide.contents() }
        launch {
            snapshotFlow { viewport?.visiblePages() }.collectLatest { pages -> pages?.forEach { if (it !in links) links[it] = guide.links(it) } }
        }
        // Asked anew after each page: one whose picture went away in the meantime comes again
        launch { while (true) lookAt(snapshotFlow { pageToLookAt() }.filterNotNull().first()) }
    }

    init {
        engine.add(this)
    }

    private fun show(next: Viewport) {
        // An animation starts from an older view; sizes of pages may have been read since
        val shown = if (next.layout === layout) next else next.with(layout)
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
        demand = shownLast?.let { Demand(it, moving, thumbnails) }
        engine.wake()
    }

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

    /** The next page drawn but not looked at: those on the screen first. */
    private fun pageToLookAt(onlyVisible: Boolean = false): Int? {
        drawn
        if (!wantsDark) return null
        val visible = viewport?.visiblePages() ?: return null
        val others = if (onlyVisible) emptyList() else thumbnails?.shown?.toList().orEmpty() + listOf(visible.last + 1, visible.first - 1)
        return (visible + others).firstOrNull { it !in looks && soft(it) != null }
    }

    private fun soft(page: Int): Picture? = viewport?.let { thumbnail(page, RenderPlan.softWidth(it.frame)) }

    private suspend fun CoroutineScope.lookAt(page: Int) {
        val pictures = async { guide.pictures(page) }
        val soon = withTimeoutOrNull(LOOK_WAIT_MILLIS) { pictures.await() }
        if (soon != null) return lookAt(page, soon)
        // A file that takes long to read, a damaged one: print until then
        looks[page] = PageLook.PLAIN
        launch { lookAt(page, pictures.await()) }
    }

    /** Leaves the page unknown when its own picture has gone from memory: it is looked at once it is drawn again. */
    private suspend fun lookAt(page: Int, pictures: List<PageBox>) {
        if (pictures.isEmpty()) {
            looks[page] = PageLook.PLAIN
            return
        }
        val soft = soft(page)?.image?.asAndroidBitmap()
        if (soft == null) looks.remove(page) else looks[page] = withContext(Dispatchers.Default) { PageLook.of(soft.pixels(), pictures) }
    }

    /** The pages a grid shows, [width] pixels wide and [ahead] more on both sides; null when it is gone. */
    fun showThumbnails(shown: Thumbnails?) {
        if (thumbnails == shown) return
        thumbnails = shown
        publish()
    }

    private fun setMoving(value: Boolean) {
        if (moving == value) return
        moving = value
        publish()
    }

    // The view

    fun frameChanged(frame: Frame) {
        finishZoom()
        val old = viewport
        if (old?.frame == frame) return
        if (old == null) return show(Viewport.at(layout, frame, held ?: Place.START))
        // A jump is made in the old frame: in the new one it is over
        target?.let { (place, spot) ->
            leaving?.invoke()
            stopMoving()
            held = place
            asked = spot
        }
        val place = held ?: old.place()
        held = place
        zooms[old.frame.sideways] = old.zoom
        val zoom = if (old.frame.sideways == frame.sideways) old.zoom else zooms[frame.sideways] ?: 1.0
        show(Viewport.at(layout, frame, place.copy(zoom = zoom)))
    }

    private val Frame.sideways: Boolean get() = width > height

    /** Moves the page with the finger by [delta]; returns how much of it the page took. */
    fun drag(delta: Offset): Offset {
        val old = viewport ?: return Offset.Zero
        val next = old.movedBy(-delta.x.toDouble(), -delta.y.toDouble())
        if (next.x == old.x && next.y == old.y) return Offset.Zero
        leavePlace()
        show(next)
        return Offset((old.x - next.x).toFloat(), (old.y - next.y).toFloat())
    }

    /** Goes to the beginning of [page] at the same zoom, as the scroller does when it is let go: no jump that could be taken back. */
    suspend fun goTo(page: Int, spec: AnimationSpec<Float>) {
        val spot = Spot(page.coerceIn(0, pageCount - 1))
        move(spot, spec, to = { it.placeOf(spot) }) { _, _ -> }
    }

    /** Goes to [spot], which the reader has asked for, and remembers the place left (SPEC §6.8.3); [onLeft] when there is something to go back to. */
    suspend fun jumpTo(spot: Spot, spec: AnimationSpec<Float>, onLeft: () -> Unit = {}) {
        val to = spot.copy(page = spot.page.coerceIn(0, pageCount - 1))
        move(to, spec, to = { it.placeOf(to) }) { left, way ->
            if (way.isAway) {
                wayBack.left(left, way.end(layout).currentPage())
                onLeft()
            }
        }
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
        move(null, spec, to = { if (it.frame.sideways == step.sideways) step.place else step.place.copy(zoom = it.zoom) }) { _, _ -> wayBack.forget() }
    }

    /**
     * Moves to another place in as short a moment however far it is: [Jump]. Called from the screen's scope, which has the clock for it.
     *
     * @param asked The point that was asked for
     * @param onLeave The old place goes from the screen now; not told when the move is stopped before that
     */
    private suspend fun move(asked: Spot?, spec: AnimationSpec<Float>, to: (Viewport) -> Place, onLeave: (WayBack.Step, Jump) -> Unit) {
        stopMoving()
        finishZoom()
        val start = viewport ?: return
        val left = WayBack.Step(held?.copy(zoom = start.zoom) ?: start.place(), start.frame.sideways)
        val place = to(start)
        val way = Jump(start, place)
        val me = currentCoroutineContext().job
        motion = me
        // Stopped half way it stays where it is
        leavePlace()
        target = place to asked
        leaving = {
            leaving = null
            onLeave(left, way)
            tellWayBack()
        }
        flinging = true
        jump = way
        tellWayBack()
        publish()
        try {
            // Never onto blank paper: the pages there are drawn while the old place still stands
            if (way.isFar) withTimeoutOrNull(PAGES_WAIT_MILLIS) { snapshotFlow { hasPages(way) }.first { it } }
            leaving?.invoke()
            val from = start.progress
            val until = way.end(layout).progress
            animate(0f, 1f, animationSpec = spec) { part, _ ->
                sweep = (from + (until - from) * part).coerceIn(0.0, 1.0)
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
        return end.visiblePages().all { it in failures || end.layout.isKnown(it) && hasPicture(it) }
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
            return view.visiblePages().all { view.layout.isKnown(it) } && RenderPlan.tiles(view, extra = 0).all { it in skipped || picture(it) != null }
        }

    val canMoveSideways: Boolean get() = viewport?.isWiderThanRoom == true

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

    /** No second tap came: words still being read aren't needed. */
    fun dropColumn() {
        val all = texts.values.iterator()
        for (text in all) if (!text.isCompleted) {
            text.cancel()
            all.remove()
        }
    }

    /**
     * A double tap: from the width to the column of text under the finger, with [side] pixels at each edge, or closer to the tapped point where there is no text; from any other zoom back to the width (SPEC §6.3.4).
     */
    suspend fun toggleZoom(at: Offset, side: Float, spec: AnimationSpec<Float>) {
        val before = viewport ?: return
        if (!isAtWidth(before)) return zoomTo(1.0, at.x.toDouble(), at.x.toDouble(), at.y.toDouble(), spec)
        val column = withTimeoutOrNull(TEXT_WAIT_MILLIS) { columnAt(before, at) }
        // Turned while the text was read: the finger was somewhere else
        val start = viewport?.takeIf { it.frame == before.frame } ?: return
        val zoom = column?.let { start.zoomForColumn(it.start, it.endInclusive, side.toDouble()) }
        if (zoom == null) zoomTo(DOUBLE_TAP_ZOOM, at.x.toDouble(), at.x.toDouble(), at.y.toDouble(), spec)
        else zoomTo(zoom, start.acrossOnScreen((column.start + column.endInclusive) / 2), start.frame.width / 2.0, at.y.toDouble(), spec)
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

    private fun pageAt(view: Viewport, at: Offset): Int? = view.visiblePages().firstOrNull { page -> view.rect(page).let { at.y >= it.top && at.y < it.bottom } }

    private fun text(page: Int): Deferred<PageText?> = texts.getOrPut(page) {
        scope.async {
            try {
                val began = SystemClock.elapsedRealtime()
                engine.runInSteps(source.text(page)).also { if (BuildConfig.DEBUG) Log.d(TIMES, "${it.words.size} words read in ${SystemClock.elapsedRealtime() - began} ms") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A page whose text can't be read is one without text
                if (BuildConfig.DEBUG) Log.d(TIMES, "words not read: ${e.javaClass.simpleName}")
                null
            }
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
        engine.wake()
    }

    fun close() {
        // It would hold the document in memory for as long as the screen lives
        reading.cancel()
        guide.close()
        engine.remove(this)
        engine.post {
            source.close()
            engine.pictures.removeAll { it.document == id }
        }
    }

    // Pictures

    fun picture(piece: Piece): Picture? = engine.pictures[PictureKey(id, piece)]

    /** Everything in memory of the page that isn't at the size asked for: shown stretched until the right pieces come. The soft page first, so it lies lowest. */
    fun standIns(page: Int, pageWidth: Int): List<Piece> =
        engine.pictures.keys { it.document == id && it.piece.page == page && (it.piece as? Piece.Tile)?.pageWidth != pageWidth }.map { it.piece }.sortedBy { it is Piece.Tile }

    /** The color shown at a point of the screen, from the soft page in memory; blank paper where that isn't drawn yet, null beside the paper. */
    fun colorAt(x: Double, y: Double, colors: PageColors): PixelColor? {
        drawn
        val view = viewport ?: return null
        for (page in view.visiblePages()) {
            val rect = view.rect(page)
            if (x < rect.left || x >= rect.right || y < rect.top || y >= rect.bottom) continue
            if (page in failures) return null
            val image = picture(Piece.Soft(page, RenderPlan.softWidth(view.frame)))?.image?.asAndroidBitmap() ?: return colors.paper
            val across = (x - rect.left) / rect.width
            val down = (y - rect.top) / rect.height
            val color = image[(across * image.width).toInt().coerceIn(0, image.width - 1), (down * image.height).toInt().coerceIn(0, image.height - 1)]
            return colors.shown(color, looks[page], across, down)
        }
        return null
    }

    /** The paper a link's words are printed on, as it is shown: the color most of its box and of a narrow strip around it has; blank paper where the page isn't drawn yet. */
    fun paperOf(page: Int, box: PageBox, shown: PageColors): PixelColor {
        val image = viewport?.let { picture(Piece.Soft(page, RenderPlan.softWidth(it.frame))) }?.image?.asAndroidBitmap() ?: return shown.paper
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

    fun hasPicture(page: Int): Boolean = engine.pictures.keys { it.document == id && it.piece.page == page }.isNotEmpty()

    // On the engine's thread

    override fun needed(): Set<PictureKey> {
        val view = demand?.viewport ?: return emptySet()
        val softWidth = RenderPlan.softWidth(view.frame)
        val pages = view.visiblePages()
        val soft = ((pages.first - 1)..(pages.last + 1)).map { Piece.Soft(it, softWidth) }
        val ahead = RenderPlan.tiles(view, extra = view.frame.height / 4)
        val tiles = when {
            !active -> emptyList()
            ahead.size <= engine.tileLimit -> ahead
            else -> RenderPlan.tiles(view, extra = 0)
        }
        val small = demand?.thumbnails?.let { grid -> grid.pages(pageCount).map { Piece.Soft(it, grid.width) } }.orEmpty()
        return (soft + tiles + small).mapTo(HashSet()) { PictureKey(id, it) }
    }

    override fun next(): Runnable? {
        val now = demand?.takeIf { active } ?: return null
        val visible = now.viewport.visiblePages()
        val small = now.thumbnails?.pages(pageCount).orEmpty()
        if (sizes.isNotEmpty() && (sizes.size >= SIZES_AT_ONCE || measured.size == pageCount || sizes.keys.any { it in visible.first - 1..visible.last + 1 } || small.any { it in sizes })) tellSizes()
        val work = RenderPlan.next(now, has = { it in skipped || PictureKey(id, it) in engine.pictures }, measured = { it in measured }, tileLimit = engine.tileLimit) ?: return null
        return when (work) {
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
            layout = layout.with(told)
            val view = viewport ?: return@launch
            show(held?.let { Viewport.at(layout, view.frame, it.copy(zoom = view.zoom)) } ?: view)
        }
    }

    private fun draw(piece: Piece, ratio: Double) {
        val began = SystemClock.elapsedRealtime()
        try {
            val bitmap = try {
                picture(piece, ratio)
            } catch (_: OutOfMemoryError) {
                // Once more with the memory of what isn't on the screen
                engine.trim()
                picture(piece, ratio)
            }
            bitmap.prepareToDraw()
            engine.pictures.put(PictureKey(id, piece), Picture(bitmap.asImageBitmap(), System.nanoTime()), bitmap.allocationByteCount.toLong())
            scope.launch {
                if (isOfView(piece)) failures.remove(piece.page) else thumbnailFailures.remove(piece.page)
                drawn++
            }
        } catch (e: Exception) {
            failed(piece, e)
        } catch (e: OutOfMemoryError) {
            failed(piece, e)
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
    private fun isOfView(piece: Piece): Boolean = piece !is Piece.Soft || viewport?.let { piece.width == RenderPlan.softWidth(it.frame) } != false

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
