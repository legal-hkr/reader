package sh.hnet.reader.ui.reading

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.data.OpenedDocument
import sh.hnet.reader.document.DocumentFile
import sh.hnet.reader.document.DocumentGuide
import sh.hnet.reader.document.OpenProblem
import sh.hnet.reader.document.Paper
import sh.hnet.reader.document.openPdf
import sh.hnet.reader.document.opensProtectedFiles
import sh.hnet.reader.pages.Margins
import sh.hnet.reader.pages.Place
import sh.hnet.reader.structure.DocumentInfo

/** What the reading screen shows. */
sealed interface ReadingState {
    /** [progress] from 0 to 1 while a file that comes only as a stream is read, null when it isn't known. */
    data class Opening(val progress: Float? = null) : ReadingState

    /** The file needs a password. [refused]: how many were wrong; [checking]: one is being tried. */
    data class Locked(val refused: Int = 0, val checking: Boolean = false) : ReadingState

    /** [details]: what the system said. */
    data class Failed(val problem: OpenProblem, val details: String) : ReadingState

    class Ready(val document: DocumentState) : ReadingState
}

/** What the reading screen says once, or does, when work on the file has ended. */
sealed interface ReadingMessage {
    data object CopySaved : ReadingMessage

    data class CopyFailed(val details: String) : ReadingMessage

    data class ShareFailed(val details: String) : ReadingMessage

    data class BookmarkFailed(val details: String) : ReadingMessage

    /** The document's own address can't be passed on, a copy under [uri] can. */
    data class CopyForOthers(val uri: Uri, val action: DocumentAction) : ReadingMessage
}

/** What the Details sheet shows (SPEC §6.11); what the file doesn't say is null. */
class DocumentDetails(val fileName: String?, val info: DocumentInfo, val pageCount: Int, val paper: String?, val size: Long, val openedFrom: String?)

/** One document on the reading screen: opened once, kept through a turn; after the process was ended, opened again at the place it was at. */
class ReadingViewModel(private val app: ReaderApplication, val uri: Uri, private val handle: SavedStateHandle) : ViewModel() {
    var state by mutableStateOf<ReadingState>(ReadingState.Opening())
        private set

    /** The file's name as the app that gives it says it; null until it has answered. */
    var fileName by mutableStateOf<String?>(null)
        private set

    /** [fileName] without its extension. */
    val name: String? get() = fileName?.let(::withoutExtension)

    /** The bars show until a tap on the page hides them, and come back only with the next one (SPEC §6.2.3). */
    var barsShown by mutableStateOf(handle[BARS] ?: true)
        private set

    // The copies being written that take long enough to be shown; nearly always one
    private val copies = mutableStateListOf<Copying>()

    /** How much of the copy begun last is written, from 0 to 1; null when there is none to show. */
    val copying: Float? get() = copies.lastOrNull()?.progress

    private class Copying(val job: Job) {
        var progress by mutableFloatStateOf(0f)
    }

    /** How many times the same document was opened again from another app. */
    var openedAgain by mutableIntStateOf(0)
        private set

    /** Whether the document may be printed: not one that forbids it. One with a password may, once it is open (the owner, 25 Dec 2026, over SPEC §6.11). False until that is known. */
    var printable by mutableStateOf(false)
        private set

    // Dark pages and the view chosen for this document, null when Settings decide; and what Settings say, null until they are read
    private val listed = app.entries.value?.firstOrNull { it.address == uri.toString() }
    private var ownDark by mutableStateOf(handle.get<Boolean>(DARK) ?: listed?.dark)
    private var allDark by mutableStateOf(app.darkPages.value)
    private var ownSingle by mutableStateOf(handle.get<Boolean>(SINGLE) ?: listed?.single)
    private var allSingle by mutableStateOf(app.singlePage.value)

    /** How the pages of this document are cropped; null when they are shown whole, as every document at first (LOGIKA §5h, M1). */
    var margins by mutableStateOf((if (MARGINS in handle) handle.get<String>(MARGINS) else listed?.margins)?.let(Margins::read))
        private set

