package sh.hnet.reader.ui.reading

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import sh.hnet.reader.R

private val THUMB_HEIGHT = 48.dp
private val THUMB_TOUCH = 48.dp
private val THUMB_WIDTH = 4.dp
private val THUMB_INSET = 4.dp

/** In how many places along the thumb the color under it is looked at. */
private const val SAMPLES = 8

/** Shorter documents are scrolled as quickly by the finger alone (SPEC §6.3.1). */
private const val FEWEST_PAGES = 4

/** From this many pages the number shows while scrolling, too. */
private const val PAGES_WITH_NUMBER = 10
private const val TICK_PAGES = 10
private val BUBBLE_WIDTH = 232.dp
private const val HIDE_AFTER_MILLIS = 1_500L

/**
 * The family's fast scroller (Music's, Gallery's) for a document (SPEC §6.3.1): a thumb on the end edge, shown while the pages scroll and 1.5 s after; dragged, it moves evenly by pages with the page's number beside it, and let go it leaves the top of that page under the top bar. Hidden from TalkBack.
 */
@Composable
fun DocumentScroller(document: DocumentState, modifier: Modifier = Modifier) {
    if (document.pageCount < FEWEST_PAGES) return
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val scroll = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    var shown by remember(document) { mutableStateOf(false) }
    var dragging by remember(document) { mutableStateOf(false) }
    // Where the finger has the thumb, also past the ends of the track: coming back, it takes the thumb along only from where it left it
    var held by remember(document) { mutableDoubleStateOf(0.0) }
    val thumb = { if (dragging) held.coerceIn(0.0, 1.0) else document.progress }

    LaunchedEffect(document, dragging) {
        if (dragging) shown = true
        // The place, not the height of the pages above it: those are still being measured after the opening
        snapshotFlow { document.viewport }.filterNotNull().map { view -> view.place().let { it.page to (it.down * 1000).roundToInt() } }.distinctUntilChanged().drop(if (dragging || shown) 0 else 1).collectLatest {
            shown = true
            delay(HIDE_AFTER_MILLIS)
            shown = false
        }
    }
    LaunchedEffect(document, dragging) {
        // At each new section, or every ten pages without a table of contents
        if (dragging) snapshotFlow { if (document.contents?.isEmpty == false) document.currentEntry else document.currentPage / TICK_PAGES }.drop(1).collect { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    }

    BoxWithConstraints(modifier.fillMaxHeight().clearAndSetSemantics {}) {
        val track = with(LocalDensity.current) { (maxHeight - THUMB_HEIGHT).toPx() }.coerceAtLeast(1f)
        val trackNow by rememberUpdatedState(track)
        AnimatedVisibility(
            visible = shown || dragging,
            enter = fadeIn(),
            exit = fadeOut(),
            // Read while placing: it changes with every frame of a scroll
            modifier = Modifier.align(Alignment.TopEnd).offset { IntOffset(0, (thumb() * track).roundToInt()) },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dragging || document.pageCount >= PAGES_WITH_NUMBER) PageNumber(document, dragging)
                Box(
                    Modifier
                        .size(THUMB_TOUCH, THUMB_HEIGHT)
                        // Caught while the page still flies, it stops it, before any drag
                        .pointerInput(document) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                document.stopMoving()
                            }
                        }
                        .pointerInput(document) {
                            fun letGo() {
                                dragging = false
                                // Drawn to the very beginning or end it stays there
                                if (held > 0 && held < 1) scope.launch { document.goTo(document.currentPage, scroll) }
                            }
                            detectVerticalDragGestures(
                                onDragStart = {
                                    held = document.progress
                                    dragging = true
                                },
                                onDragEnd = ::letGo,
                                onDragCancel = ::letGo,
                            ) { change, amount ->
                                change.consume()
                                held += amount / trackNow
                                document.scrollTo(thumb())
                            }
                        },
                ) {
                    Box(Modifier.align(Alignment.CenterEnd).padding(end = THUMB_INSET).size(THUMB_WIDTH, THUMB_HEIGHT).clip(CircleShape).background(thumbColor(document) { thumb() * trackNow }))
                }
            }
        }
    }
}

/** The theme's primary color or its inverse, whichever is seen better over what lies under the thumb: the paper is white in both themes, a picture on it or the room beside it may be dark. [down]: where the thumb is on its track. */
@Composable
private fun thumbColor(document: DocumentState, down: () -> Double): Color {
    val colors = MaterialTheme.colorScheme
    val height = with(LocalDensity.current) { THUMB_HEIGHT.toPx() }
    val inset = with(LocalDensity.current) { (THUMB_INSET + THUMB_WIDTH / 2).toPx() }
    val where by rememberUpdatedState(down)
    val chosen by remember(document, colors, height, inset) {
        val own = listOf(colors.primary, colors.inversePrimary)
        val luminances = own.map { it.luminance() }
        val beside = colors.surfaceDim.luminance()
        derivedStateOf {
            val frame = document.viewport?.frame ?: return@derivedStateOf own.first()
            val x = frame.width - frame.side - inset
            val top = frame.top + where()
            own[clearest(luminances, List(SAMPLES) { document.colorAt(x.toDouble(), top + height * (it + 0.5) / SAMPLES)?.luminance() ?: beside })]
        }
    }
    val color by animateColorAsState(chosen, MaterialTheme.motionScheme.fastEffectsSpec(), label = "thumb")
    return color
}

/** "47 of 124": small while the pages scroll, larger and with the section while the thumb is dragged. Not a Surface: that one would keep touches from the page under it. */
@Composable
private fun PageNumber(document: DocumentState, dragging: Boolean) {
    val colors = MaterialTheme.colorScheme
    val color = if (dragging) colors.onPrimaryContainer else colors.onSurface
    Column(
        Modifier
            .background(if (dragging) colors.primaryContainer else colors.surfaceContainerHigh, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 6.dp, bottomStart = 24.dp))
            .then(if (dragging) Modifier.widthIn(max = BUBBLE_WIDTH).padding(horizontal = 16.dp, vertical = 12.dp) else Modifier.padding(horizontal = 12.dp, vertical = 8.dp)),
        horizontalAlignment = Alignment.End,
    ) {
        Text(
            stringResource(R.string.label_number_of, document.currentPage + 1, document.pageCount),
            style = (if (dragging) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge).copy(fontFeatureSettings = "tnum"),
            color = color,
            maxLines = 1,
        )
        val section = if (dragging) document.currentEntry?.let { document.contents?.entries?.getOrNull(it)?.title } else null
        if (section != null) Text(section, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
