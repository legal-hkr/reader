@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.about.WhatsNew
import sh.hnet.reader.ui.components.ErrorDetails
import sh.hnet.reader.ui.components.ErrorDetailsDialog
import sh.hnet.reader.ui.components.Flights
import sh.hnet.reader.ui.components.LocalFlights
import sh.hnet.reader.ui.components.LocalSnackbarLift
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.reading.ReadingScreen
import sh.hnet.reader.ui.reading.ReadingViewModel
import sh.hnet.reader.ui.reading.distance
import sh.hnet.reader.ui.settings.AboutScreen
import sh.hnet.reader.ui.settings.AppLicenseScreen
import sh.hnet.reader.ui.settings.BackupScreen
import sh.hnet.reader.ui.settings.HistorySettingsScreen
import sh.hnet.reader.ui.settings.LanguageScreen
import sh.hnet.reader.ui.settings.LicensesScreen
import sh.hnet.reader.ui.settings.ReadingSettingsScreen
import sh.hnet.reader.ui.settings.ResetScreen
import sh.hnet.reader.ui.settings.SettingsRootScreen
import sh.hnet.reader.ui.settings.WhatsNewScreen
import sh.hnet.reader.ui.start.StartScreen

/** Whether a document is on the screen. Then it turns with the phone, as far as the system's rotation lock allows; the rest of the app is portrait (as Gallery's viewer). */
@Stable
private class Turning {
    /** The documents on the screen: two while one takes another's place, one until the end of its way out. */
    var documents by mutableIntStateOf(0)
}

@Composable
private fun Turning.Document() = DisposableEffect(this) {
    documents++
    onDispose { documents-- }
}

