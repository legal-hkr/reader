package sh.hnet.reader.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import sh.hnet.reader.R

/**
 * The family's swipe to remove (as Dialer's, here to both sides): the error container with the delete icon and [label] shows behind the row, and the caller removes at once and offers Undo. Clipped to the row's own [shape].
 */
@Composable
fun SwipeToRemove(shape: Shape, label: String, onRemove: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val dismiss = rememberSwipeToDismissBoxState()
    // Removed, until the list drops the row a frame or two later: kept out of sight rather than springing back
    var removed by remember { mutableStateOf(false) }
    // Not currentValue: that changes half way, with the finger still down. A row gone from under it leaves the rest of the gesture to what is around it, and a bottom sheet takes it for a swipe that closes it
    LaunchedEffect(dismiss.settledValue) {
        if (dismiss.settledValue != SwipeToDismissBoxValue.Settled) {
            removed = true
            onRemove()
            // Saved per key: a row put back by Undo would remove itself again
            dismiss.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }
    // Still here a while later (it couldn't be removed): shown again
    LaunchedEffect(removed) {
        if (removed) {
            delay(SHOW_AGAIN_MS)
            removed = false
        }
    }
    SwipeToDismissBox(
        state = dismiss,
        modifier = modifier.clip(shape),
        backgroundContent = {
            val direction = dismiss.dismissDirection
            if (direction != SwipeToDismissBoxValue.Settled) {
                val fromStart = direction == SwipeToDismissBoxValue.StartToEnd
                Row(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, if (fromStart) Alignment.Start else Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val icon = @Composable { Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer) }
                    if (fromStart) icon()
                    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                    if (!fromStart) icon()
                }
            }
        },
    ) { Box(Modifier.alpha(if (removed) 0f else 1f)) { content() } }
}

/** How long a removed row stays out of sight while still in the list. */
private const val SHOW_AGAIN_MS = 2_000L
