@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.print.PrintManager
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.areStatusBarsVisible
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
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
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import sh.hnet.reader.Preferences
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.document.DOCUMENT_TYPE
import sh.hnet.reader.document.DOCUMENT_TYPES
import sh.hnet.reader.document.LinkAddress
import sh.hnet.reader.document.OpenProblem
import sh.hnet.reader.document.showsAnnotations
import sh.hnet.reader.pages.LinkTarget
import sh.hnet.reader.pages.Match
import sh.hnet.reader.pages.Spot
import sh.hnet.reader.text.SearchQuery
import sh.hnet.reader.ui.components.ErrorDetails
import sh.hnet.reader.ui.components.ErrorDetailsDialog
import sh.hnet.reader.ui.components.Flights
import sh.hnet.reader.ui.components.StatusCard
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.TooltipIconToggleButton
import sh.hnet.reader.ui.components.reportFailure

/** The floating toolbar's place under the last page: 64 dp of it, 12 dp under and 20 dp above. */
private val TOOLBAR_ROOM = 96.dp

/** The free space under the toolbar. */
private val TOOLBAR_GAP = 12.dp

/** The touch of the title reaches this far over its text, which stays where the siblings' titles are. */
private val TITLE_INSET = 8.dp

/** Height by width of A4. */
internal const val PAPER_RATIO = 1.4142f

/** How long the system's bars may still show after another window has gone. */
private const val BARS_SETTLE_MILLIS = 500L

/** Snackbars stand above the toolbar's place, whether it shows or not. */
private val SNACKBAR_LIFT = 84.dp

/**
 * The reading screen (SPEC §6.2): the page and the bars over it. The same one for a file from another app ([ReaderActivity]) and for one opened from the start screen.
 *
 * @param onOpenOther Another file was chosen in place of this one, which can't be read any more
 * @param flights The way from the start screen; null for a file from another app
 */