    // Of a document that isn't in the history, what was chosen is known only by its fingerprint
    private var isChoiceKnown by mutableStateOf(DARK in handle && SINGLE in handle || listed != null)

    /** Whether the pages are dark: as chosen for this document, else as in Settings (SPEC §6.4). Null until that is known. */
    val dark: Boolean? get() = if (isChoiceKnown) ownDark ?: allDark else null

    /** Whether one page is shown at a time, decided and known in the same way (SPEC §6.2.6). */
    val single: Boolean? get() = if (isChoiceKnown) ownSingle ?: allSingle else null

    /** The pages with a bookmark, in order; null while there can be none: with the history off nothing is kept of a document (LOGIKA §5h, K1). */
    var bookmarks by mutableStateOf<Set<Int>?>(null)
        private set

    private var marking: Job? = null

    private val sent = Channel<ReadingMessage>(Channel.BUFFERED)
    val messages: Flow<ReadingMessage> = sent.receiveAsFlow()

    private var opening: Job? = null
    private var keeping: Job? = null

    // The open file, its fingerprint and its password; all three only in memory, until the screen is left
    private var file: DocumentFile? = null
    private var fingerprint: String? = null
    private var password: String? = null

    /** The place to open the document at and the page read there, from before the process was ended. */
    private var saved: Pair<Place, Int>? = handle.get<Bundle>(PLACE)?.takeIf { it.containsKey(PAGE) }?.let { Place(it.getInt(PAGE), it.getDouble(DOWN), it.getDouble(ACROSS), it.getDouble(ZOOM)) to it.getInt(CURRENT) }

    /** The place written last. */
    private var kept: Place? = null

    init {
        // Asked for only when the system saves the screen
        handle.setSavedStateProvider(PLACE) {
            val last = (state as? ReadingState.Ready)?.document?.placeToKeep() ?: saved
            Bundle().apply {
                last?.let { (place, current) ->
                    putInt(CURRENT, current)
                    putInt(PAGE, place.page)
                    putDouble(DOWN, place.down)
                    putDouble(ACROSS, place.across)
                    putDouble(ZOOM, place.zoom)
                }
            }
        }
        viewModelScope.launch { app.history.prepare() }
        // Turned on while the document is open, from Settings over it: remembered from now on
        viewModelScope.launch {
            app.preferences.history.drop(1).collect { on ->
                val document = (state as? ReadingState.Ready)?.document
                if (on && document != null) keepOpening(document)
            }
        }
        viewModelScope.launch {
            app.darkPages.filterNotNull().collect {
                allDark = it
                showDark()
            }
        }
        viewModelScope.launch { app.singlePage.filterNotNull().collect { allSingle = it } }
        open()
    }

    /** For this document alone. What Settings say anyway isn't a choice of its own: the document then follows them again. */
    fun chooseDark(on: Boolean) {
        ownDark = on.takeIf { it != allDark }
        handle[DARK] = ownDark
        showDark()
        keepChoice()
    }

    /** One page at a time or all of them one under another, in the same way. */
    fun chooseSingle(on: Boolean) {
        ownSingle = on.takeIf { it != allSingle }
        handle[SINGLE] = ownSingle
        keepChoice()
    }

    /** Crops the margins as they were found, or shows whole pages again. */
    fun chooseMargins(on: Boolean) {
        val document = (state as? ReadingState.Ready)?.document ?: return
        margins = if (on) document.foundMargins?.takeIf { it.isAny } ?: return else null
        handle[MARGINS] = margins?.write().orEmpty()
        document.crop(margins)
        keepChoice()
    }

    private fun keepChoice() {
        val fingerprint = fingerprint ?: return
        val dark = ownDark
        val single = ownSingle
        val margins = margins?.write()
        app.appScope.launch { app.history.choose(fingerprint, dark, single, margins) }
    }

    private fun showDark() {
        (state as? ReadingState.Ready)?.document?.darken(dark == true)
    }

    fun toggleBars() {
        barsShown = !barsShown
        handle[BARS] = barsShown
    }

