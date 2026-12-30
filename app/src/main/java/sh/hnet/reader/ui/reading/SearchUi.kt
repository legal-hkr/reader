@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import android.content.res.Configuration
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.text.Extract
import sh.hnet.reader.ui.components.GridFastScroller
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.groupShapes
import sh.hnet.reader.ui.components.settingsRowColors

/** The family's search field in place of the top bar and as high as it (SPEC §6.9): Back closes the search, the cross empties the field. */
@Composable
fun SearchTopBar(search: DocumentSearch, insets: WindowInsets) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(search) {
        if (search.wantsKeyboard) {
            search.wantsKeyboard = false
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val container = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(Modifier.windowInsetsPadding(insets).fillMaxWidth().height(TopAppBarDefaults.TopAppBarExpandedHeight).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            SearchBarDefaults.InputField(
                textFieldState = search.input,
                searchBarState = rememberSearchBarState(),
                onSearch = { keyboard?.hide() },
                placeholder = { Text(stringResource(R.string.hint_search_document), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { TooltipIconButton(R.drawable.ic_arrow_back, stringResource(R.string.content_description_close_search), search::close) },
                trailingIcon = if (search.input.text.isNotEmpty()) {
                    {
                        TooltipIconButton(R.drawable.ic_close, stringResource(R.string.content_description_clear_search), {
                            search.input.clearText()
                            focus.requestFocus()
                            keyboard?.show()
                        })
                    }
                } else null,
                colors = SearchBarDefaults.inputFieldColors(focusedContainerColor = container, unfocusedContainerColor = container, disabledContainerColor = container),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
    }
}

/** The count's place: as wide with "1 of 9" as with "118 of 1204", so that the buttons don't move under the finger. */
private val COUNT_WIDTH = 104.dp

/** The way through the matches, where the document's tools were (SPEC §6.9). */
@Composable
fun SearchToolbar(search: DocumentSearch, onStep: (Int) -> Unit, onList: () -> Unit, modifier: Modifier = Modifier) {
    val found = search.count > 0
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier,
    ) {
        StepButton(R.drawable.ic_keyboard_arrow_up, stringResource(R.string.tooltip_previous_match), found && search.canGoBack, search) { onStep(-1) }
        // The toolbar's own row begins at the top
        Row(Modifier.align(Alignment.CenterVertically).widthIn(min = COUNT_WIDTH), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            if (search.isRunning) LoadingIndicator(Modifier.size(20.dp))
            val place = search.place
            val text = when {
                // Until the pages before are searched only how many there are
                place != null -> if (search.isPlaced) stringResource(R.string.label_number_of, place + 1, search.count) else search.count.toString()
                search.query != null && !search.isRunning -> stringResource(R.string.msg_no_matches)
                else -> null
            }
            if (text != null) Text(text, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1)
        }
        StepButton(R.drawable.ic_keyboard_arrow_down, stringResource(R.string.tooltip_next_match), found, search) { onStep(1) }
        TooltipIconButton(R.drawable.ic_format_list_bulleted, stringResource(R.string.tooltip_results), onList, enabled = found && !search.isTyping)
    }
}

/** Goes on as long as it is held, each time once the page has come to the match before; so it has no tooltip. */
@Composable
private fun StepButton(icon: Int, label: String, enabled: Boolean, search: DocumentSearch, onStep: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    val hold = LocalViewConfiguration.current.longPressTimeoutMillis
    var repeated by remember { mutableStateOf(false) }
    LaunchedEffect(pressed, search) {
        if (!pressed) return@LaunchedEffect
        repeated = false
        delay(hold)
        repeated = true
        while (true) {
            step()
            delay(REPEAT_MILLIS)
            snapshotFlow { search.isGoing }.first { !it }
        }
    }
    FilledTonalIconButton(onClick = { if (repeated) repeated = false else onStep() }, shapes = IconButtonDefaults.shapes(), enabled = enabled, interactionSource = touches) {
        Icon(painterResource(icon), contentDescription = label)
    }
}

/** Slow enough for the number to be read and the page to follow. */
private const val REPEAT_MILLIS = 250L

/** In place of the toolbar when no page has text: not the same as nothing found (SPEC §6.9, board 10d). */
@Composable
fun ScanCard(modifier: Modifier = Modifier) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp, modifier = modifier) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(painterResource(R.drawable.ic_image), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.msg_scan_no_search), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

// The list of results

/** So many matches before the current one are seen when the list opens. */
private const val ROWS_BEFORE = 1

/** So many rows may come in over the list for the grid still to find the one it stood at. */
private const val KEYS_REACH = 100

/** All the matches with the words around them (SPEC §6.9, board 10c), opened at the current one. A row is read only once it is seen: a document may have thousands. */
@Composable
fun ResultsSheet(search: DocumentSearch, onDismiss: () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sheet = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    // Once: the rows can still be tapped while the sheet goes down
    var chosen by remember { mutableStateOf(false) }
    val statusBar = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentWindowInsets = { WindowInsets.navigationBars.only(WindowInsetsSides.Bottom) },
        modifier = Modifier.padding(top = max(if (landscape) OVER_SHEET_LANDSCAPE else OVER_SHEET, statusBar + 8.dp)),
    ) {
        Column {
            Text(stringResource(R.string.title_results, search.count), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp).semantics { heading() })
            val list = rememberLazyGridState(((search.place ?: 0) - ROWS_BEFORE).coerceAtLeast(0))
            // Those found meanwhile in the pages before come in over the rows, which stay where they are: by their keys, but the grid looks for a key only nearby, and moving it ourselves stops a finger's scrolling
            var above by remember { mutableIntStateOf(search.before) }
            val before = search.before
            SideEffect {
                if (before - above > KEYS_REACH) list.requestScrollToItem(list.firstVisibleItemIndex + before - above, list.firstVisibleItemScrollOffset)
                above = before
            }
            Box {
                LazyVerticalGrid(GridCells.Fixed(1), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(search.count, key = { search[it].run { page.toLong() shl 32 or start.toLong() } }) { place ->
                        val number = search.numberAt(place)
                        ResultRow(search, place) {
                            if (!chosen) {
                                chosen = true
                                search.go(number)
                                scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
                            }
                        }
                    }
                }
                Box(Modifier.matchParentSize()) {
                    GridFastScroller(list, search.count, { stringOfPage(search, it) }, Modifier.align(Alignment.TopEnd))
                }
            }
        }
    }
}

