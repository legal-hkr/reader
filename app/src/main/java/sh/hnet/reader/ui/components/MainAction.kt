package sh.hnet.reader.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp

/** Room a list leaves under its last row for the main action's pill over it: 56 dp of the pill and 16 dp on either side. */
val MAIN_ACTION_CLEARANCE = 88.dp

/** Where a screen's main action stands (Dialer's): centered at the bottom, over the system's navigation bar, 16 dp from the edges and risen above a showing snackbar ([LocalSnackbarLift]). */
@Composable
fun Modifier.mainActionPlace(): Modifier {
    val lift by animateDpAsState(LocalSnackbarLift.current, MaterialTheme.motionScheme.defaultSpatialSpec())
    return navigationBarsPadding().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + lift.coerceAtLeast(0.dp))
}

/**
 * A screen's main action as a pill centered at the bottom with its icon and its words (the owner, 1 Dec 2026; decisions-m3 item 9), copied from Dialer: M3's extended FAB in its full shape, always expanded, on primaryContainer. The caller aligns it (`Alignment.BottomCenter` with [mainActionPlace]).
 */
@Composable
fun MainActionButton(@DrawableRes icon: Int, text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        icon = { Icon(painterResource(icon), contentDescription = null) },
        text = { Text(text) },
        shape = CircleShape,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        modifier = modifier,
    )
}
