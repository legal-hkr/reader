@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.start

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.data.DocumentRecord
import sh.hnet.reader.document.DocumentFormat
import sh.hnet.reader.ui.components.DestructiveButton
import sh.hnet.reader.ui.components.DialogConfirmButton
import sh.hnet.reader.ui.components.DialogDismissButton
import sh.hnet.reader.ui.components.EmptyState
import sh.hnet.reader.ui.components.MAIN_ACTION_CLEARANCE
import sh.hnet.reader.ui.components.MainActionButton
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.components.SETTINGS_ROW_GAP
import sh.hnet.reader.ui.components.SettingsGroupHeader
import sh.hnet.reader.ui.components.SwipeToRemove
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.boldNamesResource
import sh.hnet.reader.ui.components.groupShapes
import sh.hnet.reader.ui.components.mainActionPlace
import sh.hnet.reader.ui.reading.ReadingViewModel
import sh.hnet.reader.ui.reading.rememberPageColors

/** A tap waits no longer than this to learn that a file is gone; one marked as gone is given the full time. */
private const val TAP_WAIT_MILLIS = 300L

/** What the start screen calls a document: its file's name without the extension (SPEC §6.1.1). */
internal val DocumentRecord.title: String get() = ReadingViewModel.withoutExtension(name.orEmpty())

/** The start screen (SPEC §6.1): going on with the last document, the ones opened before it, and the way to another file. */
@Composable
fun StartScreen(messages: Messages, onOpenSettings: () -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    val live by app.entries.collectAsStateWithLifecycle()
    // The document just opened goes to the top of the list only after its page has covered the screen
    val leaving = LocalNavAnimatedContentScope.current.transition.targetState == EnterExitState.PostExit
    var still by remember { mutableStateOf(live) }
    SideEffect { if (!leaving) still = live }
    val entries = if (leaving) still else live
    val history by app.historyOn.collectAsStateWithLifecycle()
    val dark by app.darkPages.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onOpen(it) }
    val scope = rememberCoroutineScope()

    // Files are looked at again, and days are named anew, every time the screen comes back
    var visits by remember { mutableIntStateOf(0) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleStartEffect(Unit) {
        visits++
        today = LocalDate.now()
        onStopOrDispose {}
    }

    var clearing by rememberSaveable { mutableStateOf(false) }
    var gone by rememberSaveable { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf<Job?>(null) }

    fun remove(entry: DocumentRecord) = messages.removeWithUndo(app, entry.fingerprint)

    fun open(entry: DocumentRecord, seemsGone: Boolean) {
        val address = entry.address?.toUri() ?: return
        if (opening?.isActive == true) return
        opening = scope.launch {
            when {
                app.files.isGone(address, if (seemsGone) FULL_WAIT_MILLIS else TAP_WAIT_MILLIS) -> gone = entry.fingerprint
                !context.bringForward(address) -> onOpen(address)
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.app_name), modifier = Modifier.semantics { heading() }) },
                actions = { TooltipIconButton(R.drawable.ic_settings, stringResource(R.string.title_settings), onOpenSettings) },
                scrollBehavior = scrollBehavior,
            )
            val list = entries
            val allDark = dark
            when {
                // Read in a moment: no state is shown that may be wrong
                list == null || history == null || allDark == null -> Unit
                history == false -> EmptyState(R.drawable.ic_history_toggle_off, stringResource(R.string.msg_history_off))
                // The app's mark is drawn on the launcher icon's canvas, hence the larger size
                list.isEmpty() -> EmptyState(R.drawable.ic_launcher_monochrome, stringResource(R.string.msg_empty_history), iconSize = 108.dp)
                else -> Documents(list, allDark, today, visits, ::open, ::remove, onClear = { clearing = true })
            }
        }
        MainActionButton(R.drawable.ic_folder_open, stringResource(R.string.button_open_file), onClick = { picker.launch(DocumentFormat.TYPES) }, Modifier.align(Alignment.BottomCenter).mainActionPlace())
    }

    if (clearing) ClearHistoryDialog(app, messages, entries.orEmpty().size) { clearing = false }
    entries?.firstOrNull { it.fingerprint == gone }?.let { entry ->
        FileGoneDialog(
            entry.title,
            onRemove = {
                gone = null
                remove(entry)
            },
            // The same document takes this entry over by itself, wherever it is now (LOGIKA §5a, H1)
            onLocate = {
                gone = null
                picker.launch(DocumentFormat.TYPES)
            },
            onDismiss = { gone = null },
        )
    }
}

private const val FULL_WAIT_MILLIS = 2_000L

@Composable
private fun Documents(entries: List<DocumentRecord>, dark: Boolean, today: LocalDate, visits: Int, onOpen: (DocumentRecord, Boolean) -> Unit, onRemove: (DocumentRecord) -> Unit, onClear: () -> Unit) {
    val removeLabel = stringResource(R.string.label_remove_from_history)
    val systemBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val earlier = entries.drop(1)
    val darkPages = rememberPageColors(true)
    val lightPages = rememberPageColors(false)
    // Each document looks as its pages do (SPEC §6.4)
    fun pagesOf(entry: DocumentRecord) = if (entry.dark ?: dark) darkPages else lightPages
    val state = rememberLazyListState()
    // The list stays by the row it began with, which would leave a new card above the screen
    var first by rememberSaveable { mutableStateOf(entries.first().fingerprint) }
    SideEffect {
        if (first != entries.first().fingerprint) {
            first = entries.first().fingerprint
            if (state.firstVisibleItemIndex == 0) state.requestScrollToItem(0)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            // Not wider on a tablet (SPEC §10)
            Modifier.widthIn(max = 600.dp).fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = MAIN_ACTION_CLEARANCE + systemBar),
        ) {
            val last = entries.first()
            item(key = last.fingerprint, contentType = "card") {
                WindowCard(last, pagesOf(last), today, visits, onOpen = { onOpen(last, it) }, onRemove = { onRemove(last) }, Modifier.animateItem())
            }
            if (earlier.isNotEmpty()) item(key = "earlier", contentType = "header") {
                Box(Modifier.animateItem().padding(top = 20.dp)) { SettingsGroupHeader(stringResource(R.string.title_earlier)) }
            }
            itemsIndexed(earlier, key = { _, entry -> entry.fingerprint }, contentType = { _, _ -> "row" }) { index, entry ->
                val shapes = groupShapes(index, earlier.size)
                SwipeToRemove(shapes.shape, removeLabel, onRemove = { onRemove(entry) }, Modifier.animateItem().padding(bottom = if (index < earlier.lastIndex) SETTINGS_ROW_GAP else 0.dp)) {
                    DocumentRow(entry, pagesOf(entry), shapes, today, visits, onOpen = { onOpen(entry, it) })
                }
            }
            item(key = "clear", contentType = "clear") {
                DestructiveButton(stringResource(R.string.button_clear_history), R.drawable.ic_delete, onClear, Modifier.animateItem().padding(top = 16.dp))
            }
        }
    }
}

/** The two things that help when a file isn't where it was (SPEC §6.1.4). */
@Composable
private fun FileGoneDialog(name: String, onRemove: () -> Unit, onLocate: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.title_file_gone)) },
        text = { Text(boldNamesResource(R.string.msg_file_gone, name)) },
        dismissButton = { DialogDismissButton(onClick = onRemove) { Text(stringResource(R.string.label_remove_from_history)) } },
        confirmButton = { DialogConfirmButton(onClick = onLocate) { Text(stringResource(R.string.button_locate_file)) } },
    )
}
