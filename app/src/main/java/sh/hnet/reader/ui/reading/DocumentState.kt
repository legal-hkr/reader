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
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Velocity
import androidx.core.graphics.createBitmap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import sh.hnet.reader.BuildConfig
import sh.hnet.reader.document.DocumentSource
import sh.hnet.reader.document.PageSize
import sh.hnet.reader.pages.Demand
import sh.hnet.reader.pages.Frame
import sh.hnet.reader.pages.PageEngine
import sh.hnet.reader.pages.PageLayout
import sh.hnet.reader.pages.Picture
import sh.hnet.reader.pages.PictureKey
import sh.hnet.reader.pages.Piece
import sh.hnet.reader.pages.Place
import sh.hnet.reader.pages.RenderPlan
import sh.hnet.reader.pages.Viewport
import sh.hnet.reader.pages.Work
import sh.hnet.reader.ui.components.ErrorDetails

/**
 * An open document and where the reader is in it. Lives in the view model, so a turn or another theme doesn't open the document again. Everything here belongs to the main thread, except [next] and [needed], which the engine calls on its own.
 *
 * @param scope The view model's, on the main thread
 * @param opened When the opening began ([SystemClock.elapsedRealtime]), for the times of a debug build
 */
@Stable
class DocumentState(private val source: DocumentSource, val pageCount: Int, first: PageSize, private val saved: Place?, private val engine: PageEngine, private val scope: CoroutineScope, private val opened: Long) : PageEngine.Client {
    private val id = ids.incrementAndGet()
    private var layout = PageLayout.of(pageCount, ratio(first))

    /** Null until the view has a size. */
    var viewport by mutableStateOf<Viewport?>(null)
        private set

    val currentPage by derivedStateOf { viewport?.currentPage() ?: saved?.page?.coerceIn(0, pageCount - 1) ?: 0 }

    /** Pages that couldn't be drawn, with what the system said. */
    val failures = mutableStateMapOf<Int, ErrorDetails>()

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

    /** Where a double tap's zoom ends, while it runs. */
    private var zoomEnd: Viewport? = null

    val zooming: Boolean get() = zoomEnd != null

    fun place(): Place? = viewport?.let { view -> held?.copy(zoom = view.zoom) ?: view.place() } ?: saved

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

    init {
        engine.add(this)
    }

    private fun show(next: Viewport) {
        // An animation starts from an older view; sizes of pages may have been read since
        viewport = if (next.layout === layout) next else next.with(layout)
        publish()
    }

    private fun publish() {
        demand = viewport?.let { Demand(it, moving) }
        engine.wake()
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
        held = null
        show(next)
        return Offset((old.x - next.x).toFloat(), (old.y - next.y).toFloat())
    }

    val canMoveSideways: Boolean get() = (viewport?.zoom ?: 1.0) > 1.0

    /** Two fingers: [change] of the zoom, their middle going from [from] to [to]. */
    fun pinch(change: Float, from: Offset, to: Offset) {
        val old = viewport ?: return
        held = null
        moving = true
        show(old.zoomedTo(old.zoom * change, from.x.toDouble(), from.y.toDouble(), to.x.toDouble(), to.y.toDouble()))
    }

    fun pinchEnded() = setMoving(false)

    /** Goes on by itself with the finger's [velocity]; returns how much of it the page used up before the document's edge. */
    suspend fun fling(velocity: Velocity, decay: DecayAnimationSpec<Offset>): Velocity {
        val height = viewport?.frame?.height ?: return Velocity.Zero
        var left = Velocity.Zero
        var last = Offset.Zero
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
            flinging = false
            setMoving(false)
        }
        return velocity - left
    }

    /** A double tap: from the width closer to the tapped point, from any other zoom back to the width (LOGIKA §3). */
    suspend fun toggleZoom(at: Offset, spec: AnimationSpec<Float>) {
        val start = viewport ?: return
        val target = if (abs(start.zoom - 1) < 0.01) DOUBLE_TAP_ZOOM else 1.0
        val end = start.zoomedTo(target, at.x.toDouble(), at.y.toDouble())
        held = null
        zoomEnd = end
        setMoving(true)
        try {
            animate(start.zoom.toFloat(), target.toFloat(), animationSpec = spec) { zoom, _ -> if (zoomEnd === end) show(start.zoomedTo(zoom.toDouble(), at.x.toDouble(), at.y.toDouble())) }
            if (zoomEnd === end) finishZoom()
        } finally {
            if (zoomEnd === end) zoomEnd = null
            setMoving(false)
        }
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
        return (soft + tiles).mapTo(HashSet()) { PictureKey(id, it) }
    }

    override fun next(): Runnable? {
        val now = demand?.takeIf { active } ?: return null
        val visible = now.viewport.visiblePages()
        if (sizes.isNotEmpty() && (sizes.size >= SIZES_AT_ONCE || measured.size == pageCount || sizes.keys.any { it in visible.first - 1..visible.last + 1 })) tellSizes()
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
                failures.remove(piece.page)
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
        if (piece is Piece.Soft) scope.launch { failures[piece.page] = ErrorDetails("", error.describe()) }
    }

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
        private const val SOFT_HEIGHT = 4096.0
        private const val FAST_SCREENS = 3f
        private const val EDGE = 0.5f
        private const val SIZES_AT_ONCE = 16
        private val ids = AtomicInteger()

        /** Height by width; a page without a size gets A4's. */
        private fun ratio(size: PageSize): Double = if (size.width > 0 && size.height > 0) size.height.toDouble() / size.width else 1.4142
    }
}

/** What went wrong, for the details dialog. */
fun Throwable.describe(): String = generateSequence(this) { it.cause }.take(5).joinToString("\n") { "${it.javaClass.name}: ${it.message.orEmpty()}" }