@Composable
fun ReadingScreen(model: ReadingViewModel, onClose: () -> Unit, onOpenOther: (Uri) -> Unit, onOpenSettings: () -> Unit, flights: Flights? = null) {
    var error by rememberSaveable(stateSaver = ErrorDetails.saver) { mutableStateOf<ErrorDetails?>(null) }
    var details by rememberSaveable { mutableStateOf(false) }
    var choosingPage by rememberSaveable { mutableStateOf(false) }
    var choosingPlace by rememberSaveable { mutableStateOf(false) }
    var choosingView by rememberSaveable { mutableStateOf(false) }
    var choosingResult by rememberSaveable { mutableStateOf(false) }
    // As the file has it, so that a turn keeps the dialog
    var address by rememberSaveable { mutableStateOf<String?>(null) }
    var discarding by rememberSaveable { mutableStateOf(false) }
    var isUnfinishedPutOff by remember(model.unfinished) { mutableStateOf(false) }
    // The picker can outlive the process: by then the model doesn't know yet what it was opened for
    var savesUnfinished by rememberSaveable { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val ways = rememberWays((model.state as? ReadingState.Ready)?.document, snackbars, scope)
    val transition = LocalNavAnimatedContentScope.current.transition
    val actions = rememberActions(model, snackbars, onDetails = { details = true }, onSettings = onOpenSettings, onShow = { error = it })
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        // The same file again: what has been given is a new right to read it
        if (it == model.uri) model.openAgain() else if (it != null) onOpenOther(it)
    }
    // Counted as if the system's bars always showed: the page moves only with the app's own bar
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val room = insets.asPaddingValues()
    // The same at both edges, so that the page stands in the middle beside the camera, whichever way the phone is turned
    val direction = LocalLayoutDirection.current
    val side = max(room.calculateStartPadding(direction), room.calculateEndPadding(direction))
    val startRoom = room.calculateStartPadding(direction)
    val opened = (model.state as? ReadingState.Ready)?.document
    val strip = rememberStripRoom(opened, startRoom, room.calculateEndPadding(direction), side)
    val selection = opened?.selection
    val selects by remember(selection) { derivedStateOf { selection?.current != null } }
    val search = opened?.search
    val searching = search?.isOpen == true
    val annotations = opened?.annotations
    val annotating = annotations?.isOpen == true
    val saveTarget = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCUMENT_TYPE)) {
        if (it != null) if (savesUnfinished) model.saveUnfinished(it) else model.saveAnnotations(it)
    }
    fun chooseTarget(forUnfinished: Boolean) {
        savesUnfinished = forUnfinished
        try {
            saveTarget.launch(model.fileName.orEmpty())
        } catch (_: ActivityNotFoundException) {
            ways.say(R.string.error_copy_not_saved)
        }
    }
    val closeAnnotations = { if (annotations?.isChanged == true) discarding = true else model.leaveAnnotations() }
    val annotate = if (showsAnnotations) model::annotate else null
    val keyboard = LocalSoftwareKeyboardController.current
    SearchMoves(search, ways)
    // Another document has come in place of this one: its search doesn't begin with a list
    LaunchedEffect(searching) { if (!searching) choosingResult = false }
    LaunchedEffect(annotating) { if (!annotating) discarding = false }
    // What is selected, the search, the strip and then the annotations go before the way back through the document. While the screen comes or goes, Back is about the screens
    BackHandler(enabled = (selects || searching || strip.isOpen || annotating || ways.canGoBack) && transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible) {
        when {
            selects -> selection?.clear()
            searching -> search.close()
            strip.isOpen -> opened?.closeBeside()
            // While they are saved there is nothing to go back from
            annotating -> if (annotations.isSaving) Unit else if (annotations.typing != null) annotations.endTyping() else if (annotations.selected != null) annotations.select(null) else closeAnnotations()
            else -> ways.back()
        }
    }
    val topRoom = room.calculateTopPadding() + TopAppBarDefaults.TopAppBarExpandedHeight
    val bottomRoom = room.calculateBottomPadding() + TOOLBAR_ROOM
    val typing = WindowInsets.ime
    var panelHeight by remember { mutableIntStateOf(0) }
    // The end of the document comes up from under the keyboard too, and from under the tools of the annotations
    val keyboardRoom: Density.() -> Int = { if (searching) typing.getBottom(this).let { if (it > 0) it + TOOLBAR_ROOM.roundToPx() else 0 } else if (annotating) panelHeight + TOOLBAR_GAP.roundToPx() else 0 }
    // Without a page there is nothing to hide the bars for, and nothing to tap to have them back
    val ready = model.state is ReadingState.Ready
    val preferences = (context.applicationContext as ReaderApplication).preferences
    val screenOn by preferences.screenOn.collectAsStateWithLifecycle(true)
    val screenOnMinutes by preferences.screenOnMinutes.collectAsStateWithLifecycle(Preferences.SCREEN_ON_MINUTES)
    val volumeKeys by preferences.volumeKeys.collectAsStateWithLifecycle(false)
    val leaving = transition.targetState == EnterExitState.PostExit
    // The start screen shows the place the document is left at
    LaunchedEffect(leaving) { if (leaving) model.keepPlace() }
    val flies = flights?.departure?.address == model.uri.toString()
    // The document turns its pages over once they are ready for it; what stands in place of one keeps the app's colors
    val dark = when (val state = model.state) {
        is ReadingState.Ready -> state.document.dark
        is ReadingState.Failed -> false
        else -> model.dark == true
    }
    val pages = rememberPageColors(dark)
    // The search and the annotations need them, and leave them as they were before
    val barsShown = model.barsShown || !ready || searching || annotating
    // The way of the top bar, for what goes with it
    val bars = animateFloatAsState(if (barsShown) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "bar")
    val camera = WindowInsets.displayCutout.asPaddingValues().calculateTopPadding()
    val bar = remember(topRoom, camera, barsShown, bars) { BarRoom(topRoom, camera, barsShown) { bars.value.coerceIn(0f, 1f) } }
    // With a tool in hand a finger may begin at the very edge of the screen (the owner, 29 Dec 2026)
    val toEdges = annotations?.takesEdges == true
    SystemBars(barsShown || flies, toEdges, onRevealed = { if (!model.barsShown) model.toggleBars() })
    // As over Gallery's photos: they fade in once the page has landed. By a tap they slide
    val landed by animateFloatAsState(if (flies) 0f else 1f, if (flies) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(), label = "bars")
    val barsAlpha = Modifier.graphicsLayer { alpha = if (flies) 0f else landed }

    val touches = remember { mutableIntStateOf(0) }
    // Over the page alone: a sheet or a dialog is a window of its own and gets the keys itself (LOGIKA §5h, G4)
    if (volumeKeys && opened != null && !searching && annotations?.typing == null && transition.currentState == EnterExitState.Visible && !leaving) VolumeKeys { isForward, isRepeated ->
        touches.intValue++
        // Held down it goes on once the page has arrived
        if (!isRepeated || !opened.isJumping) ways.turn(isForward)
    }
    // Where the page will stand, as far as it is known before the document is open
    val pageTop = if (model.single == true) paperTop(side, topRoom, bottomRoom) else topRoom

    Box(Modifier.fillMaxSize().awakeWhileRead(ready && screenOn, screenOnMinutes.minutes, touches)) {
        PageFlight(flights, model.uri.toString(), transition, (model.state as? ReadingState.Ready)?.document, model.state is ReadingState.Failed || model.state is ReadingState.Locked, pages, side, pageTop, model.margins, Modifier.fillMaxSize()) {
            when (val state = model.state) {
                is ReadingState.Opening -> PageTheme(dark) { Opening(state.progress, pages.paper.takeIf { model.dark != null && model.single != null }, side, pageTop) }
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
                    Box(Modifier.fillMaxSize().beside(strip)) {
                        PageTheme(dark) {
                            DocumentView(
                                document, model.single == true, pages, strip, bar, bottomRoom, keyboardRoom,
                                // While the search or the annotations are open the bars stay
                                onTap = { if (searching) keyboard?.hide() else if (annotating) annotations.select(null) else model.toggleBars() },
                                onLink = { link ->
                                    when (val target = link.target) {
                                        is LinkTarget.Inside -> ways.follow(target.spot)
                                        is LinkTarget.Address -> if (LinkAddress.of(target.text) != null) address = target.text else ways.say(R.string.error_link_not_opened)
                                        LinkTarget.NotSupported -> ways.say(R.string.error_link_not_opened)
                                    }
                                },
                                onAnnotation = if (showsAnnotations && !searching) ({ key -> model.annotate { select(key) } }) else null,
                                onPicture = { ways.say(R.string.msg_page_is_picture) },
                                modifier = if (toEdges) Modifier.systemGestureExclusion() else Modifier,
                            )
                            PageStates(document, onShow = { error = it })
                        }
                        val settled = transition.currentState == EnterExitState.Visible && !leaving
                        val asksForMenu by remember(document) { derivedStateOf { document.selection.run { current != null && !isChanging && !isAside } } }
                        fun passOn(to: suspend (String) -> Unit) = scope.launch {
                            val text = document.selection.text() ?: return@launch
                            try {
                                to(text)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // An app that has gone or can't be started, or a page with more text than the system passes on
                                ways.say(R.string.error_text_not_passed)
                            }
                        }
                        SelectionMenu(
                            document.selection,
                            shown = settled && asksForMenu,
                            SelectionActions(
                                onCopy = {
                                    // The system says itself that something was copied
                                    passOn { text ->
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text)))
                                        document.selection.clear()
                                    }
                                },
                                onHighlight = if (showsAnnotations) ({
                                    val selected = document.selection.current
                                    if (selected != null) model.annotate { add(selected.on.page, selected.on.linesOf(selected.passage)) }
                                }) else null,
                                onShare = { passOn { context.shareText(it) } },
                                onSearch = {
                                    val beginning = document.selection.beginning
                                    scope.launch {
                                        val text = document.selection.text() ?: return@launch
                                        val (page, letter) = beginning ?: return@launch
                                        document.selection.clear()
                                        document.search.open(SearchQuery.shortened(text), page, letter)
                                    }
                                },
                                onOther = { action -> passOn { context.hand(it, action) } },
                            ),
                        )
                        DocumentScroller(document, pages, Modifier.align(Alignment.TopEnd).padding(end = strip.side(strip.end)).between({ bar.now }, bottomRoom))
                    }
                }
            }
        }
        // They slide with the system's bars, without fading (SPEC §6.14)
        val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val stripShows by remember(strip) { derivedStateOf { strip.part() > 0f } }
        if (opened != null && (strip.isOpen || stripShows)) PageStrip(opened, pages, model.bookmarks.orEmpty(), strip, startRoom, room.calculateTopPadding(), bottomRoom, bar.part, onTry = ways::tryPage, onClose = opened::closeBeside)
        AnimatedVisibility(visible = barsShown, barsAlpha, enter = slideInVertically(slide) { -it }, exit = slideOutVertically(slide) { -it }) {
            val edges = insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            val fadeIn = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())
            val fadeOut = fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec())
            AnimatedContent(if (searching) search else if (annotating) annotations else null, transitionSpec = { fadeIn togetherWith fadeOut }, label = "search") { open ->
                if (open is DocumentSearch) SearchTopBar(open, edges)
                else if (open is DocumentAnnotations) AnnotationTopBar(open, edges, onClose = closeAnnotations, onSave = {
                    open.endTyping()
                    if (open.toCopy) chooseTarget(forUnfinished = false) else model.saveAnnotations()
                })
                else ReadingTopBar(model.name.orEmpty(), opened, model.bookmarks, edges, onClose, onChoosePage = { choosingPage = true }, onBookmark = model::toggleBookmark)
            }
        }
        // In the middle of the screen also when the strip is open, over it if there is no other room (the owner, 26 Dec 2026)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            val place = Modifier.padding(start = side, end = side, bottom = room.calculateBottomPadding())
            // Over the keyboard while there is one
            val overKeyboard = Modifier.windowInsetsPadding(WindowInsets.ime.union(insets).only(WindowInsetsSides.Bottom)).padding(horizontal = side)
            val overPanel = Modifier.padding(start = side, end = side, bottom = with(LocalDensity.current) { panelHeight.toDp() } + TOOLBAR_GAP)
            // The card stands where the toolbar does, and stays when the bars are hidden: it says what goes on
            AnimatedVisibility(visible = barsShown && ready && model.copying == null && !searching && !annotating, barsAlpha, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                val openContents = {
                    opened?.closeBeside()
                    choosingPlace = true
                }
                ReadingToolbar(actions, onSearch = if (search?.isPossible == true) ({ search.open() }) else null, onContents = if ((opened?.pageCount ?: 0) > 1) openContents else null, onAnnotate = annotate?.let { { it {} } }, onView = { choosingView = true }, place.padding(bottom = TOOLBAR_GAP))
            }
            AnimatedVisibility(visible = model.copying != null, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                // The last percent stays on the card while it leaves
                var progress by remember { mutableFloatStateOf(0f) }
                model.copying?.let { progress = it }
                StatusCard(stringResource(R.string.status_saving_copy), progress, onStop = model::stopCopying, (if (annotating) overPanel else place.padding(bottom = TOOLBAR_GAP)).padding(horizontal = 16.dp).widthIn(max = 480.dp))
            }
            if (annotations != null) AnimatedVisibility(visible = annotating, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                AnnotationPanel(annotations, insets, onInk = model::chooseInk, onWidth = model::chooseWidth, onText = model::changeText, Modifier.onSizeChanged { panelHeight = it.height })
            }
            if (search != null) {
                AnimatedVisibility(visible = searching && !search.isScan && model.copying == null, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                    SearchToolbar(
                        search,
                        onStep = {
                            keyboard?.hide()
                            search.step(it)
                        },
                        onList = {
                            keyboard?.hide()
                            choosingResult = true
                        },
                        overKeyboard.padding(bottom = TOOLBAR_GAP),
                    )
                }
                AnimatedVisibility(visible = searching && search.isScan && model.copying == null, enter = slideInVertically(slide) { it }, exit = slideOutVertically(slide) { it }) {
                    ScanCard(overKeyboard.padding(start = 16.dp, end = 16.dp, bottom = TOOLBAR_GAP).widthIn(max = 480.dp))
                }
            }
            SnackbarHost(snackbars, if (annotating) overPanel.padding(bottom = if (model.copying != null) SNACKBAR_LIFT - TOOLBAR_GAP else 0.dp) else (if (searching) overKeyboard else place).padding(bottom = SNACKBAR_LIFT)) { data -> Snackbar(data, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.padding(horizontal = 12.dp)) }
        }
    }
    model.question?.let { AnnotatingDialog(it, onAnswer = model::annotateIn, onDismiss = model::dropQuestion) }
    if (discarding && annotating) DiscardAnnotationsDialog(
        onDiscard = {
            discarding = false
            model.leaveAnnotations()
        },
        onDismiss = { discarding = false },
    )
    if (model.unfinished != null && !isUnfinishedPutOff) UnfinishedDialog(onSaveCopy = { chooseTarget(forUnfinished = true) }, onDismiss = { isUnfinishedPutOff = true })
    if (details && ready) DetailsSheet(model, onDismiss = { details = false })
    (model.state as? ReadingState.Ready)?.document?.let { document ->
        if (choosingPlace) ContentsSheet(document, pages, model.bookmarks, onJump = ways::jump, onBookmark = model::bookmark, onShow = { error = it }, onBeside = if (LocalConfiguration.current.hasRoomForStrip) document::openBeside else null, onDismiss = { choosingPlace = false })
        if (choosingResult && searching) ResultsSheet(document.search, onDismiss = { choosingResult = false })
        if (choosingView) {
            LaunchedEffect(document) { document.findMargins() }
            val margins = model.margins ?: document.foundMargins
            val gain by remember(document, margins) { derivedStateOf { margins?.takeIf { it.isAny }?.let(document::gain) ?: 0 } }
            ViewSheet(model.single == true, if (document.pageCount > 1) model::chooseSingle else null, model.dark == true, model::chooseDark, model.margins != null, margins?.isAny, gain, model::chooseMargins, onDismiss = { choosingView = false })
        }
        if (choosingPage) GoToPageDialog(
            document.currentPage,
            document.pageCount,
            onGo = {
                choosingPage = false
                ways.jump(Spot(it))
            },
            onDismiss = { choosingPage = false },
        )
    }
    address?.let(LinkAddress::of)?.let { link ->
        AddressDialog(
            link,
            onOpen = {
                address = null
                try {
                    context.open(link)
                } catch (_: ActivityNotFoundException) {
                    ways.say(R.string.msg_no_browser)
                } catch (_: SecurityException) {
                    // An app that doesn't let others start it
                    ways.say(R.string.msg_no_browser)
                }
            },
            onDismiss = { address = null },
        )
    }
    error?.let { ErrorDetailsDialog(it) { error = null } }
}