/** In one place for all pages: one that leaves can't undo what the one that comes has asked for. */
@SuppressLint("SourceLockedOrientationActivity")
@Composable
private fun Orientation(turning: Turning, stack: List<NavKey>) {
    val activity = LocalActivity.current ?: return
    LaunchedEffect(activity, turning, stack) {
        snapshotFlow { turning.documents > 0 || stack.lastOrNull().let { it is Screen.Reading || it == Screen.Document } }.distinctUntilChanged().collect {
            activity.requestedOrientation = if (it) ActivityInfo.SCREEN_ORIENTATION_FULL_USER else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
}

/**
 * The app's shell: one back stack with the start screen at its root, a document or Settings opened over it, snackbars.
 *
 * @param document A file opened from another app: then it is at the root, and [onClose] leaves it; [onOpenOther] opens another file in its place
 */
@Composable
fun ReaderApp(document: ReadingViewModel? = null, onClose: () -> Unit = {}, onOpenOther: (Uri) -> Unit = {}) {
    val stack = rememberNavBackStack(if (document == null) Screen.Home else Screen.Document)
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

    val turning = remember { Turning() }
    Orientation(turning, stack)

    val snackbars = remember { SnackbarHostState() }
    // For messages that outlive the page they come from
    val error = rememberSaveable(stateSaver = ErrorDetails.saver) { mutableStateOf<ErrorDetails?>(null) }
    val messageScope = rememberCoroutineScope()
    val show = stringResource(R.string.button_show)
    val messages = remember(messageScope, show) { Messages(snackbars, messageScope, error, show) }
    var snackbarHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    // After an update, once: "Updated to x.y.z" with What's new (as ComfyChair)
    val updatedTo = stringResource(R.string.whats_new_updated_snackbar)
    val whatsNew = stringResource(R.string.whats_new_title)
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        // Not over a document
        if (document != null) return@LaunchedEffect
        val version = WhatsNew.takeUpdateNotice(appContext) ?: return@LaunchedEffect
        if (snackbars.showSnackbar(updatedTo.format(version), actionLabel = whatsNew, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            stack.add(Screen.Settings)
            stack.add(Screen.SettingsAbout)
            stack.add(Screen.SettingsWhatsNew)
        }
    }

    // Opened again from another app while Settings are over it: the document is what was asked for
    if (document != null) LaunchedEffect(document) { snapshotFlow { document.openedAgain }.drop(1).collect { while (stack.size > 1) stack.removeAt(stack.lastIndex) } }

    val motion = MaterialTheme.motionScheme
    val spatial: FiniteAnimationSpec<IntOffset> = motion.defaultSpatialSpec()
    val effects: FiniteAnimationSpec<Float> = motion.defaultEffectsSpec()
    val fastEffects: FiniteAnimationSpec<Float> = motion.fastEffectsSpec()
    val shift = with(density) { 30.dp.roundToPx() }
    // Shared axis X between a page and the pages it opens
    val forward = {
        (slideInHorizontally(spatial) { shift } + fadeIn(effects)) togetherWith
            (slideOutHorizontally(spatial) { -shift } + fadeOut(fastEffects))
    }
    val backward = {
        (slideInHorizontally(spatial) { -shift } + fadeIn(effects)) togetherWith
            (slideOutHorizontally(spatial) { shift } + fadeOut(fastEffects))
    }
    // A document's page comes out of its picture on the start screen by itself (SPEC §5.3)
    val still = EnterTransition.None togetherWith ExitTransition.None
    val flights = remember { Flights() }
    val window = LocalWindowInfo.current
    val app = appContext as ReaderApplication

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = {
            // Above the system's gesture line (the family's decision)
            SnackbarHost(snackbars, Modifier.navigationBarsPadding()) { data ->
                Snackbar(data, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.onSizeChanged { snackbarHeight = with(density) { it.height.toDp() } }.padding(horizontal = 12.dp))
            }
        },
    ) { padding ->
        NavDisplay(
            backStack = stack,
            onBack = back,
            // No bars here (the pages bring their own), so this is only the snackbar's room: none
            modifier = Modifier.fillMaxSize().padding(padding),
            // View models live as long as their page, not as long as the activity (as Contacts)
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<NavKey>(), rememberViewModelStoreNavEntryDecorator()),
            transitionSpec = { forward() },
            popTransitionSpec = { backward() },
            predictivePopTransitionSpec = { backward() },
            entryProvider = entryProvider {
                entry<Screen.Home> {
                    // Once: a second tap comes before the page has covered the first one's row
                    val open: (Screen) -> Unit = { if (stack.lastOrNull() == Screen.Home) stack.add(it) }
                    // Never read: it keeps this screen under a page on its way for as long as that takes
                    LocalNavAnimatedContentScope.current.transition.distance(flies = flights.departure != null)
                    CompositionLocalProvider(LocalSnackbarLift provides if (snackbars.currentSnackbarData != null) snackbarHeight else 0.dp, LocalFlights provides flights) {
                        StartScreen(
                            messages,
                            onOpenSettings = { open(Screen.Settings) },
                            onOpen = {
                                // Only where the page has the picture's proportions; else the family's transition
                                if (stack.lastOrNull() == Screen.Home && window.containerSize.let { size -> size.height > size.width }) flights.depart(it.toString())
                                open(Screen.Reading(it.toString()))
                            },
                        )
                    }
                }
                entry<Screen.Reading>(
                    metadata = { screen ->
                        // The way back is the family's, following the finger. The page flying back into the card was tried and dropped (the owner, 25 Dec 2026): the card has another shape than the page, and it never fitted
                        NavDisplay.transitionSpec { if (flights.departure?.address == screen.address) still else forward() }
                    },
                ) { screen ->
                    turning.Document()
                    ReadingScreen(
                        viewModel(factory = ReadingViewModel.factory(app, screen.address.toUri())),
                        onClose = back,
                        onOpenOther = { stack[stack.lastIndex] = Screen.Reading(it.toString()) },
                        onOpenSettings = { stack.add(Screen.Settings) },
                        flights = flights,
                    )
                }
                entry<Screen.Document> {
                    turning.Document()
                    if (document != null) ReadingScreen(document, onClose, onOpenOther, onOpenSettings = { stack.add(Screen.Settings) })
                }
                entry<Screen.Settings> {
                    SettingsRootScreen(
                        onBack = back,
                        onOpenReading = { stack.add(Screen.SettingsReading) },
                        onOpenHistory = { stack.add(Screen.SettingsHistory) },
                        onOpenLanguage = { stack.add(Screen.SettingsLanguage) },
                        onOpenBackup = { stack.add(Screen.SettingsBackup) },
                        onOpenReset = { stack.add(Screen.SettingsReset) },
                        onOpenAbout = { stack.add(Screen.SettingsAbout) },
                    )
                }
                entry<Screen.SettingsReading> { ReadingSettingsScreen(onBack = back, messages) }
                entry<Screen.SettingsHistory> { HistorySettingsScreen(onBack = back, messages) }
                entry<Screen.SettingsBackup> { BackupScreen(onBack = back, messages) }
                entry<Screen.SettingsAbout> {
                    AboutScreen(
                        onBack = back,
                        onOpenWhatsNew = { stack.add(Screen.SettingsWhatsNew) },
                        onOpenLicense = { stack.add(Screen.SettingsLicense) },
                        onOpenLicenses = { stack.add(Screen.SettingsLicenses) },
                    )
                }
                entry<Screen.SettingsLicenses> { LicensesScreen(onBack = back) }
                entry<Screen.SettingsLanguage> { LanguageScreen(onBack = back) }
                entry<Screen.SettingsReset> { ResetScreen(onBack = back, messages) }
                entry<Screen.SettingsWhatsNew> { WhatsNewScreen(onBack = back) }
                entry<Screen.SettingsLicense> { AppLicenseScreen(onBack = back) }
            },
        )
    }
    error.value?.let { ErrorDetailsDialog(it) { error.value = null } }
}
