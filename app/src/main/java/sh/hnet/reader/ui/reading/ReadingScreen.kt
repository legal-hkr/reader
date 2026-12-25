@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import android.content.ActivityNotFoundException
import android.net.Uri
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.document.DOCUMENT_TYPE
import sh.hnet.reader.document.DOCUMENT_TYPES
import sh.hnet.reader.document.OpenProblem
import sh.hnet.reader.ui.components.ErrorDetails
import sh.hnet.reader.ui.components.ErrorDetailsDialog
import sh.hnet.reader.ui.components.StatusCard
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.reportFailure

/** The floating toolbar's place under the last page: 64 dp of it, 12 dp under and 20 dp above. */
private val TOOLBAR_ROOM = 96.dp

/** The free space under the toolbar. */
private val TOOLBAR_GAP = 12.dp

/** Snackbars stand above the toolbar's place, whether it shows or not. */
private val SNACKBAR_LIFT = 84.dp

/** The screen stays on for this long after the last touch (SPEC §6.3.5). */
private val KEEP_ON = 10.minutes

/**
 * The reading screen (SPEC §6.2): the page and the bars over it. The same one for a file from another app ([ReaderActivity]) and for one opened from the start screen.
 *
 * @param onOpenOther Another file was chosen in place of this one, which can't be read any more
 */
@Composable
fun ReadingScreen(model: ReadingViewModel, onClose: () -> Unit, onOpenOther: (Uri) -> Unit, onOpenSettings: () -> Unit) {
    var error by rememberSaveable(stateSaver = ErrorDetails.saver) { mutableStateOf<ErrorDetails?>(null) }
    var details by rememberSaveable { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }
    val actions = rememberActions(model, snackbars, onDetails = { details = true }, onSettings = onOpenSettings, onShow = { error = it })
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        // The same file again: what has been given is a new right to read it
        if (it == model.uri) model.openAgain() else if (it != null) onOpenOther(it)
    }
    // Counted as if the system's bars always showed, so that hiding them moves nothing (SPEC §6.2.3)
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val room = insets.asPaddingValues()
    // The same at both edges, so that the page stands in the middle beside the camera, whichever way the phone is turned
    val direction = LocalLayoutDirection.current
    val side = max(room.calculateStartPadding(direction), room.calculateEndPadding(direction))
    val topRoom = room.calculateTopPadding() + TopAppBarDefaults.TopAppBarExpandedHeight
    val bottomRoom = room.calculateBottomPadding() + TOOLBAR_ROOM
    // Without a page there is nothing to hide the bars for, and nothing to tap to have them back
    val ready = model.state is ReadingState.Ready
    val screenOn by (LocalContext.current.applicationContext as ReaderApplication).preferences.screenOn.collectAsStateWithLifecycle(true)
    val barsShown = model.barsShown || !ready
    SystemBars(barsShown)

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim).awakeWhileRead(ready && screenOn)) {
        Box(Modifier.fillMaxSize()) {
            when (val state = model.state) {
                is ReadingState.Opening -> Opening(state.progress, side, topRoom)
                is ReadingState.Locked -> PasswordDialog(model.name.orEmpty(), state, onOpen = model::unlock, onDismiss = onClose)
                is ReadingState.Failed -> {
                    val title = stringResource(R.string.title_cannot_open)
                    CannotOpen(title, state.problem, onShow = { error = ErrorDetails(title, state.details) }, onChooseFile = { picker.launch(DOCUMENT_TYPES) }, Modifier.padding(start = side, end = side, top = topRoom, bottom = room.calculateBottomPadding()).verticalScroll(rememberScrollState()))
                }
                is ReadingState.Ready -> {
                    val document = state.document
                    LifecycleStartEffect(document) {
                        document.setActive(true)
                        onStopOrDispose {
                            document.setActive(false)
                            model.keepPlace()
                        }
                    }
                    DocumentView(document, side, topRoom, bottomRoom, onTap = model::toggleBars)
                    PageStates(document, onShow = { error = it })
                }
            }
        }
        // They slide with the system's bars, without fading (SPEC §6.14)
        val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        AnimatedVisibility(visible = barsShown, enter = slideInVertically(slide) { -it }, exit = slideOutVertically(slide) { -it }) {
            ReadingTopBar(model.name.orEmpty(), (model.state as? ReadingState.Ready)?.document, insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top), onClose)
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            val place = Modifier.padding(start = side, end = side, bottom = room.calculateBottomPadding())
            // The card stands where the toolbar does, and stays when the bars are hidden: it says what goes on
            AnimatedVisibility(visible = barsShown && ready && model.copying == null, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                ReadingToolbar(actions, place.padding(bottom = TOOLBAR_GAP))
            }
            AnimatedVisibility(visible = model.copying != null, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                // The last percent stays on the card while it leaves
                var progress by remember { mutableFloatStateOf(0f) }
                model.copying?.let { progress = it }
                StatusCard(stringResource(R.string.status_saving_copy), progress, onStop = model::stopCopying, place.padding(start = 16.dp, end = 16.dp, bottom = TOOLBAR_GAP).widthIn(max = 480.dp))
            }
            SnackbarHost(snackbars, place.padding(bottom = SNACKBAR_LIFT)) { data -> Snackbar(data, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.padding(horizontal = 12.dp)) }
        }
    }
    if (details && ready) DetailsSheet(model, onDismiss = { details = false })
    error?.let { ErrorDetailsDialog(it) { error = null } }
}