/** The ways through the document from the reading screen: there, and back again (SPEC §6.8.3). */
private class Ways(private val document: DocumentState?, private val snackbars: SnackbarHostState, private val scope: CoroutineScope, private val resources: Resources, private val motion: AnimationSpec<Float>) {
    /** The message that offers the way back, while it shows. */
    private var offer: Job? = null

    val canGoBack: Boolean get() = document?.canGoBack == true

    val canReturn: Boolean get() = document?.canReturn == true

    /** To a place the user named: nothing to say about it. */
    fun jump(spot: Spot) {
        val document = document ?: return
        // The message of a link followed before speaks of another way back
        scope.launch { document.jumpTo(spot, motion, onLeft = ::withdraw) }
    }

    /** One of the pages tried from the strip. */
    fun tryPage(spot: Spot) {
        val document = document ?: return
        scope.launch { document.jumpTo(spot, motion, tries = true, onLeft = ::withdraw) }
    }

    /** Where a link leads isn't known until it is followed. */
    fun follow(spot: Spot) {
        val document = document ?: return
        scope.launch { document.jumpTo(spot, motion) { offerBack(resources.getString(R.string.label_page, spot.page + 1)) } }
    }

    private fun offerBack(message: String) {
        offer?.cancel()
        offer = scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            if (snackbars.showSnackbar(message, actionLabel = resources.getString(R.string.button_jump_back), duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) back()
        }
    }

