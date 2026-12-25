@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.pages.Contents
import sh.hnet.reader.pages.ContentsEntry
import sh.hnet.reader.pages.RenderPlan
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.pages.Thumbnails
import sh.hnet.reader.ui.components.EmptyState
import sh.hnet.reader.ui.components.GridFastScroller
import sh.hnet.reader.ui.components.TooltipIconButton

/** The parts of the sheet; bookmarks come in a later stage. */
enum class ContentsPart(val title: Int) {
    CONTENTS(R.string.label_contents),
    PAGES(R.string.label_pages),
}

/** The least of the document that stays in sight over the sheet. */
private val OVER_SHEET = 56.dp
private val OVER_SHEET_LANDSCAPE = 24.dp

/**
 * The ways to a place in the document (SPEC §6.10): its table of contents and its pages, chosen at the sheet's bottom edge, where the toolbar was. Opened with the contents when the document has them, later with the part used last.
 *
 * @param pages The colors the document's pages are shown in
 * @param onJump A place was chosen; the sheet is on its way out
 */
@Composable
fun ContentsSheet(document: DocumentState, pages: PageColors, onJump: (Spot) -> Unit, onDismiss: () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sheet = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val part = document.part ?: if (document.contents?.isEmpty == true) ContentsPart.PAGES else ContentsPart.CONTENTS
    // Once: the rows can still be tapped while the sheet goes down
    var chosen by remember { mutableStateOf(false) }
    val jump: (Spot) -> Unit = {
        if (!chosen) {
            chosen = true
            onJump(it)
            scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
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
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 24.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(part.title), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
                // On its side the phone has no height to spare (SPEC §6.5)
                if (landscape) Parts(part) { document.part = it }
            }
            val fadeIn = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())
            val fadeOut = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
            // Each part comes back scrolled and unfolded as it was left
            val parts = rememberSaveableStateHolder()
            AnimatedContent(part, Modifier.weight(1f).fillMaxWidth(), transitionSpec = { fadeIn togetherWith fadeOut }, label = "part") { shown ->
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
                        ContentsPart.PAGES -> PagesGrid(document, pages, jump)
                    }
                }
            }
            if (!landscape) Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { Parts(part) { document.part = it } }
        }
    }
}

/** The choice of the part, as connected toggles. */
@Composable
private fun Parts(chosen: ContentsPart, onChoose: (ContentsPart) -> Unit) {
    val parts = ContentsPart.entries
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
                modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton },
            ) {
                Text(stringResource(part.title), maxLines = 1)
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
private val PAGE_CORNER = RoundedCornerShape(6.dp)

/** A page higher than this many of its widths (a till receipt) is shown narrower: else it would take several screens. */
private const val HIGHEST_PAGE = 2.0

/** The document's pages as small pictures (SPEC §6.10.2), opened with the current one in the second row. */
@Composable
private fun PagesGrid(document: DocumentState, colors: PageColors, onJump: (Spot) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxWidth - GRID_SIDE * 2
        val columns = ((room + CELL_GAP) / (CELL + CELL_GAP)).toInt().coerceAtLeast(1)
        val cell = with(LocalDensity.current) { ((room - CELL_GAP * (columns - 1)) / columns).roundToPx() }
        val current = remember(document) { document.currentPage }
        val grid = rememberLazyGridState((current - columns).coerceAtLeast(0))
        // The soft pages of the page view, when they are about as large: one picture for both
        val soft = document.viewport?.let { RenderPlan.softWidth(it.frame) } ?: 0
        val width = if (soft in cell..cell * 3 / 2) soft else cell

        LaunchedEffect(document, grid, width, columns) {
            snapshotFlow { grid.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { it.first().index..it.last().index } }.filterNotNull().collect {
                document.showThumbnails(Thumbnails(it, width, ahead = 2 * columns))
            }
        }
        DisposableEffect(document) { onDispose { document.showThumbnails(null) } }

        LazyVerticalGrid(
            GridCells.Fixed(columns),
            state = grid,
            contentPadding = PaddingValues(start = GRID_SIDE, end = GRID_SIDE, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(CELL_GAP),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(document.pageCount) { page -> PageCell(document, colors, page, width, current = page == current) { onJump(Spot(page)) } }
        }
        val pages = document.pageCount
        val label = stringResource(R.string.label_number_of)
        GridFastScroller(grid, pages, { label.format(it + 1, pages) }, Modifier.align(Alignment.TopEnd))
    }
}

/** A page and its number; blank paper until it is drawn. */
@Composable
private fun PageCell(document: DocumentState, pages: PageColors, page: Int, width: Int, current: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ratio by remember(document, page) { derivedStateOf { document.ratio(page) } }
    val picture by remember(document, page, width) {
        derivedStateOf {
            document.drawn
            document.thumbnail(page, width)?.image
        }
    }
    val alpha by animateFloatAsState(if (picture == null) 0f else 1f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "page")
    val failed = picture == null && (page in document.failures || page in document.thumbnailFailures)
    Column(Modifier.clip(PAGE_CORNER).clickable(onClickLabel = stringResource(R.string.title_go_to_page), role = Role.Button, onClick = onClick).semantics { selected = current }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .fillMaxWidth(min(1.0, HIGHEST_PAGE / ratio).toFloat())
                .aspectRatio((1 / ratio).toFloat())
                .clip(PAGE_CORNER)
                .drawBehind {
                    if (failed) return@drawBehind drawRect(colors.surfaceContainer)
                    val whole = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    drawPaper(pages, document.look(page), IntOffset.Zero, whole) { print -> picture?.let { with(print) { draw(it, IntOffset.Zero, whole, alpha) } } }
                }
                .border(if (current) 3.dp else 1.dp, if (current) colors.primary else colors.outlineVariant, PAGE_CORNER),
            contentAlignment = Alignment.Center,
        ) {
            if (failed) Icon(painterResource(R.drawable.ic_broken_image), contentDescription = null, tint = colors.onSurfaceVariant)
        }
        Text(
            (page + 1).toString(),
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = if (current) colors.onPrimary else colors.onSurface,
            modifier = Modifier.then(if (current) Modifier.background(colors.primary, CircleShape) else Modifier).padding(horizontal = 10.dp, vertical = 2.dp),
        )
    }
}
