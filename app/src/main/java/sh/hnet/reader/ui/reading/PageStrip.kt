package sh.hnet.reader.ui.reading

import android.content.res.Configuration
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.offset
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import sh.hnet.reader.R
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.ui.components.GridFastScroller
import sh.hnet.reader.ui.components.TooltipIconButton

private val STRIP = 88.dp

/** With less than this beside the strip the page would be too small to be of use. */
private val LEAST_PAGE = 232.dp

private val PREVIEW = 64.dp
private val SIDE = 12.dp
private val CLOSE_ROW = 48.dp

/** Less than usual: the previews under it have to be tapped too. */
private val SCROLLER_TOUCH = 24.dp

/**
 * How the strip of pages and the document share the width (SPEC §6.10.4). The pages move over as the strip comes in, so nothing of them is ever covered.
 *
 * @param strip The strip's width, with the camera's room at its edge
 * @param alone The room at both edges of the pages without the strip, [beside] the one with it: the strip stands where the other one was
 * @param isOpen Whether the strip is open or opening
 * @param part How much of the strip is in, from 0 to 1; read while laying out
 */
class StripRoom(val strip: Dp, private val alone: Dp, private val beside: Dp, val isOpen: Boolean, val part: () -> Float) {
    /** What [part] is on its way to. */
    val end: Float get() = if (isOpen) 1f else 0f

    /** The pixels a [part] of the strip takes from the pages. */
    fun taken(density: Density, part: Float): Int = with(density) { (strip * part).roundToPx() }

    fun side(part: Float): Dp = lerp(alone, beside, part)
}

/** @param start The camera's room at the start edge, [end] the one at the other, [side] the one the pages keep at both */
@Composable
fun rememberStripRoom(document: DocumentState?, start: Dp, end: Dp, side: Dp): StripRoom {
    val configuration = LocalConfiguration.current
    val isOpen = document?.beside == true && configuration.hasRoomForStrip
    // A window made too narrow ends the search
    LaunchedEffect(document, isOpen) { if (!isOpen) document?.closeBeside() }
    val part = animateFloatAsState(if (isOpen) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "strip")
    val strip = start + STRIP
    return remember(strip, side, end, isOpen, part) { StripRoom(strip, side, end, isOpen) { part.value.coerceIn(0f, 1f) } }
}

val Configuration.hasRoomForStrip: Boolean get() = screenWidthDp.dp - STRIP >= LEAST_PAGE

/**
 * The room the top bar takes from the page, which goes up with it in the bar's own motion and stops just below the camera: under it the reader scrolls the page (the owner, 26 Dec 2026). The strip of previews goes up to the edge of the screen.
 *
 * @param height All of it, with the system's bar
 * @param camera What is left of it when the bar has gone
 * @param part How much of the bar is in, from 0 to 1; read while laying out
 */
class BarRoom(private val height: Dp, private val camera: Dp, private val isShown: Boolean, val part: () -> Float) {
    val now: Dp get() = lerp(camera, height, part())

    /** What [now] is on its way to. */
    val end: Dp get() = if (isShown) height else camera
}

/** As high as the room allows, but for [top], read while laying out, and [bottom]. */
fun Modifier.between(top: () -> Dp, bottom: Dp): Modifier = layout { measurable, constraints ->
    val above = top().roundToPx()
    val content = measurable.measure(constraints.offset(vertical = -above - bottom.roundToPx()))
    layout(content.width, constraints.maxHeight) { content.place(0, above) }
}

/** Laid out in the width the strip leaves. */
fun Modifier.beside(room: StripRoom): Modifier = layout { measurable, constraints ->
    val taken = room.taken(this, room.part())
    val width = (constraints.maxWidth - taken).coerceAtLeast(0)
    val content = measurable.measure(constraints.copy(minWidth = min(constraints.minWidth, width), maxWidth = width))
    layout(constraints.maxWidth, content.height) { content.placeRelative(taken, 0) }
}

