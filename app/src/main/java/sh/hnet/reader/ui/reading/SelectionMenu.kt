package sh.hnet.reader.ui.reading

import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.R

/** What can be done with the selected text; [onHighlight]: null where annotations can't be made; [onOther] with one of the actions other apps offer. */
class SelectionActions(val onCopy: () -> Unit, val onHighlight: (() -> Unit)?, val onShare: () -> Unit, val onSearch: () -> Unit, val onOther: (TextAction) -> Unit)

/**
 * The system's own floating menu at the selected text (the owner, 26 Dec 2026, over the SPEC's toolbar at the bottom). The system finds the place for it over or under the text, hides it while the page moves and when the text isn't on the screen. Laid out where the page view is.
 *
 * @param shown Not while a finger changes what is selected
 */
@Composable
fun SelectionMenu(selection: TextSelection, shown: Boolean, actions: SelectionActions) {
    val view = LocalView.current
    val context = LocalContext.current
    val handle = with(LocalDensity.current) { HANDLE.toPx() }
    val now by rememberUpdatedState(actions)
    val menu = remember(selection, context, handle) { SelectionMenuState(selection, context, handle) { now } }
    val selects by remember(selection) { derivedStateOf { selection.current != null } }
    // Asked while the finger is still down, so that they are there with the menu
    LaunchedEffect(menu, selects) { if (selects) menu.others = withContext(Dispatchers.IO) { context.textActions() } }
    LaunchedEffect(menu, view, shown) {
        if (!shown) return@LaunchedEffect
        val mode = view.startActionMode(menu, ActionMode.TYPE_FLOATING) ?: return@LaunchedEffect
        menu.open = mode
        try {
            launch { snapshotFlow { menu.others to selection.isWholePage }.collect { mode.invalidate() } }
            snapshotFlow { menu.area() }.collect { mode.invalidateContentRect() }
        } finally {
            menu.open = null
            mode.finish()
        }
    }
    Box(Modifier.fillMaxSize().onPlaced { menu.place = it })
}

private class SelectionMenuState(private val selection: TextSelection, private val context: Context, private val handle: Float, private val actions: () -> SelectionActions) : ActionMode.Callback2() {
    var others by mutableStateOf<List<TextAction>>(emptyList())
    var place: LayoutCoordinates? by mutableStateOf(null)
    var open: ActionMode? = null

    /** The selected text with its handles, in the window's view. */
    fun area(): Rect? {
        val area = selection.area(handle) ?: return null
        val place = place?.takeIf { it.isAttached } ?: return null
        return area.translate(place.localToRoot(Offset.Zero))
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        fill(menu)
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
        fill(menu)
        return true
    }

    private fun fill(menu: Menu) {
        menu.clear()
        fun add(id: Int, title: String) = menu.add(Menu.NONE, id, menu.size, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        add(android.R.id.copy, context.getString(R.string.button_copy))
        if (actions().onHighlight != null) add(HIGHLIGHT, context.getString(R.string.menu_highlight))
        add(android.R.id.shareText, context.getString(R.string.menu_share))
        add(SEARCH, context.getString(R.string.menu_search_document))
        if (!selection.isWholePage) add(android.R.id.selectAll, context.getString(R.string.menu_select_page))
        others.forEachIndexed { at, action -> add(FIRST_OTHER + at, action.label) }
    }

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.copy -> actions().onCopy()
            android.R.id.shareText -> actions().onShare()
            HIGHLIGHT -> actions().onHighlight?.invoke()
            SEARCH -> actions().onSearch()
            android.R.id.selectAll -> selection.selectPage()
            else -> actions().onOther(others.getOrNull(item.itemId - FIRST_OTHER) ?: return false)
        }
        return true
    }

    /** Ended by the system and not by us: what is selected goes with it, as in the system's text fields. */
    override fun onDestroyActionMode(mode: ActionMode) {
        if (open === mode) selection.clear()
    }

    override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
        val area = area() ?: return super.onGetContentRect(mode, view, outRect)
        area.toAndroidRectF().roundOut(outRect)
    }

    private companion object {
        const val SEARCH = 1
        const val HIGHLIGHT = 2
        const val FIRST_OTHER = 3
    }
}