    fun back() {
        val document = document ?: return
        withdraw()
        scope.launch { document.goBack(motion) }
    }

    /** A screen or a page on, or back, by a key. */
    fun turn(isForward: Boolean) {
        val document = document ?: return
        scope.launch { document.turnPage(isForward, motion) }
    }

    /** There is nothing to go back to any more, or the user is on the way. */
    fun withdraw() {
        offer?.cancel()
        offer = null
    }

    /** A match the search has found. */
    suspend fun reveal(match: Match) {
        val document = document ?: return
        document.reveal(match.page, document.search.placeOf(match), motion, onLeft = ::withdraw)
    }

    fun say(message: Int, vararg values: Any) {
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(resources.getString(message, *values), duration = SnackbarDuration.Short)
        }
    }
}

/** What the search asks of the screen: to bring a match to it, and to say that some pages have no text. */
@Composable
private fun SearchMoves(search: DocumentSearch?, ways: Ways) {
    if (search == null) return
    LaunchedEffect(search, ways) {
        snapshotFlow { search.aim }.filterNotNull().collectLatest { match ->
            search.aimed()
            search.isGoing = true
            try {
                ways.reveal(match)
            } finally {
                search.isGoing = false
            }
        }
    }
    LaunchedEffect(search, ways) {
        snapshotFlow { search.unread }.filterNotNull().collect { count ->
            search.said()
            ways.say(R.string.msg_no_matches_pictures, count)
        }
    }
}

