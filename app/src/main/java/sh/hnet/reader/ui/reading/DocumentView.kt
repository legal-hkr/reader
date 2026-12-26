package sh.hnet.reader.ui.reading

import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.hnet.reader.pages.Frame
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.PageRect
import sh.hnet.reader.pages.Picture
import sh.hnet.reader.pages.Piece
import sh.hnet.reader.pages.RenderPlan
import sh.hnet.reader.pages.Taps
import sh.hnet.reader.pages.Viewport

/** The gap between two pages at the width (SPEC §5.1); it grows with the zoom. */
internal val PAGE_GAP = 8.dp

/** Soft to sharp and paper to soft. */
private const val CROSSFADE_NANOS = 150_000_000L

/** A page is no wider than this on a tablet (SPEC §10); on a phone it always fills the width. */
private val WIDEST_PAGE = 840.dp
private const val TABLET_WIDTH_DP = 600

/** Free at each side of a column that a double tap fits to the screen (SPEC §6.3.4). */
private val COLUMN_SIDE = 12.dp

/** A drag this close to the vertical (tangent of 30°) keeps the column in place (SPEC §6.3.3). */
private const val COLUMN_TANGENT = 0.577f

/**
 * The pages one under another (SPEC §5.1). Scrolling, zoom and drawing share one record of the place, [DocumentState.viewport]; what is drawn is whatever of it is in memory, stretched until the sharp pieces come.
 *
 * @param colors Those pages are shown in; the theme's have to go with them
 * @param room The width it has beside the strip of pages, and the room kept free of a page at both edges as long as it isn't zoomed: the camera's. The view itself is laid out in it with [beside]
 * @param bar The room kept above the first page and under the top bar; the page goes up and down with it
 * @param bottomRoom The one under the last page: the same whether the bars show or not
 * @param onTap A single tap on the page, [onLink] one on a link
 */
@Composable
fun DocumentView(state: DocumentState, colors: PageColors, room: StripRoom, bar: BarRoom, bottomRoom: Dp, onTap: () -> Unit, onLink: (PageLink) -> Unit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val overscroll = rememberOverscrollEffect()
    val zoomSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val tapped by rememberUpdatedState(onTap)
    val followed by rememberUpdatedState(onLink)
    // Which of them is seen on the document's own paper differs between themes and palettes
    val marks = MaterialTheme.colorScheme.run { listOf(primaryFixedDim, inversePrimary, primaryContainer, onPrimaryFixedVariant, secondaryFixedDim, secondaryContainer, onSecondaryFixedVariant) }
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= TABLET_WIDTH_DP
    // Called while laying out: again with each step of the strip and of the bar, and before that step is drawn
    val measure = { size: IntSize ->
        if (size.width > 0 && size.height > 0) with(density) {
            val part = room.part()
            val whole = size.width + room.taken(this, part)
            fun frame(part: Float, top: Dp): Frame {
                val width = whole - room.taken(this, part)
                val side = room.side(part).roundToPx()
                val free = width - 2 * side
                val page = if (tablet) min(free, WIDEST_PAGE.roundToPx()) else free
                return Frame(width, size.height, top.roundToPx(), bottomRoom.roundToPx(), PAGE_GAP.toPx().toDouble(), side, page, sideways = whole > size.height)
            }
            val now = frame(part, bar.now)
            // Only the room is watched: the view would be laid out for every step of a scroll too
            Snapshot.withoutReadObservation { state.frameChanged(now, rest = frame(room.end, bar.end)) }
        }
    }
    val side = room.side(room.end)

    // A new picture fades in: frames are drawn until the last one is opaque
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(state, state.drawn) {
        val end = System.nanoTime() + CROSSFADE_NANOS
        while (withFrameNanos { it } < end) tick++
        tick++
    }

    Canvas(
        modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val content = measurable.measure(constraints)
                measure(IntSize(content.width, content.height))
                layout(content.width, content.height) { content.place(0, 0) }
            }
            .clipToBounds()
            .overscroll(overscroll)
            .pointerInput(state, overscroll, zoomSpec, side) {
                readingGestures(state, overscroll, onTap = { tapped() }, onLink = { followed(it) }, onDoubleTap = { state.toggleZoom(it, max(COLUMN_SIDE, side).toPx(), zoomSpec) })
            },
    ) {
        // Read here, so that a new picture and a step of the crossfade draw again without composing
        state.drawn
        tick
        val view = state.viewport ?: return@Canvas
        drawPages(state, colors, view, System.nanoTime())
        state.pressed?.let { (page, link) -> drawMark(link, view.rect(page), markOn(state.paperOf(page, link.boxes.first(), colors), marks)) }
    }
}