/**
 * The document's pages in a strip beside the one that is read (SPEC §6.10.4, board 11b), for finding a page by how it looks: a tap shows a page and leaves the strip where it is, a scroll of the document takes the strip along. When the bars go, the strip grows with its previews up to the edge of the screen (the owner, 26 Dec 2026).
 *
 * @param pages The colors the document's pages are shown in
 * @param bookmarks The pages with a bookmark
 * @param start The camera's room at the start edge, [top] the one above, [bottom] the system bar's below
 * @param bars How much of the top bar is in, from 0 to 1; read while laying out
 */
@Composable
fun PageStrip(document: DocumentState, pages: PageColors, bookmarks: Set<Int>, room: StripRoom, start: Dp, top: Dp, bottom: Dp, bars: () -> Float, onTry: (Spot) -> Unit, onClose: () -> Unit) {
    // The ground the document lies on: another tone than the bars' in both themes (the owner, 26 Dec 2026)
    val color = MaterialTheme.colorScheme.surfaceDim
    val grid = remember(document, document.besideOpenings) { LazyGridState(document.besideFrom ?: (document.aimedPage - 1).coerceAtLeast(0)) }
    val width = shownThumbnails(document, grid, with(LocalDensity.current) { PREVIEW.roundToPx() }, columns = 1)
    // The page tapped last: the strip doesn't move for it
    var tapped by remember(document) { mutableIntStateOf(-1) }
    val guide = remember(grid) { StripGuide(grid) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(document, guide) {
        var height = 0
        snapshotFlow { grid.layoutInfo.viewportSize.height to guide.seenHeight }.filter { it.first > 0 }.collect { (now, _) ->
            // As the strip opens and after a turn; then with each step of the bars
            if (now == height) guide.keep(document.aimedPage)
            else if (document.besideFrom == null) guide.center(document.aimedPage)
            document.besideFrom = null
            height = now
        }
    }
    LaunchedEffect(guide) { snapshotFlow { grid.isScrollInProgress && !guide.isMoving }.filter { it }.collect { guide.leave() } }
    LaunchedEffect(document, guide, spec) {
        // The current page stays in the middle as the document moves (the owner, 26 Dec 2026)
        var page = document.aimedPage
        var place = document.place()
        snapshotFlow { document.aimedPage to document.place() }
            .filter { (nextPage, nextPlace) ->
                // Another page may be the current one only because the view has another size: no reason to take the strip from where the reader has it
                val goes = nextPage != page && (nextPlace != place || document.isJumping || guide.follows)
                page = nextPage
                place = nextPlace
                goes
            }
            .map { it.first }
            .collectLatest { next ->
                if (next == tapped) return@collectLatest guide.leave()
                tapped = -1
                guide.glideTo(next, spec)
            }
    }

    // Under the top bar and the row with the close button; both go up together
    val barRoom = top + TopAppBarDefaults.TopAppBarExpandedHeight + CLOSE_ROW
    val padding = remember(start, barRoom, bottom, bars) { GridPadding(start + SIDE, SIDE, bottom + SIDE) { lerp(SIDE, barRoom, bars()) } }
    Box(
        Modifier
            .width(room.strip)
            .fillMaxHeight()
            .offset { IntOffset(room.taken(this, room.part()) - room.taken(this, 1f), 0) }
            .shadow(1.dp)
            .background(color)
            // As a Surface does: what isn't a preview keeps touches from the page as well
            .pointerInput(Unit) {},
    ) {
        LazyVerticalGrid(
            // One column in landscape too (the owner, 26 Dec 2026)
            GridCells.Fixed(1),
            state = grid,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(document.pageCount) { page ->
                val current by remember(document, page) { derivedStateOf { document.aimedPage == page } }
                PageCell(document, pages, page, width, current, page in bookmarks) {
                    tapped = page
                    onTry(Spot(page))
                }
            }
        }
        GridFastScroller(
            grid,
            document.pageCount,
            label = null,
            Modifier.align(Alignment.TopEnd).between({ barRoom * bars() }, bottom),
            touchWidth = SCROLLER_TOUCH,
            isGuided = guide.isMoving,
        )
        // Over the previews; with the bars hidden Back closes the strip
        Box(
            Modifier
                .offset { IntOffset(0, (barRoom * bars() - CLOSE_ROW).roundToPx()) }
                .fillMaxWidth()
                .height(CLOSE_ROW)
                .background(color)
                .pointerInput(Unit) {}
                .padding(start = start),
            contentAlignment = Alignment.Center,
        ) {
            TooltipIconButton(R.drawable.ic_close, stringResource(R.string.content_description_close_previews), onClose)
        }
    }
}

/** [above] is read while laying out: the previews go up with the top bar without composing anything. */
private class GridPadding(private val start: Dp, private val end: Dp, private val below: Dp, private val above: () -> Dp) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) start else end

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) end else start

    override fun calculateTopPadding(): Dp = above()

    override fun calculateBottomPadding(): Dp = below
}