@Composable
private fun rememberWays(document: DocumentState?, snackbars: SnackbarHostState, scope: CoroutineScope): Ways {
    val resources = LocalResources.current
    val motion = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val ways = remember(document, snackbars, scope, resources, motion) { Ways(document, snackbars, scope, resources, motion) }
    LaunchedEffect(ways) {
        try {
            snapshotFlow { ways.canReturn }.collect { if (!it) ways.withdraw() }
        } finally {
            // Another document has taken this one's place
            ways.withdraw()
        }
    }
    return ways
}

/** The items of More, and what the screen says when they are done. */
@Composable
private fun rememberActions(model: ReadingViewModel, snackbars: SnackbarHostState, onDetails: () -> Unit, onSettings: () -> Unit, onShow: (ErrorDetails) -> Unit): MoreActions {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val show by rememberUpdatedState(onShow)
    val prints = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_PRINTING) }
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
            is ReadingMessage.BookmarkFailed -> fail(R.string.error_bookmark, message.details)
            is ReadingMessage.AnnotationsSaved -> say(R.string.msg_annotations_saved)
            is ReadingMessage.AnnotationsNotSaved -> fail(R.string.error_annotations_not_saved, message.details)
            is ReadingMessage.AnnotationNotChanged -> fail(R.string.error_annotation_not_changed, message.details)
            is ReadingMessage.NotAnnotatable -> say(R.string.error_not_annotatable)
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
        // Only what the document allows, on a phone that prints
        onPrint = if (model.printable && prints) {
            {
                var printer: DocumentPrinter? = null
                try {
                    printer = model.print()
                    if (printer != null) checkNotNull(activity?.getSystemService(PrintManager::class.java)?.print(printer.name, printer, null)) { "The system took no print job" }
                } catch (e: Exception) {
                    // The system's page, which would have closed the file, hasn't opened
                    printer?.onFinish()
                    fail(R.string.error_print, e.describe())
                }
            }
        } else null,
        onDetails = onDetails,
        onSettings = onSettings,
    )
}