private fun DrawScope.drawPages(state: DocumentState, colors: PageColors, view: Viewport, now: Long) {
    val softWidth = RenderPlan.softWidth(view.frame)
    val tiles = RenderPlan.tiles(view, extra = 0).groupBy { it.page }
    for (page in view.visiblePages()) {
        // A page that can't be drawn has its own surface instead of paper
        if (page in state.failures) continue
        val rect = view.rect(page)
        drawPaper(colors, state.look(page), IntOffset(rect.left, rect.top), IntSize(rect.width, rect.height)) { drawPage(state, it, page, rect, softWidth, tiles[page].orEmpty(), now) }
    }
}

/** On a link while a finger is on it. */
private fun DrawScope.drawMark(link: PageLink, page: PageRect, mark: Mark) {
    val room = MARK_ROOM.toPx()
    for (box in link.boxes) {
        val left = page.left + (box.left * page.width).toFloat() - room
        val top = page.top + (box.top * page.height).toFloat() - room
        val size = Size(((box.right - box.left) * page.width).toFloat() + 2 * room, ((box.bottom - box.top) * page.height).toFloat() + 2 * room)
        drawRoundRect(mark.color, Offset(left, top), size, CornerRadius(MARK_CORNER.toPx()), blendMode = mark.blend)
    }
}

private fun Picture.alpha(now: Long): Float = ((now - born).toFloat() / CROSSFADE_NANOS).coerceIn(0f, 1f)

private fun DrawScope.drawPage(state: DocumentState, print: Print, page: Int, rect: PageRect, softWidth: Int, tiles: List<Piece.Tile>, now: Long) {
    fun put(image: ImageBitmap, at: IntOffset, size: IntSize, alpha: Float) = with(print) { draw(image, at, size, alpha) }
    val sharp = tiles.map { it to state.picture(it) }
    val complete = sharp.isNotEmpty() && sharp.all { (_, picture) -> picture != null && picture.alpha(now) == 1f }
    if (!complete) {
        for (piece in state.standIns(page, rect.width)) {
            val picture = state.picture(piece) ?: continue
            when (piece) {
                is Piece.Soft -> put(picture.image, IntOffset(rect.left, rect.top), IntSize(rect.width, rect.height), if (piece.width == softWidth) picture.alpha(now) else 1f)
                is Piece.Tile -> {
                    // Edges rounded each on its own, so neighbors meet without a line between them
                    val scale = rect.width.toDouble() / piece.pageWidth
                    val left = rect.left + (piece.column * RenderPlan.TILE * scale).roundToInt()
                    val top = rect.top + (piece.row * RenderPlan.TILE * scale).roundToInt()
                    val right = rect.left + ((piece.column * RenderPlan.TILE + picture.image.width) * scale).roundToInt()
                    val bottom = rect.top + ((piece.row * RenderPlan.TILE + picture.image.height) * scale).roundToInt()
                    if (right > 0 && left < size.width && bottom > 0 && top < size.height) put(picture.image, IntOffset(left, top), IntSize(right - left, bottom - top), 1f)
                }
            }
        }
    }
    for ((tile, picture) in sharp) {
        if (picture != null) put(picture.image, IntOffset(rect.left + tile.column * RenderPlan.TILE, rect.top + tile.row * RenderPlan.TILE), IntSize(picture.image.width, picture.image.height), picture.alpha(now))
    }
}

/**
 * All of the reading screen's gestures (LOGIKA §2.3, §3), in one place because they share one finger: scrolling with its fling, a pinch that also moves, a tap, a double tap, a tap on a link, which waits for no second one.
 */
