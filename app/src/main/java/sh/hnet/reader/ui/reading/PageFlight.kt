package sh.hnet.reader.ui.reading

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import sh.hnet.reader.document.Preview
import sh.hnet.reader.pages.Margins
import sh.hnet.reader.pages.PagePoint
import sh.hnet.reader.pages.Place
import sh.hnet.reader.ui.components.Flights
import sh.hnet.reader.ui.components.Origin

/** How far a page is on its way out of its picture on the start screen: 0 in the picture, 1 on the reading screen. In Gallery's time and easing when it [flies], its photos fly the same way; else no longer than the pages' own transition takes. */
@Composable
fun Transition<EnterExitState>.distance(flies: Boolean): State<Float> {
    val other = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    return animateFloat({ if (flies) tween(FLIGHT_MILLIS, easing = StandardEasing) else other }, label = "page") { if (it == EnterExitState.Visible) 1f else 0f }
}

private const val FLIGHT_MILLIS = 350

/** M3's standard easing. */
private val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** The row of the start screen shows the first page, not the place of reading: its picture gives way to the page in this part of the way. */
private const val FIRST_PAGE_UNTIL = 0.4f

/** The picture's beginning lies at most this part of the screen from the place it was made for. */
private const val NEAR = 0.25

/**
 * The page growing out of its picture on the start screen (SPEC §5.3), as Gallery's photos do: only the paper flies, the reading screen's background fades by itself under it. The picture's width becomes the page's, its edges the paper's, and what it shows stays where it is on the page.
 *
 * @param transition The screen's own way in and out
 * @param document Null until the document is open
 * @param content The paper, without a background of its own
 * @param colors Those the pages are shown in, here and in the picture
 * @param side The free room at both edges, [topRoom] the one above the page
 * @param margins How the pages are cropped, as far as it is known; the picture always shows whole ones
 */