/** Keeps a page in the middle of the strip, as far as its ends allow. A finger on the strip always wins. */
private class StripGuide(private val grid: LazyGridState) {
    var isMoving by mutableStateOf(false)
        private set

    /** Whether the current page is in the middle, and not where a tap or a finger has left the strip. */
    var follows = false
        private set

    /** Kept from one page to the next, so that a long scroll of the document is one motion of the strip. */
    private var velocity = 0f

    /** The height the previews are seen in. */
    val seenHeight: Int get() = grid.layoutInfo.run { viewportEndOffset - afterContentPadding }

    /** The strip stays where it is. */
    fun leave() {
        follows = false
        velocity = 0f
    }

    /** The height has changed under a page that is in the middle. */
    suspend fun keep(page: Int) {
        // A glide sees to it by itself
        if (follows && !isMoving) move { distance(page)?.let { grid.scrollBy(it) } }
    }

    /** At once, without a motion. */
    suspend fun center(page: Int) = move {
        val cell = grid.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@move
        grid.scrollToItem(page, -(seenHeight - cell.size.height) / 2)
        // Cells differ in height
        awaitCell(page)
        distance(page)?.let { grid.scrollBy(it) }
    }

    suspend fun glideTo(page: Int, spec: AnimationSpec<Float>) = move {
        val cells = grid.layoutInfo.visibleItemsInfo
        if (cells.isEmpty()) return@move
        // From afar only the last of the way
        if (page < cells.first().index - cells.size || page > cells.last().index + cells.size) {
            velocity = 0f
            grid.scrollToItem(page, if (page < cells.first().index) 0 else cells.last().size.height - seenHeight)
            awaitCell(page)
        }
        // The second time only when cells that weren't seen turned out to be of another height
        repeat(2) {
            val way = distance(page) ?: return@move
            if (abs(way) < 1) return@move
            grid.scroll {
                var done = 0f
                animate(0f, way, velocity, spec) { value, speed ->
                    done += scrollBy(value - done)
                    velocity = speed
                }
            }
            velocity = 0f
        }
    }

    private suspend fun move(block: suspend () -> Unit) {
        isMoving = true
        follows = true
        try {
            block()
        } catch (_: CancellationException) {
            // On to the next page, or a finger has taken the strip over
            currentCoroutineContext().ensureActive()
            leave()
        } finally {
            isMoving = false
        }
    }

    private suspend fun awaitCell(page: Int) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.index == page } }.first { it }
    }

    /** How far the strip has to go for [page] to be in the middle, or for its end to be reached; cells that aren't seen count as high as those that are. */
    private fun distance(page: Int): Float? {
        val cells = grid.layoutInfo.visibleItemsInfo
        val first = cells.firstOrNull() ?: return null
        val last = cells.last()
        val row = (last.offset.y + last.size.height - first.offset.y + grid.layoutInfo.mainAxisItemSpacing).toFloat() / cells.size
        val cell = cells.firstOrNull { it.index == page } ?: if (page < first.index) first else last
        val middle = cell.offset.y + cell.size.height / 2f + (page - cell.index) * row
        val least = first.offset.y - first.index * row
        val most = last.offset.y + last.size.height + (grid.layoutInfo.totalItemsCount - 1 - last.index) * row - seenHeight
        return (middle - seenHeight / 2f).coerceAtMost(most).coerceAtLeast(least)
    }
}
