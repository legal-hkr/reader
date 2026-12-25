package sh.hnet.reader.ui.components

import android.animation.ValueAnimator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.toSize
import sh.hnet.reader.document.Preview

/** A document's picture on the start screen: where its page comes out of (SPEC §5.3). */
@Stable
class Origin(val address: String, val topCorner: Float, val bottomCorner: Float) {
    /** In the window's pixels, also where the list or a bar covers it; [shown] is the part that can be seen. */
    var place by mutableStateOf(Rect.Zero)
    var shown by mutableStateOf(Rect.Zero)
    var preview by mutableStateOf<Preview>(Preview.Blank)
}

/** The way of a document from its picture on the start screen to the reading screen. */
@Stable
class Flights {
    private val origins = mutableStateMapOf<String, Origin>()

    /** The picture a document is opened from, until its page has landed; null when it is opened without one. */
    var departure by mutableStateOf<Origin?>(null)
        private set

    /** The document on its way and how far it is from its picture, from 0 to 1. */
    var flying by mutableStateOf<Pair<String, () -> Float>?>(null)

    internal fun add(origin: Origin) {
        origins[origin.address] = origin
    }

    internal fun remove(origin: Origin) {
        if (origins[origin.address] === origin) origins.remove(origin.address)
    }

    /** Just before the document is opened. */
    fun depart(address: String) {
        departure = origins[address]?.takeIf { areWanted && it.preview is Preview.Drawn && !it.shown.isEmpty }
    }

    fun landed(address: String) {
        if (departure?.address == address) departure = null
    }

    companion object {
        /** Not with the system's animations off (SPEC §6.14). */
        val areWanted: Boolean get() = ValueAnimator.areAnimatorsEnabled()
    }
}

val LocalFlights = staticCompositionLocalOf<Flights?> { null }

/** Marks a document's picture as the place its page comes out of. It isn't seen while the page flies. */
@Composable
fun Modifier.origin(address: String?, preview: Preview, topCorner: Dp, bottomCorner: Dp = topCorner): Modifier {
    val flights = LocalFlights.current ?: return this
    if (address == null) return this
    val density = LocalDensity.current
    val origin = remember(flights, address, density, topCorner, bottomCorner) { with(density) { Origin(address, topCorner.toPx(), bottomCorner.toPx()) } }
    SideEffect { origin.preview = preview }
    DisposableEffect(flights, origin) {
        flights.add(origin)
        onDispose { flights.remove(origin) }
    }
    return onGloballyPositioned {
        origin.place = Rect(it.positionInRoot(), it.size.toSize())
        origin.shown = it.boundsInRoot()
    }.drawWithContent {
        // Next to it the page covers it; it is there when Back is made during the flight
        if (flights.flying?.let { (flying, distance) -> flying == address && distance() > NEXT_TO_IT } != true) drawContent()
    }
}

private const val NEXT_TO_IT = 0.15f