/** The volume keys: down is on, up is back (LOGIKA §5h, G1). They come here after everything that could want them, before the system changes the volume. */
@Composable
private fun VolumeKeys(onPress: (isForward: Boolean, isRepeated: Boolean) -> Unit) {
    val view = LocalView.current
    val press by rememberUpdatedState(onPress)
    DisposableEffect(view) {
        val listener = View.OnUnhandledKeyEventListener { _, event ->
            val isForward = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
            if (!isForward && event.keyCode != KeyEvent.KEYCODE_VOLUME_UP) return@OnUnhandledKeyEventListener false
            if (event.action == KeyEvent.ACTION_DOWN) press(isForward, event.repeatCount > 0)
            true
        }
        view.addOnUnhandledKeyEventListener(listener)
        onDispose { view.removeOnUnhandledKeyEventListener(listener) }
    }
}

/** The top of a page of the usual shape shown alone: in the middle of the screen, unless the toolbar or the bar is in the way. */
@Composable
private fun paperTop(side: Dp, topRoom: Dp, bottomRoom: Dp): Dp {
    val window = LocalWindowInfo.current.containerDpSize
    if (window.width >= window.height) return topRoom
    val paper = (window.width - side * 2) * PAPER_RATIO
    return max(topRoom, min((window.height - paper) / 2, window.height - bottomRoom - paper))
}

