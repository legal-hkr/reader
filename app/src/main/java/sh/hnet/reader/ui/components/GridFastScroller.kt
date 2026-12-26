package sh.hnet.reader.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val THUMB_HEIGHT = 48.dp
private val THUMB_TOUCH = 48.dp

/** How a grid stands, in rows [height] pixels high: [behind] above the screen, [most] when the end is reached. */
private class GridRows(val columns: Int, val height: Float, val behind: Float, val most: Float)

/** Null while there is nothing to scroll. Rows not on the screen count as high as those that are. */
private fun LazyGridState.rows(count: Int): GridRows? {
    val info = layoutInfo
    val first = info.visibleItemsInfo.firstOrNull() ?: return null
    val last = info.visibleItemsInfo.last()
    val columns = info.maxSpan.coerceAtLeast(1)
    val height = (info.visibleItemsInfo.maxOf { it.offset.y + it.size.height } - first.offset.y + info.mainAxisItemSpacing).toFloat() / (last.row - first.row + 1)
    if (height <= 0) return null
    val all = (count + columns - 1) / columns
    val most = all - (info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding + info.mainAxisItemSpacing) / height
    return if (most <= 0) null else GridRows(columns, height, firstVisibleItemIndex / columns + firstVisibleItemScrollOffset / height, most)
}

/**
 * Gallery's fast scroller for a grid: a thumb on the end edge, shown while the grid scrolls and 1.5 s after; dragged, it moves the grid evenly by its rows and a bubble shows what is there. Hidden from TalkBack, which pages.
 *
 * @param label The bubble's text for the entry at an index; null for no bubble
 * @param isGuided Whether the app itself is moving the grid: nothing to show the thumb for
 * @param touchWidth How far from the edge the thumb can be taken; narrower where it would cover what can be tapped
 */
@Composable
fun GridFastScroller(state: LazyGridState, itemCount: Int, label: ((Int) -> String)?, modifier: Modifier = Modifier, touchWidth: Dp = THUMB_TOUCH, isGuided: Boolean = false) {
    if (itemCount < 2) return
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    // Where the finger has the thumb, also past the ends of the track: coming back, it takes the thumb along only from where it left it
    var held by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    val scrolling = state.isScrollInProgress && !isGuided
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) shown = true else { delay(1500); shown = false }
    }
    val count by rememberUpdatedState(itemCount)
    val labelNow by rememberUpdatedState(label)

    BoxWithConstraints(modifier.fillMaxHeight().clearAndSetSemantics {}) {
        val density = LocalDensity.current
        val trackPx = with(density) { (maxHeight - THUMB_HEIGHT).toPx() }.coerceAtLeast(1f)
        // Read through derived state: the scroll position changes every frame, the thumb only when its place does
        val listFraction by remember(state, itemCount) {
            derivedStateOf { state.rows(itemCount)?.let { (it.behind / it.most).coerceIn(0f, 1f) } ?: 0f }
        }
        val fraction = if (dragging) held.coerceIn(0f, 1f) else listFraction
        val thumbY = (fraction * trackPx).roundToInt()
        val trackPxNow by rememberUpdatedState(trackPx)
        val listFractionNow by rememberUpdatedState(listFraction)

        AnimatedVisibility(
            visible = shown || dragging,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd).offset { IntOffset(0, thumbY) },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                labelNow?.takeIf { dragging }?.let { text ->
                    Box(
                        Modifier
                            .widthIn(min = 64.dp)
                            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 6.dp, bottomStart = 24.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        // From the first entry at the top to the last one at the bottom: always one that is on the screen
                        Text(
                            text((fraction * (itemCount - 1)).roundToInt()),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
                Box(
                    Modifier
                        .size(touchWidth, THUMB_HEIGHT)
                        .pointerInput(Unit) {
                            var job: Job? = null
                            detectVerticalDragGestures(
                                onDragStart = {
                                    held = listFractionNow
                                    dragging = true
                                },
                                onDragEnd = { dragging = false },
                                onDragCancel = { dragging = false },
                            ) { change, amount ->
                                change.consume()
                                held += amount / trackPxNow
                                val rows = state.rows(count) ?: return@detectVerticalDragGestures
                                // The same measure as the thumb's place: taken up it doesn't move the grid, let go it stays
                                val behind = held.coerceIn(0f, 1f) * rows.most
                                job?.cancel()
                                job = scope.launch { state.scrollToItem(behind.toInt() * rows.columns, (behind % 1 * rows.height).roundToInt()) }
                            }
                        },
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 4.dp)
                            .size(4.dp, THUMB_HEIGHT)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}
