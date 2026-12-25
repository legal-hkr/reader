package sh.hnet.reader.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** Where a screen's main action stands (Dialer's): centered at the bottom, over the system's navigation bar, 16 dp from the edges. */
fun Modifier.mainActionPlace(): Modifier = navigationBarsPadding().padding(16.dp)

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
