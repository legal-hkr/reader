@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import kotlin.math.min
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.ContentsEntry
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.ui.components.EmptyState
import sh.hnet.reader.ui.components.ErrorDetails
import sh.hnet.reader.ui.components.GridFastScroller
import sh.hnet.reader.ui.components.SETTINGS_ROW_GAP
import sh.hnet.reader.ui.components.SwipeToRemove
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.groupShapes
import sh.hnet.reader.ui.components.reportFailure
import sh.hnet.reader.ui.components.settingsRowColors

/** The parts of the sheet. */
enum class ContentsPart(val title: Int) {
    CONTENTS(R.string.label_contents),
    PAGES(R.string.label_pages),
    BOOKMARKS(R.string.label_bookmarks),
}

/** The least of the document that stays in sight over the sheet. */
internal val OVER_SHEET = 56.dp
internal val OVER_SHEET_LANDSCAPE = 24.dp

/**
 * The ways to a place in the document (SPEC §6.10): its table of contents, its pages and those with a bookmark, chosen at the sheet's bottom edge, where the toolbar was. Opened with the contents when the document has them, later with the part used last.
 *
 * @param pages The colors the document's pages are shown in
 * @param bookmarks The pages with a bookmark; null with the history off, when there are none and their part is left out
 * @param onJump A place was chosen; the sheet is on its way out
 * @param onBookmark Puts a bookmark on a page or takes it off; returns what went wrong, if anything did, and [onShow] shows it
 * @param onBeside The pages are wanted beside the page, the sheet is on its way out too; null where there is no room for them
 */
@Composable
fun ContentsSheet(document: DocumentState, pages: PageColors, bookmarks: Set<Int>?, onJump: (Spot) -> Unit, onBookmark: suspend (Int, Boolean) -> String?, onShow: (ErrorDetails) -> Unit, onBeside: (() -> Unit)?, onDismiss: () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sheet = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val choices = if (bookmarks == null) ContentsPart.entries - ContentsPart.BOOKMARKS else ContentsPart.entries
    val part = document.part?.takeIf { it in choices } ?: if (document.contents?.isEmpty == true) ContentsPart.PAGES else ContentsPart.CONTENTS
    // Once: the rows can still be tapped while the sheet goes down
    var chosen by remember { mutableStateOf(false) }
    fun choose(action: () -> Unit) {
        if (chosen) return
        chosen = true
        action()
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
    }
    val jump: (Spot) -> Unit = { choose { onJump(it) } }
    // Its own: the screen's messages lie under the sheet
    val snackbars = remember { SnackbarHostState() }
    val removed = stringResource(R.string.msg_bookmark_removed)
    val undo = stringResource(R.string.button_undo)
    val notChanged = stringResource(R.string.error_bookmark)
    val show = stringResource(R.string.button_show)
    /** Whether it could be done; if not, that is told here. */
    suspend fun mark(page: Int, on: Boolean): Boolean {
        val problem = onBookmark(page, on) ?: return true
        scope.reportFailure(snackbars, notChanged, problem, show, onShow)
        return false
    }
    fun remove(page: Int) {
        scope.launch {
            if (!mark(page, false)) return@launch
            snackbars.currentSnackbarData?.dismiss()
            if (snackbars.showSnackbar(removed, actionLabel = undo, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) mark(page, true)
        }
    }
    val statusBar = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets.navigationBars.only(WindowInsetsSides.Bottom) },
        modifier = Modifier.padding(top = max(if (landscape) OVER_SHEET_LANDSCAPE else OVER_SHEET, statusBar + 8.dp)),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 24.dp, end = if (landscape) 16.dp else 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(part.title), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
                if (part == ContentsPart.PAGES && onBeside != null) TooltipIconButton(R.drawable.ic_left_panel_open, stringResource(R.string.tooltip_pages_beside), { choose(onBeside) })
                // On its side the phone has no height to spare (SPEC §6.5)
                if (landscape) Parts(choices, part) { document.part = it }
            }
            val fadeIn = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())
            val fadeOut = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
            // Each part comes back scrolled and unfolded as it was left
            val parts = rememberSaveableStateHolder()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(part, Modifier.fillMaxSize(), transitionSpec = { fadeIn togetherWith fadeOut }, label = "part") { shown ->
                    parts.SaveableStateProvider(shown) {
                        when (shown) {
                            ContentsPart.CONTENTS -> {
                                val contents = document.contents
                                when {
                                    contents == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
                                    contents.isEmpty -> EmptyState(R.drawable.ic_toc, stringResource(R.string.msg_no_contents))
                                    else -> ContentsList(contents, remember(contents) { document.currentEntry }, jump)
                                }
                            }
                            ContentsPart.PAGES -> PagesGrid(document, pages, bookmarks.orEmpty(), jump)
                            ContentsPart.BOOKMARKS -> if (bookmarks.isNullOrEmpty()) EmptyState(R.drawable.ic_bookmark_outlined, stringResource(R.string.msg_no_bookmarks)) else BookmarksList(document, pages, bookmarks.toList(), jump, ::remove)
                        }
                    }
                }
                SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter)) { data -> Snackbar(data, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.padding(horizontal = 12.dp)) }
            }
            if (!landscape) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.Center) { Parts(choices, part, even = LocalDensity.current.fontScale > LARGE_FONT) { document.part = it } }
        }
    }
}

/** Up to this font scale the three toggles fit beside each other (SPEC §10). */
private const val LARGE_FONT = 1.3f