private suspend fun PointerInputScope.readingGestures(state: DocumentState, overscroll: OverscrollEffect?, onTap: () -> Unit, onLink: (PageLink) -> Unit, onDoubleTap: suspend (Offset) -> Unit) = coroutineScope {
    val decay = splineBasedDecay<Offset>(this@readingGestures)
    val taps = Taps(viewConfiguration.doubleTapTimeoutMillis, DOUBLE_TAP_SLOP.toPx())
    // The bars wait for a second tap, so that a double tap doesn't blink them
    var waiting: Job? = null
    var motion: Job? = null

    fun single() {
        onTap()
        state.dropColumn()
    }

    fun drag(delta: Offset) {
        // Sideways there is nothing to stretch when the page is no wider than the screen
        val wanted = if (state.canMoveSideways) delta else delta.copy(x = 0f)
        if (overscroll == null) state.drag(wanted) else overscroll.applyToScroll(wanted, NestedScrollSource.UserInput) { state.drag(it) }
    }

    awaitEachGesture {
        val down = awaitFirstDown()
        // A press stops a fling, and that is all it does. A double tap's zoom goes on under it to its end; it is no tap either
        val repeated = taps.repeats(down.uptimeMillis, down.position.x, down.position.y)
        val stopped = repeated || state.flinging || state.zooming
        val second = taps.pressed(down.uptimeMillis, down.position.x, down.position.y)
        if (second) waiting?.cancel()
        val link = if (stopped || second) null else state.linkAt(down.position, LEAST_TOUCH.toPx())
        // Not at once: a drag may begin here
        val marking = link?.let {
            launch {
                delay(MARK_AFTER_MILLIS)
                state.pressed = it
            }
        }
        var follows = false
        if (!repeated) {
            if (!state.zooming) motion?.cancel()
            state.stopMoving()
        }
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var travel = Offset.Zero
        var dragging = false
        var pinching = false
        var inColumn = false
        var up = down
        fun moved() {
            if (dragging) return
            dragging = true
            marking?.cancel()
            state.pressed = null
            state.finishZoom()
            motion?.cancel()
            state.stopMoving()
        }
        try {
            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    up = event.changes.first()
                    // With the lift the tracker knows that the finger had stopped before it
                    tracker.addPointerInputChange(up)
                    break
                }
                if (pressed.size > 1) {
                    moved()
                    pinching = true
                    inColumn = false
                    val from = event.calculateCentroid(useCurrent = false)
                    val to = event.calculateCentroid(useCurrent = true)
                    if (from.isSpecified && to.isSpecified) state.pinch(event.calculateZoom(), from, to)
                    tracker.resetTracking()
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (pinching) {
                    pinching = false
                    state.pinchEnded()
                }
                val change = pressed.first()
                tracker.addPointerInputChange(change)
                val step = event.calculatePan()
                if (!dragging) {
                    travel += change.positionChange()
                    if (travel.getDistance() > viewConfiguration.touchSlop) {
                        moved()
                        inColumn = abs(travel.x) <= COLUMN_TANGENT * abs(travel.y)
                    }
                } else if (step != Offset.Zero) {
                    drag(if (inColumn) step.copy(x = 0f) else step)
                }
                if (dragging) change.consume()
            }
            follows = link != null && !dragging && !up.isConsumed
        } finally {
            if (pinching) state.pinchEnded()
            marking?.cancel()
            if (!follows) state.pressed = null
        }

        // Taken over by the system (a back swipe, the swipe for the hidden bars): Compose lifts the finger with an event already consumed. Neither a tap nor a throw
        val taken = up !== down && up.isConsumed
        when {
            dragging -> {
                if (taps.interrupted()) single()
                val limit = viewConfiguration.maximumFlingVelocity
                val measured = tracker.calculateVelocity(Velocity(limit, limit))
                val velocity = if (taken) Velocity.Zero else if (inColumn || !state.canMoveSideways) measured.copy(x = 0f) else measured
                motion = launch {
                    // Also without speed: it lets a stretched page go back
                    if (overscroll == null) state.fling(velocity, decay) else overscroll.applyToFling(velocity) { state.fling(it, decay) }
                }
            }
            follows && link != null -> {
                // Seen also when the tap was a quick one
                state.pressed = link
                taps.followed(up.uptimeMillis, up.position.x, up.position.y)
                launch {
                    delay(MARK_AFTER_MILLIS)
                    if (state.pressed === link) state.pressed = null
                }
                onLink(link.second)
            }
            taken || up.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis -> if (taps.interrupted()) single()
            else -> when (taps.lifted(up.uptimeMillis, up.position.x, up.position.y, stopped)) {
                Taps.Tap.NONE -> Unit
                Taps.Tap.FIRST -> {
                    state.prepareColumn(up.position)
                    waiting = launch {
                        delay(viewConfiguration.doubleTapTimeoutMillis)
                        single()
                    }
                }
                Taps.Tap.DOUBLE -> motion = launch { onDoubleTap(up.position) }
            }
        }
    }
}

/** The least a link takes of the screen for a finger, both ways: a footnote's link is a single digit (SPEC §6.8.2). */
private val LEAST_TOUCH = 32.dp
private val MARK_ROOM = 2.dp
private val MARK_CORNER = 4.dp
private const val MARK_AFTER_MILLIS = 100L

/** How far apart the taps of a double tap may be. */
private val DOUBLE_TAP_SLOP = 48.dp

/** Something that stands in the middle of the part of [page] that is on the screen, and moves with it: the loading shape, what went wrong. */
@Composable
fun OnPage(state: DocumentState, page: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.layout { measurable, constraints ->
            val content = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val rect = state.viewport?.rect(page) ?: return@layout
                val left = max(rect.left, 0)
                val right = min(rect.right, constraints.maxWidth)
                val top = max(rect.top, 0)
                val bottom = min(rect.bottom, constraints.maxHeight)
                // Never over the page next to it: with only a strip of this one on the screen it slides out with it
                content.place((left + right - content.width) / 2, ((top + bottom - content.height) / 2).coerceIn(rect.top, max(rect.top, rect.bottom - content.height)))
            }
        }.drawWithContent {
            val rect = state.viewport?.rect(page) ?: return@drawWithContent
            clipRect(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat()) { this@drawWithContent.drawContent() }
        },
    ) { content() }
}