private fun stringOfPage(search: DocumentSearch, place: Int): String = (search[place].page + 1).toString()

@Composable
private fun ResultRow(search: DocumentSearch, place: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val match = search[place]
    val extract by produceState(search.extractRead(match), search, match) { value = value ?: search.extract(match) }
    val isCurrent = place == search.place
    SegmentedListItem(
        onClick = onClick,
        shapes = groupShapes(place, search.count),
        colors = settingsRowColors(if (isCurrent) colors.secondaryContainer else colors.surfaceContainerHigh),
        trailingContent = { Text((match.page + 1).toString(), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")) },
        modifier = Modifier.semantics { selected = isCurrent },
    ) { ExtractText(extract) }
}

/** Always two lines high, so that nothing moves when the words come. */
@Composable
private fun ExtractText(extract: Extract?) {
    val color = MaterialTheme.colorScheme.primaryContainer
    val style = SpanStyle(color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Medium)
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        buildAnnotatedString {
            if (extract == null) return@buildAnnotatedString
            append(extract.text)
            addStyle(style, extract.start, extract.end)
        },
        style = MaterialTheme.typography.bodyMedium,
        minLines = 2,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { laid = it },
        modifier = Modifier.drawBehind { if (extract != null) laid?.let { drawMatch(it, extract, color) } },
    )
}

/** The mark under a match in the list, rounded as those on the page are. */
private fun DrawScope.drawMatch(laid: TextLayoutResult, extract: Extract, color: Color) {
    val end = extract.end
    // The layout of the row's last words while the new ones aren't laid out yet
    if (laid.layoutInput.text.length != extract.text.length || extract.start >= end) return
    for (line in laid.getLineForOffset(extract.start)..minOf(laid.getLineForOffset(end - 1), laid.lineCount - 1)) {
        val from = maxOf(extract.start, laid.getLineStart(line))
        val to = minOf(end, laid.getLineEnd(line, visibleEnd = true))
        if (from >= to) continue
        val one = laid.getBoundingBox(from)
        val other = laid.getBoundingBox(to - 1)
        val left = minOf(one.left, other.left) - MATCH_ROOM.toPx()
        val right = maxOf(one.right, other.right) + MATCH_ROOM.toPx()
        val height = one.bottom - one.top
        drawRoundRect(color, Offset(left, one.top), Size(right - left, height), CornerRadius(MARK_ROUND * height))
    }
}

private val MATCH_ROOM = 1.dp