/** The screen doesn't go dark while the document is read: for as long as the user touches it now and then. [touched] counts the touches, and what else is one. */
@Composable
private fun Modifier.awakeWhileRead(on: Boolean, time: Duration, touched: MutableIntState): Modifier {
    var touches by touched
    var awake by remember { mutableStateOf(true) }
    // Coming back from another app counts as a touch
    LifecycleStartEffect(Unit) {
        touches++
        onStopOrDispose {}
    }
    LaunchedEffect(time) {
        snapshotFlow { touches }.collectLatest {
            awake = true
            delay(time)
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
private fun ReadingTopBar(name: String, document: DocumentState?, bookmarks: Set<Int>?, insets: WindowInsets, onClose: () -> Unit, onChoosePage: () -> Unit, onBookmark: (Int, Boolean) -> Unit) {
    TopAppBar(
        title = {
            Column {
                // Only the line below leads to a page (the owner, 26 Dec 2026). Its touch area is higher than the line and would reach the name, so the name keeps its own touches
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().pointerInput(Unit) {}.semantics { heading() })
                if (document != null && document.pageCount > 1) PageLine(document.currentPage + 1, document.pageCount, onChoosePage)
            }
        },
        navigationIcon = { TooltipIconButton(R.drawable.ic_arrow_back, stringResource(R.string.content_description_back), onClose) },
        // The state of the page named in the line (SPEC §6.2.2); with the history off there are no bookmarks
        actions = {
            if (document == null || document.pageCount == 1 || bookmarks == null) return@TopAppBar
            val page = document.currentPage
            val on = page in bookmarks
            TooltipIconToggleButton(if (on) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outlined, stringResource(if (on) R.string.content_description_bookmark_remove else R.string.content_description_bookmark_add), on, { onBookmark(page, it) })
        },
        windowInsets = insets,
        // One step above the siblings' bars: here they lie on paper (SPEC §5.2)
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

/** "Page 47 of 124" with the number framed like a field, so that it can be seen that another one may be chosen (the owner, 25 Dec 2026). */
@Composable
private fun PageLine(page: Int, count: Int, onChoose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall
    // The words around the number, in the order of the language
    val (before, after) = stringResource(R.string.label_page_of).split("%1\$d", limit = 2)
    Row(
        // The words stay in line with the name
        Modifier.offset(x = -TITLE_INSET).clip(MaterialTheme.shapes.small).clickable(onClickLabel = stringResource(R.string.title_go_to_page), role = Role.Button, onClick = onChoose).padding(horizontal = TITLE_INSET, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (before.isNotBlank()) Text(before.trim(), style = style, color = colors.onSurfaceVariant, maxLines = 1)
        Text(
            page.toString(),
            style = style.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurface,
            maxLines = 1,
            modifier = Modifier.border(1.dp, colors.outline, MaterialTheme.shapes.extraSmall).padding(horizontal = 8.dp, vertical = 2.dp),
        )
        Text(after.replace("%2\$d", count.toString()).trim(), style = style, color = colors.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * Hides the system's bars together with the app's. They are back when the screen is left.
 *
 * The default behavior, not the transient one of the siblings' viewers: with that one the system takes the first Back gesture for a swipe that only shows the bars. In exchange a swipe from the edge brings the bars back for good, so the app's come with them: [onRevealed].
 *
 * @param toEdges The page takes the swipes from the sides of the screen for itself. The system leaves an app no more than 200 dp of each side, unless the line of the gestures is hidden in the transient way: so it goes for that time
 */
@Composable
private fun SystemBars(shown: Boolean, toEdges: Boolean, onRevealed: () -> Unit) {
    val window: Window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    val visible by rememberUpdatedState(WindowInsets.areStatusBarsVisible)
    val revealed by rememberUpdatedState(onRevealed)
    // Under the lock screen or another window the bars are that one's
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(controller, shown, toEdges) {
        val gestures = ViewCompat.getRootWindowInsets(view)?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemGestures())
        // The buttons of the other navigation are in nobody's way
        val hidesLine = shown && toEdges && gestures != null && (gestures.left > 0 || gestures.right > 0)
        controller.systemBarsBehavior = if (hidesLine) WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE else WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        if (shown) controller.show(WindowInsetsCompat.Type.statusBars()) else controller.hide(WindowInsetsCompat.Type.statusBars())
        if (shown && !hidesLine) controller.show(WindowInsetsCompat.Type.navigationBars()) else controller.hide(WindowInsetsCompat.Type.navigationBars())
    }
    // Whether they have gone since they were told to. Kept while another window has the focus: the swipe that brings them back may pull the notifications down as well
    var gone by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller, shown) {
        gone = false
        if (shown) return@LaunchedEffect
        snapshotFlow { visible }.first { !it }
        gone = true
    }
    LaunchedEffect(controller, shown, focused, gone) {
        if (shown || !focused || !gone) return@LaunchedEffect
        // Those of the lock screen take a moment to go
        if (visible) delay(BARS_SETTLE_MILLIS)
        snapshotFlow { visible }.first { it }
        revealed()
    }
    DisposableEffect(controller) {
        onDispose {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/** A blank page at once; the loading shape only when it takes longer (SPEC §6.6). [paper]: null until it is known whether pages are dark. */
@Composable
private fun Opening(progress: Float?, paper: Color?, side: Dp, topRoom: Dp) {
    val late = rememberLate(300)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (paper != null) Canvas(Modifier.fillMaxSize()) {
            val width = size.width - 2 * side.toPx()
            drawRect(paper, Offset(side.toPx(), topRoom.toPx()), Size(width, width * PAPER_RATIO))
        }
        if (late) {
            // On a surface of its own: the page under it may be white in the dark theme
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
            document.viewport?.visiblePages()?.filter { it in document.failures || !document.isShown(it) }.orEmpty()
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
        val view = document.viewport ?: return@Canvas
        val rect = view.window(page)
        within(view.slot(page)) { drawRect(color, Offset(rect.left.toFloat(), rect.top.toFloat()), Size(rect.width.toFloat(), rect.height.toFloat())) }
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