/** The items of More, and what the screen says when they are done. */
@Composable
private fun rememberActions(model: ReadingViewModel, snackbars: SnackbarHostState, onDetails: () -> Unit, onSettings: () -> Unit, onShow: (ErrorDetails) -> Unit): MoreActions {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val show by rememberUpdatedState(onShow)
    val target = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCUMENT_TYPE)) { if (it != null) model.saveCopy(it) }

    fun say(message: Int) {
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(resources.getString(message), duration = SnackbarDuration.Short)
        }
    }

    fun fail(message: Int, details: String) {
        scope.reportFailure(snackbars, resources.getString(message), details, resources.getString(R.string.button_show)) { show(it) }
    }

    fun hand(uri: Uri, action: DocumentAction, again: (Exception) -> Unit) {
        try {
            context.hand(uri, action)
        } catch (e: SecurityException) {
            again(e)
        } catch (e: Exception) {
            fail(R.string.error_share_failed, e.describe())
        }
    }

    val receive by rememberUpdatedState<(ReadingMessage) -> Unit> { message ->
        when (message) {
            is ReadingMessage.CopySaved -> say(R.string.msg_copy_saved)
            is ReadingMessage.CopyFailed -> fail(R.string.error_copy_not_saved, message.details)
            is ReadingMessage.ShareFailed -> fail(R.string.error_share_failed, message.details)
            is ReadingMessage.CopyForOthers -> hand(message.uri, message.action) { fail(R.string.error_share_failed, it.describe()) }
        }
    }
    LaunchedEffect(model) { model.messages.collect { receive(it) } }

    return MoreActions(
        onSaveCopy = {
            try {
                target.launch(model.fileName.orEmpty())
            } catch (e: ActivityNotFoundException) {
                fail(R.string.error_copy_not_saved, e.describe())
            }
        },
        onShare = { hand(model.uri, DocumentAction.SHARE) { model.copyForOthers(DocumentAction.SHARE) } },
        onOpenElsewhere = {
            if (context.hasOtherReaders()) hand(model.uri, DocumentAction.OPEN) { model.copyForOthers(DocumentAction.OPEN) } else say(R.string.error_no_other_app)
        },
        onDetails = onDetails,
        onSettings = onSettings,
    )
}

/** The screen doesn't go dark while the document is read: for as long as the user touches it now and then. */
@Composable
private fun Modifier.awakeWhileRead(on: Boolean): Modifier {
    var touches by remember { mutableIntStateOf(0) }
    var awake by remember { mutableStateOf(true) }
    // Coming back from another app counts as a touch
    LifecycleStartEffect(Unit) {
        touches++
        onStopOrDispose {}
    }
    LaunchedEffect(Unit) {
        snapshotFlow { touches }.collectLatest {
            awake = true
            delay(KEEP_ON)
            awake = false
        }
    }
    val watched = pointerInput(Unit) {
        // Before the page and the bars see it, and without taking it from them
        awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) touches++ }
    }
    return if (on && awake) watched.keepScreenOn() else watched
}