    /**
     * The same address was opened again from another app. Usually it is the same file and the reader goes on where they were; but some apps hand over every attachment under one address, so another document there takes its place. One that couldn't be read gets a new chance.
     */
    fun openAgain() {
        openedAgain++
        when (state) {
            is ReadingState.Opening -> Unit
            is ReadingState.Failed -> open()
            is ReadingState.Locked, is ReadingState.Ready -> {
                opening?.cancel()
                // A password being tried is asked for again
                if (state is ReadingState.Locked) state = ReadingState.Locked()
                opening = viewModelScope.launch { replaceIfAnother() }
            }
        }
    }

    private suspend fun replaceIfAnother() {
        val began = SystemClock.elapsedRealtime()
        val facts = app.files.facts(uri)
        val file = try {
            app.files.open(uri, facts.size) {}
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // What is open can still be read
            return
        }
        val another = try {
            app.files.fingerprint(file)
        } catch (e: Exception) {
            file.close()
            if (e is CancellationException) throw e
            return
        }
        if (another == fingerprint) {
            file.close()
            // Its access may be one that can be kept this time
            (state as? ReadingState.Ready)?.let { keepOpening(it.document) }
            return
        }
        keepPlace()
        leaveDocument()
        state = ReadingState.Opening()
        saved = null
        // Every document opens with the bars (SPEC §6.2.3)
        if (!barsShown) toggleBars()
        fileName = facts.name
        ownDark = null
        ownSingle = null
        margins = null
        isChoiceKnown = false
        handle.remove<Boolean>(DARK)
        handle.remove<Boolean>(SINGLE)
        handle.remove<String>(MARGINS)
        hold(file, another)
        show(null, began)
    }

