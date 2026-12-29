@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import sh.hnet.reader.R
import sh.hnet.reader.ui.components.MenuItem
import sh.hnet.reader.ui.components.TooltipIconButton

/** The items of More (SPEC §6.11). [onPrint]: null when the document can't be printed. */
class MoreActions(val onSaveCopy: () -> Unit, val onShare: () -> Unit, val onOpenElsewhere: () -> Unit, val onPrint: (() -> Unit)?, val onDetails: () -> Unit, val onSettings: () -> Unit)

/** The document's tools at the bottom of the reading screen (SPEC §5.2): only those that already work. [onContents]: null for a document of one page; [onAnnotate]: null on a phone whose system doesn't draw annotations; [onView] opens the choice of how pages look. */
@Composable
fun ReadingToolbar(actions: MoreActions, onSearch: (() -> Unit)?, onContents: (() -> Unit)?, onAnnotate: (() -> Unit)?, onView: () -> Unit, modifier: Modifier = Modifier) {
    var more by remember { mutableStateOf(false) }
    HorizontalFloatingToolbar(
        expanded = true,
        // As the top bar: one step above the siblings', here it lies on paper
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier,
    ) {
        if (onSearch != null) TooltipIconButton(R.drawable.ic_search, stringResource(R.string.tooltip_search), onSearch)
        if (onContents != null) TooltipIconButton(R.drawable.ic_toc, stringResource(R.string.tooltip_contents), onContents)
        if (onAnnotate != null) TooltipIconButton(R.drawable.ic_draw, stringResource(R.string.tooltip_annotations), onAnnotate)
        TooltipIconButton(R.drawable.ic_tune, stringResource(R.string.title_view), onView)
        Box {
            TooltipIconButton(R.drawable.ic_more_vert, stringResource(R.string.tooltip_more), { more = true })
            MoreMenu(more, actions, onDismiss = { more = false })
        }
    }
}

@Composable
private fun MoreMenu(expanded: Boolean, actions: MoreActions, onDismiss: () -> Unit) {
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 3)) {
            val count = if (actions.onPrint == null) 3 else 4
            MenuItem(stringResource(R.string.menu_save_copy), R.drawable.ic_save, 0, count) { onDismiss(); actions.onSaveCopy() }
            MenuItem(stringResource(R.string.menu_share), R.drawable.ic_share, 1, count) { onDismiss(); actions.onShare() }
            if (actions.onPrint != null) MenuItem(stringResource(R.string.menu_print), R.drawable.ic_print, 2, count) { onDismiss(); actions.onPrint() }
            MenuItem(stringResource(R.string.menu_open_elsewhere), R.drawable.ic_open_in_new, count - 1, count) { onDismiss(); actions.onOpenElsewhere() }
        }
        Spacer(Modifier.height(MenuDefaults.GroupSpacing))
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(1, 3)) {
            MenuItem(stringResource(R.string.menu_details), R.drawable.ic_info, 0, 1) { onDismiss(); actions.onDetails() }
        }
        Spacer(Modifier.height(MenuDefaults.GroupSpacing))
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(2, 3)) {
            MenuItem(stringResource(R.string.title_settings), R.drawable.ic_settings, 0, 1) { onDismiss(); actions.onSettings() }
        }
    }
}