@Composable
fun PageFlight(flights: Flights?, address: String, transition: Transition<EnterExitState>, document: DocumentState?, failed: Boolean, colors: PageColors, side: Dp, topRoom: Dp, margins: Margins?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val departure = flights?.departure?.takeIf { it.address == address }
    val distance = transition.distance(flies = departure != null && transition.targetState == EnterExitState.Visible)
    val landed = transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible
    // Kept over the page until it is sharp: a page that is still being drawn would blink out
    var cover by remember { mutableStateOf(departure?.preview as? Preview.Drawn) }
    val coverAlpha = remember { Animatable(1f) }
    val fade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    if (flights != null) {
        LaunchedEffect(landed) { if (landed) flights.landed(address) }
        DisposableEffect(flights, address) { onDispose { flights.landed(address) } }
        val flies = departure != null
        DisposableEffect(flights, flies) {
            val mine = address to { distance.value }
            if (flies) flights.flying = mine
            onDispose { if (flights.flying === mine) flights.flying = null }
        }
    }
    LaunchedEffect(document, failed) {
        if (cover == null) return@LaunchedEffect
        if (!failed) {
            if (document == null) return@LaunchedEffect
            val began = snapshotFlow { document.viewport }.filterNotNull().first().place()
            // Or until the reader moves the page
            snapshotFlow { document.isSharp || document.failures.isNotEmpty() || document.viewport?.place()?.isNear(began) == false }.first { it }
            coverAlpha.animateTo(0f, fade)
        }
        cover = null
    }

    // Before the document is open its paper is taken for A4
    val crop = remember(departure, margins) { margins?.window(departure?.preview.start?.page ?: 0, PAPER_RATIO.toDouble(), null) ?: Margins.WHOLE }

    /** Where on the reading screen a [point] of the document lies, and how wide the page is there; without a point, or before the document is open, the place under the top bar. */
    fun anchor(point: PagePoint?, width: Float): Rect = with(density) {
        val view = document?.viewport
        if (view == null) {
            val whole = (width - 2 * side.toPx()) / (crop.right - crop.left).toFloat()
            val cut = (crop.top - (point?.down ?: crop.top)).coerceAtLeast(0.0).toFloat()
            return Rect(Offset(side.toPx() - crop.left.toFloat() * whole, topRoom.toPx() - cut * whole * PAPER_RATIO), Size(whole, 0f))
        }
        val place = view.place()
        val from = point ?: PagePoint(place.page, place.down)
        val page = view.rect(from.page)
        Rect(Offset(page.left.toFloat(), page.top + (from.down * page.height).toFloat()), Size(page.width.toFloat(), 0f))
    }

    /** Whether [point] is about where the document has opened. */
    fun isHere(point: PagePoint): Boolean {
        val view = document?.viewport ?: return true
        return view.rect(point.page).let { abs(it.top + point.down * it.height - view.frame.top) < view.frame.height * NEAR }
    }

    /** The paper on the screen: from the first page's edge to the last one's. */
    fun paper(size: Size): Rect {
        val view = document?.viewport ?: return with(density) { Rect(side.toPx(), if (departure?.preview.start?.let { it.down <= crop.top } == true) topRoom.toPx() else 0f, size.width - side.toPx(), size.height) }
        val pages = view.visiblePages().map { view.window(it) }
        if (pages.isEmpty()) return Rect(Offset.Zero, size)
        return Rect(
            pages.minOf { it.left }.toFloat().coerceAtLeast(0f),
            pages.minOf { it.top }.toFloat().coerceAtLeast(0f),
            pages.maxOf { it.right }.toFloat().coerceAtMost(size.width),
            pages.maxOf { it.bottom }.toFloat().coerceAtMost(size.height),
        )
    }

    /** Null when the page doesn't fly: it has landed, was opened without a picture, or the phone has been turned. */
    fun leg(size: Size): Leg? {
        val part = distance.value
        val origin = departure?.takeIf { part != 1f && size.height > size.width && it.place.width > 0 } ?: return null
        return Leg(origin, anchor(origin.preview.start?.takeIf(::isHere), size.width), part)
    }

    val edges = remember(departure, document) {
        object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                val leg = leg(size) ?: return Outline.Rectangle(Rect(Offset.Zero, size))
                val rect = lerp(leg.origin.shown, paper(size), leg.part)
                val rest = (1 - leg.part).coerceIn(0f, 1f)
                val top = CornerRadius(leg.origin.topCorner * rest)
                val bottom = CornerRadius(leg.origin.bottomCorner * rest)
                return Outline.Rounded(RoundRect(rect, top, top, bottom, bottom))
            }
        }
    }
    Box(
        modifier.drawBehind { drawRect(colors.ground, alpha = leg(size)?.part?.coerceIn(0f, 1f) ?: 1f) }.graphicsLayer {
            clip = leg(size) != null
            shape = edges
        },
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val leg = leg(size) ?: return@graphicsLayer
                transformOrigin = TransformOrigin(0f, 0f)
                val scale = lerp(leg.origin.place.width / leg.anchor.width, 1f, leg.part)
                scaleX = scale
                scaleY = scale
                val at = lerp(leg.origin.place.topLeft, leg.anchor.topLeft, leg.part)
                translationX = at.x - leg.anchor.left * scale
                translationY = at.y - leg.anchor.top * scale
            },
        ) {
            content()
            cover?.let { picture ->
                Canvas(Modifier.fillMaxSize()) {
                    val anchor = anchor(picture.start, size.width)
                    val alpha = if (picture.start != null) coverAlpha.value else coverAlpha.value * (1 - distance.value / FIRST_PAGE_UNTIL)
                    val height = anchor.width * picture.image.height / picture.image.width
                    if (alpha <= 0) return@Canvas
                    fun DrawScope.draw() = drawPreview(picture, colors, IntOffset(anchor.left.roundToInt(), anchor.top.roundToInt()), IntSize(anchor.width.roundToInt(), height.roundToInt()), alpha.coerceAtMost(1f))
                    // Once it has landed nothing else keeps it off the cropped margins
                    if (document?.margins == null || leg(size) != null) draw() else paper(size).let { clipRect(it.left, it.top, it.right, it.bottom) { draw() } }
                }
            }
        }
    }
}

private fun Place.isNear(other: Place): Boolean = page == other.page && abs(down - other.down) < 0.01 && abs(zoom - other.zoom) < 0.01

private val Preview?.start: PagePoint? get() = (this as? Preview.Drawn)?.start

private class Leg(val origin: Origin, val anchor: Rect, val part: Float)