    private fun open() {
        opening?.cancel()
        state = ReadingState.Opening()
        opening = viewModelScope.launch {
            val began = SystemClock.elapsedRealtime()
            try {
                val facts = app.files.facts(uri)
                fileName = facts.name
                val file = app.files.open(uri, facts.size) { progress -> viewModelScope.launch { if (state is ReadingState.Opening) state = ReadingState.Opening(progress) } }
                hold(file, null)
                fingerprint = app.files.fingerprint(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = ReadingState.Failed(OpenProblem.ofAccess(e), e.describe())
                return@launch
            }
            show(null, began)
        }
    }

    private fun hold(file: DocumentFile, fingerprint: String?) {
        this.file?.close()
        this.file = file
        this.fingerprint = fingerprint
        password = null
        kept = null
        printable = false
    }

    private suspend fun learnPrintable(document: DocumentState) {
        val allowed = document.guide.mayPrint()
        if ((state as? ReadingState.Ready)?.document === document) printable = allowed
    }

    /** What the system's print page takes the document from; it may outlive the screen. */
    fun print(): DocumentPrinter? {
        val document = (state as? ReadingState.Ready)?.document ?: return null
        // The system takes no empty name, and some apps give none
        val name = listOf(fileName, uri.lastPathSegment).firstOrNull { !it.isNullOrBlank() } ?: app.getString(R.string.app_name)
        return DocumentPrinter(app.files, file?.copy() ?: return null, password, name, document.pageCount, app.appScope)
    }

    fun unlock(password: String) {
        val locked = state as? ReadingState.Locked ?: return
        if (locked.checking) return
        state = locked.copy(checking = true)
        opening?.cancel()
        opening = viewModelScope.launch { show(password, SystemClock.elapsedRealtime()) }
    }

    /** Opens the file held. The place it was left at comes from before the process ended, or from an earlier reading (SPEC §4.3). */
    private suspend fun show(password: String?, began: Long) {
        val file = file ?: return
        val known = fingerprint?.let { app.history.remembered(it, uri.toString()) }
        val place = saved ?: known?.let { it.place to it.current }
        // Chosen before the process ended: with the history off it is written nowhere else
        if (DARK !in handle) ownDark = known?.dark
        if (SINGLE !in handle) ownSingle = known?.single
        // Those of a file that has changed since don't fit it
        if (MARGINS !in handle) margins = known?.takeIf { it.fingerprint == fingerprint }?.margins?.let(Margins::read)
        isChoiceKnown = true
        app.darkPages.filterNotNull().first().let { allDark = it }
        app.singlePage.filterNotNull().first().let { allSingle = it }
        val screen = currentCoroutineContext().job
        // Not left half way: a document opened for a screen that has just gone still has to be closed
        val refusal = withContext(NonCancellable) {
            try {
                val (source, count, first) = app.engine.run {
                    val source = openPdf(file, password)
                    try {
                        val count = source.pageCount
                        check(count > 0) { "The document has no pages" }
                        Triple(source, count, source.size(0))
                    } catch (e: Exception) {
                        source.close()
                        throw e
                    }
                }
                if (screen.isActive) {
                    val guided = try {
                        file.copy()
                    } catch (e: Exception) {
                        app.engine.post { source.close() }
                        throw e
                    }
                    this@ReadingViewModel.password = password
                    val document = DocumentState(source, DocumentGuide(guided, password, app.appScope), count, first, place?.first?.takeIf { it.page < count }, place?.second?.takeIf { it < count }, app.engine, viewModelScope, dark == true, margins, began)
                    state = ReadingState.Ready(document)
                    keepOpening(document)
                    keepPlacesOf(document)
                    followBookmarks()
                    viewModelScope.launch { learnPrintable(document) }
                } else {
                    app.engine.post { source.close() }
                }
                null
            } catch (e: Exception) {
                e
            }
        }
        currentCoroutineContext().ensureActive()
        if (refusal != null) state = refused(refusal, file, tried = password != null)
    }

    private suspend fun refused(error: Exception, file: DocumentFile, tried: Boolean): ReadingState = when {
        // Said only of a password that is missing or wrong
        error is SecurityException -> if (opensProtectedFiles) ReadingState.Locked(((state as? ReadingState.Locked)?.refused ?: 0) + if (tried) 1 else 0) else ReadingState.Failed(OpenProblem.PASSWORD_UNSUPPORTED, error.describe())
        else -> ReadingState.Failed(withContext(Dispatchers.IO) { runCatching { OpenProblem.ofContent(file) }.getOrDefault(OpenProblem.OTHER) }, error.describe())
    }

    private fun leaveDocument() {
        keeping?.cancel()
        marking?.cancel()
        bookmarks = null
        (state as? ReadingState.Ready)?.document?.close()
    }

    // The history and the place

    private fun keepOpening(document: DocumentState) {
        val fingerprint = fingerprint ?: return
        kept = null
        val address = uri.toString()
        val opened = OpenedDocument(fingerprint, address, fileName ?: uri.lastPathSegment ?: address, document.pageCount, ownDark, ownSingle, margins?.write())
        val (place, current) = placeOf(document) ?: (Place.START to 0)
        app.appScope.launch { app.history.opened(opened, place, current) }
    }

    private fun keepPlacesOf(document: DocumentState) {
        keeping?.cancel()
        keeping = viewModelScope.launch {
            // Once the page has stood still for a moment (SPEC §4.2)
            snapshotFlow { document.viewport }.collectLatest {
                delay(KEEP_AFTER_MILLIS)
                keepPlace()
            }
        }
    }

    /** At the beginning there is no place to remember, whatever the zoom. */
    private fun placeOf(document: DocumentState): Pair<Place, Int>? = document.placeToKeep()?.let { if (document.isStart(it.first)) Place.START to 0 else it }

    /** Remembers where the reader is, also when the screen goes away. */
    fun keepPlace() {
        val document = (state as? ReadingState.Ready)?.document ?: return
        val (place, current) = placeOf(document) ?: return
        val fingerprint = fingerprint ?: return
        if (place == kept) return
        kept = place
        app.appScope.launch { app.history.save(fingerprint, place, current) }
    }

    // The bookmarks

    /** What is written is what is shown: they may also go with the history, and come back with Undo. */
    private fun followBookmarks() {
        val fingerprint = fingerprint ?: return
        marking?.cancel()
        marking = viewModelScope.launch {
            combine(app.historyOn, app.history.bookmarks(fingerprint)) { on, pages -> pages.takeIf { on == true } }.collect { bookmarks = it }
        }
    }

    /** Puts a bookmark on a page or takes it off, also when the screen is left meanwhile; returns what went wrong, if anything did. */
    suspend fun bookmark(page: Int, on: Boolean): String? {
        val fingerprint = fingerprint ?: return null
        return app.appScope.async {
            try {
                app.history.mark(fingerprint, page, on)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.describe()
            }
        }.await()
    }

    /** The same from the top bar, where only a failure is told. */
    fun toggleBookmark(page: Int, on: Boolean) {
        viewModelScope.launch { bookmark(page, on)?.let { sent.trySend(ReadingMessage.BookmarkFailed(it)) } }
    }

    // What More does

    /** Writes a copy into [target], the file the user has just named. Goes on when the screen is left; only the cross on its card ends it. */
    fun saveCopy(target: Uri) {
        viewModelScope.launch {
            var file: DocumentFile? = null
            try {
                // The picker can outlive the process, and then the document is still being opened
                snapshotFlow { state }.first { it is ReadingState.Ready || it is ReadingState.Failed }
                file = (state as? ReadingState.Ready)?.let { this@ReadingViewModel.file }?.copy()
            } finally {
                // Also when the screen is left before the password is given
                if (file == null) app.appScope.launch { app.files.discard(target) }
            }
            if (file != null) app.appScope.launch(Dispatchers.Main.immediate) { file.use { saveCopy(it, target) } }
        }
    }

    private suspend fun saveCopy(file: DocumentFile, target: Uri) = coroutineScope {
        val copy = Copying(currentCoroutineContext().job)
        // By the clock, not by what is written: a slow target may take nothing for a long while
        val shown = launch {
            delay(SHOW_AFTER_MILLIS)
            copies += copy
        }
        val message = try {
            app.files.copy(file, target) { copy.progress = it }
            ReadingMessage.CopySaved
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReadingMessage.CopyFailed(e.describe())
        } finally {
            shown.cancel()
            copies -= copy
        }
        sent.trySend(message)
    }

    fun stopCopying() {
        copies.removeLastOrNull()?.job?.cancel()
    }

    /** For an [action] the document's own address can't be used for: makes a copy that can. */
    fun copyForOthers(action: DocumentAction) {
        viewModelScope.launch {
            val file = file?.copy() ?: return@launch
            file.use {
                sent.trySend(
                    try {
                        ReadingMessage.CopyForOthers(app.files.forOtherApps(it, fileName.orEmpty()), action)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ReadingMessage.ShareFailed(e.describe())
                    }
                )
            }
        }
    }

    suspend fun details(): DocumentDetails? {
        val document = (state as? ReadingState.Ready)?.document ?: return null
        val size = file?.size ?: return null
        val info = document.guide.info()
        val source = withContext(Dispatchers.IO) { app.files.sourceOf(uri) }
        return DocumentDetails(fileName, info, document.pageCount, Paper.describe(document.firstSize), size, source)
    }

    override fun onCleared() {
        keepPlace()
        leaveDocument()
        file?.close()
    }

    companion object {
        private const val BARS = "bars"
        private const val DARK = "dark"
        private const val SINGLE = "single"
        private const val MARGINS = "margins"
        private const val PLACE = "place"
        private const val PAGE = "page"
        private const val CURRENT = "current"
        private const val DOWN = "down"
        private const val ACROSS = "across"
        private const val ZOOM = "zoom"
        private const val KEEP_AFTER_MILLIS = 500L

        // A small file is copied before anything could be shown (SPEC §6.11)
        private const val SHOW_AFTER_MILLIS = 500L

        fun factory(app: ReaderApplication, uri: Uri) = viewModelFactory {
            initializer { ReadingViewModel(app, uri, createSavedStateHandle()) }
        }

        /** "Report 1.2.pdf" is "Report 1.2", and so is "Report 1.2": some apps give the name without the extension, and what follows its last dot isn't one. */
        fun withoutExtension(name: String): String = if (name.endsWith(".pdf", ignoreCase = true)) name.dropLast(4).ifBlank { name } else name
    }
}