/** The choice of one of the [parts], as connected toggles; [even]: sharing the width equally, for when their texts are too long for it. */
@Composable
private fun Parts(parts: List<ContentsPart>, chosen: ContentsPart, even: Boolean = false, onChoose: (ContentsPart) -> Unit) {
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        parts.forEachIndexed { index, part ->
            ToggleButton(
                checked = part == chosen,
                onCheckedChange = { if (it) onChoose(part) },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    parts.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                modifier = (if (even) Modifier.weight(1f) else Modifier).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
            ) {
                Text(stringResource(part.title), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// The table of contents

/** The deepest step of the entries to the end. */
private const val MOST_STEPS = 4

/** The entries, with only the way to the [current] one unfolded, and that one a third of the way down. */
@Composable
private fun ContentsList(contents: Contents, current: Int?, onJump: (Spot) -> Unit) {
    var open by rememberSaveable(contents, stateSaver = listSaver<Set<Int>, Int>(save = { it.toList() }, restore = { it.toSet() })) { mutableStateOf(contents.openAtFirst(current)) }
    val shown = remember(contents, open) { contents.shown(open) }
    val height = LocalWindowInfo.current.containerSize.height
    val list = rememberLazyListState(shown.indexOf(current).coerceAtLeast(0), if (current == null) 0 else -height / 4)
    val motion = MaterialTheme.motionScheme
    LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.fillMaxSize()) {
        items(shown, key = { it }) { index ->
            val entry = contents.entries[index]
            val unfolded = index in open
            val toggle = { open = if (unfolded) open - index else open + index }
            ContentsRow(
                entry,
                current = index == current,
                unfolded = unfolded.takeIf { contents.hasMore(index) },
                onClick = { if (entry.target != null) onJump(entry.target) else if (contents.hasMore(index)) toggle() },
                onToggle = toggle,
                modifier = Modifier.animateItem(motion.fastEffectsSpec(), motion.fastSpatialSpec(), motion.fastEffectsSpec()),
            )
        }
    }
}

/** [unfolded]: null for an entry with nothing under it. */
@Composable
private fun ContentsRow(entry: ContentsEntry, current: Boolean, unfolded: Boolean?, onClick: () -> Unit, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .then(if (current) Modifier.background(colors.secondaryContainer) else Modifier)
            .clickable(enabled = entry.target != null || unfolded != null, onClick = onClick)
            .semantics { selected = current }
            .heightIn(min = 52.dp)
            .padding(start = 16.dp + 20.dp * min(entry.level, MOST_STEPS), end = if (unfolded == null) 16.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = if (current) colors.onSecondaryContainer else colors.onSurface
        Text(entry.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (current) FontWeight.Medium else null, color = content, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        entry.target?.let { Text((it.page + 1).toString(), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = if (current) content else colors.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp)) }
        if (unfolded != null) TooltipIconButton(if (unfolded) R.drawable.ic_keyboard_arrow_up else R.drawable.ic_keyboard_arrow_down, stringResource(if (unfolded) R.string.content_description_collapse else R.string.content_description_expand), onToggle)
    }
}

// The pages

private val CELL = 96.dp
private val CELL_GAP = 8.dp
private val GRID_SIDE = 16.dp

/** The document's pages as small pictures (SPEC §6.10.2), opened with the current one in the second row. */
@Composable
private fun PagesGrid(document: DocumentState, colors: PageColors, bookmarks: Set<Int>, onJump: (Spot) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxWidth - GRID_SIDE * 2
        val columns = ((room + CELL_GAP) / (CELL + CELL_GAP)).toInt().coerceAtLeast(1)
        val cell = with(LocalDensity.current) { ((room - CELL_GAP * (columns - 1)) / columns).roundToPx() }
        val current = remember(document) { document.currentPage }
        val grid = rememberLazyGridState((current - columns).coerceAtLeast(0))
        val width = shownThumbnails(document, grid, cell, columns)

        LazyVerticalGrid(
            GridCells.Fixed(columns),
            state = grid,
            contentPadding = PaddingValues(start = GRID_SIDE, end = GRID_SIDE, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(CELL_GAP),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(document.pageCount) { page -> PageCell(document, colors, page, width, current = page == current, bookmarked = page in bookmarks) { onJump(Spot(page)) } }
        }
        val pages = document.pageCount
        val label = stringResource(R.string.label_number_of)
        GridFastScroller(grid, pages, { label.format(it + 1, pages) }, Modifier.align(Alignment.TopEnd))
    }
}

// The bookmarks

/** The [bookmarked] pages in their order (SPEC §6.10.3), named by the section they are in; in a document without contents by their number alone (LOGIKA §5h, K3). */
@Composable
private fun BookmarksList(document: DocumentState, colors: PageColors, bookmarked: List<Int>, onJump: (Spot) -> Unit, onRemove: (Int) -> Unit) {
    val list = rememberLazyListState()
    val width = shownThumbnails(document, list, with(LocalDensity.current) { ROW_PAGE_WIDTH.roundToPx() }, ahead = 0) { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int } }
    val label = stringResource(R.string.content_description_bookmark_remove)
    LazyColumn(state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), modifier = Modifier.fillMaxSize()) {
        itemsIndexed(bookmarked, key = { _, page -> page }) { index, page ->
            val shapes = groupShapes(index, bookmarked.size)
            val section = remember(document.contents, page) { document.sectionOf(page) }
            val number = stringResource(R.string.label_page, page + 1)
            SwipeToRemove(shapes.shape, label, onRemove = { onRemove(page) }, Modifier.animateItem().padding(bottom = if (index < bookmarked.lastIndex) SETTINGS_ROW_GAP else 0.dp)) {
                SegmentedListItem(
                    onClick = { onJump(Spot(page)) },
                    shapes = shapes,
                    colors = settingsRowColors(MaterialTheme.colorScheme.surfaceContainerHigh),
                    leadingContent = { RowPage(document, colors, page, width) },
                    supportingContent = section?.let { { Text(number, maxLines = 1) } },
                ) { Text(section ?: number, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