@Composable
private fun ReadingTopBar(name: String, document: DocumentState?, insets: WindowInsets, onClose: () -> Unit) {
    TopAppBar(
        title = {
            Column {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                if (document != null && document.pageCount > 1) {
                    Text(stringResource(R.string.label_page_of, document.currentPage + 1, document.pageCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        },
        navigationIcon = { TooltipIconButton(R.drawable.ic_arrow_back, stringResource(R.string.content_description_back), onClose) },
        windowInsets = insets,
        // One step above the siblings' bars: here they lie on paper (SPEC §5.2)
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

/** Hides the system's bars together with the app's; a swipe from the edge shows them for a moment. They are back when the screen is left. */
@Composable
private fun SystemBars(shown: Boolean) {
    val window: Window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    LaunchedEffect(controller, shown) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (shown) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(controller) { onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) } }
}

/** A blank page at once; the loading shape only when it takes longer (SPEC §6.6). */
@Composable
private fun Opening(progress: Float?, side: Dp, topRoom: Dp) {
    val late = rememberLate(300)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val width = size.width - 2 * side.toPx()
            drawRect(Color.White, Offset(side.toPx(), topRoom.toPx()), Size(width, width * 1.4142f))
        }
        if (late) {
            // On a surface of its own: the page under it is white in both themes
            if (progress == null) ContainedLoadingIndicator()
            else Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) { CircularWavyProgressIndicator({ progress }, Modifier.padding(12.dp)) }
        }
    }
}

/** True once [millis] have passed. */
@Composable
private fun rememberLate(millis: Long): Boolean {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(millis)
        late = true
    }
    return late
}

/** The pages on the screen that aren't there yet, and those that can't be drawn (SPEC §6.6). */
@Composable
private fun PageStates(document: DocumentState, onShow: (ErrorDetails) -> Unit) {
    val pages by remember(document) {
        derivedStateOf {
            document.drawn
            document.viewport?.visiblePages()?.filter { it in document.failures || !document.hasPicture(it) }.orEmpty()
        }
    }
    for (page in pages) key(page) {
        val failure = document.failures[page]
        if (failure == null) {
            if (rememberLate(500)) OnPage(document, page) { LoadingIndicator() }
        } else {
            val message = stringResource(R.string.msg_page_not_drawn, page + 1)
            PageSurface(document, page)
            OnPage(document, page) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(16.dp)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.size(40.dp)) {
                        Icon(painterResource(R.drawable.ic_broken_image), contentDescription = null, modifier = Modifier.padding(8.dp))
                    }
                    Text(message, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    TextButton(onClick = { onShow(ErrorDetails(message, failure.details)) }) { Text(stringResource(R.string.button_show)) }
                }
            }
        }
    }
}

/** In place of the paper of a page that can't be drawn. */
@Composable
private fun PageSurface(document: DocumentState, page: Int) {
    val color = MaterialTheme.colorScheme.surfaceContainer
    Canvas(Modifier.fillMaxSize()) {
        val rect = document.viewport?.rect(page) ?: return@Canvas
        drawRect(color, Offset(rect.left.toFloat(), rect.top.toFloat()), Size(rect.width.toFloat(), rect.height.toFloat()))
    }
}

/** The family's error card in place of the page (SPEC §6.7): what is wrong in one sentence, and a button only where it helps. */
@Composable
private fun CannotOpen(title: String, problem: OpenProblem, onShow: () -> Unit, onChooseFile: () -> Unit, modifier: Modifier = Modifier) {
    val sentence = when (problem) {
        OpenProblem.DAMAGED -> R.string.error_damaged
        OpenProblem.EMPTY -> R.string.error_empty
        OpenProblem.NOT_SUPPORTED -> R.string.error_not_supported
        OpenProblem.PROTECTION_UNKNOWN -> R.string.error_protection_unknown
        OpenProblem.PASSWORD_UNSUPPORTED -> R.string.error_password_unsupported
        OpenProblem.ACCESS_ENDED -> R.string.error_access_ended
        OpenProblem.GONE -> R.string.error_file_went_away
        OpenProblem.OTHER -> null
    }
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.errorContainer, modifier = modifier.padding(16.dp).fillMaxWidth()) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp)) {
            Icon(painterResource(R.drawable.ic_error), contentDescription = null)
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 16.dp))
            if (sentence != null) Text(stringResource(sentence), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            val color = LocalContentColor.current
            if (problem == OpenProblem.ACCESS_ENDED) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    OutlinedButton(onClick = onShow, colors = ButtonDefaults.outlinedButtonColors(contentColor = color)) { Text(stringResource(R.string.button_show)) }
                    Button(onClick = onChooseFile, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text(stringResource(R.string.button_choose_file)) }
                }
            } else {
                TextButton(onClick = onShow, colors = ButtonDefaults.textButtonColors(contentColor = color), modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.button_show)) }
            }
        }
    }
}
