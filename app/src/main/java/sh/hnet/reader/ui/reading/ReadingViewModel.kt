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
import java.io.IOException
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
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sh.hnet.reader.Preferences
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.annotations.HighlighterInk
import sh.hnet.reader.annotations.Ink
import sh.hnet.reader.annotations.PenInk
import sh.hnet.reader.annotations.PenWidth
import sh.hnet.reader.annotations.TextLook
import sh.hnet.reader.data.OpenedDocument
import sh.hnet.reader.document.AnnotationFiles
import sh.hnet.reader.document.DocumentFile
import sh.hnet.reader.document.DocumentFormat
import sh.hnet.reader.document.Draft
import sh.hnet.reader.document.OpenProblem
import sh.hnet.reader.document.OriginalIncompleteException
import sh.hnet.reader.document.Paper
import sh.hnet.reader.document.guideTo
import sh.hnet.reader.document.openDocument
import sh.hnet.reader.document.opensProtectedFiles
import sh.hnet.reader.document.withoutExtension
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

    data class ShareFailed(val action: DocumentAction, val details: String) : ReadingMessage

    data class BookmarkFailed(val details: String) : ReadingMessage

    data object AnnotationsSaved : ReadingMessage

    /** The original is as it was, and so are the annotations. */
    data class AnnotationsNotSaved(val details: String) : ReadingMessage

    data class AnnotationNotChanged(val details: String) : ReadingMessage

    /** Annotations can't be added to a document whose structure is damaged. */
    data object NotAnnotatable : ReadingMessage

    /** The document's own address can't be passed on, a copy under [uri] can. */
    data class CopyForOthers(val uri: Uri, val action: DocumentAction) : ReadingMessage
}

/** What is asked before the first annotation (SPEC §6.12.5): of a file that can only be read, and of a signed one. */
enum class AnnotatingQuestion { READ_ONLY, SIGNED }

/** What the Details sheet shows (SPEC §6.11); what the file doesn't say is null. */
class DocumentDetails(val fileName: String?, val info: DocumentInfo, val pageCount: Int, val paper: List<String>?, val size: Long, val openedFrom: String?)

/** One document on the reading screen: opened once, kept through a turn; after the process was ended, opened again at the place it was at. */
class ReadingViewModel(private val app: ReaderApplication, address: Uri, private val handle: SavedStateHandle) : ViewModel() {
    /** Where the document is; another place once its annotations were saved in a copy. */
    var uri by mutableStateOf(handle.get<Uri>(ADDRESS) ?: address)
        private set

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

    /** What kind of document is open; until one is, the usual one. */
    val format: DocumentFormat get() = (state as? ReadingState.Ready)?.document?.format ?: DocumentFormat.PDF

    private var opening: Job? = null
    private var keeping: Job? = null

    // The open file, its fingerprint and its password; all three only in memory, until the screen is left
    private var file: DocumentFile? = null
    private var fingerprint: String? = null
    private var password: String? = null

    /** What is to be answered before annotations can be made. */
    var question by mutableStateOf<AnnotatingQuestion?>(null)
        private set

    /** What the annotations were asked for, until [question] is answered. */
    private var wanted: DocumentAnnotations.() -> Unit = {}

    /** The user has already chosen to change this signed document. */
    private var changesSigned = false

    /** The whole new document, of which only a part has reached the original (SPEC §6.12.6): kept until it is saved somewhere. */
    var unfinished by mutableStateOf<AnnotationFiles.NewDocument?>(null)
        private set

    /** Whether the annotations kept from an earlier time have been looked for. */
    private var isDraftRead by mutableStateOf(false)
    private var annotating: Job? = null

    /** What this screen's drafts are known by. */
    private val holder = Any()

    /** What the pages are drawn from is changed by one at a time: taking changed annotations off them, and saving. */
    private val renewing = Mutex()

    /** Copies being made from the open file. */
    private val copiers = HashSet<Job>()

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
     * The document was opened again from another app, at [address]. Usually it is the same file and the reader goes on where they were; but some apps hand over every attachment under one address, so another document there takes its place. One that couldn't be read gets a new chance.
     */
    fun openAgain(address: Uri = uri) {
        openedAgain++
        when (state) {
            is ReadingState.Opening -> if (address != uri) {
                moveTo(address)
                open()
            }
            is ReadingState.Failed -> {
                moveTo(address)
                open()
            }
            is ReadingState.Locked, is ReadingState.Ready -> {
                opening?.cancel()
                // A password being tried is asked for again
                if (state is ReadingState.Locked) state = ReadingState.Locked()
                opening = viewModelScope.launch { replaceIfAnother(address) }
            }
        }
    }

    private val isSaving: Boolean get() = (state as? ReadingState.Ready)?.document?.annotations?.isSaving == true

    private suspend fun replaceIfAnother(address: Uri) {
        // The file is being written to by this very screen, or by another one
        snapshotFlow { isSaving }.first { !it }
        val began = SystemClock.elapsedRealtime()
        val facts = app.files.facts(address)
        val recovered = app.annotations.recover(address)
        val file = recovered?.document?.file ?: try {
            app.files.open(address, facts.size) {}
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
        // Begun meanwhile: what was just opened is the document of before
        if (isSaving) {
            file.close()
            return replaceIfAnother(address)
        }
        moveTo(address)
        if (another == fingerprint) {
            file.close()
            // Its original may have been written whole this time
            if (recovered?.isUnfinished == false) unfinished = null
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
        if (recovered != null) {
            app.history.rewritten(recovered.from, another, isCopy = false)
            unfinished = recovered.document.takeIf { recovered.isUnfinished }
        }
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
                val recovered = app.annotations.recover(uri)
                val file = recovered?.document?.file ?: app.files.open(uri, facts.size) { progress -> viewModelScope.launch { if (state is ReadingState.Opening) state = ReadingState.Opening(progress) } }
                hold(file, null)
                fingerprint = app.files.fingerprint(file)
                if (recovered != null) {
                    app.history.rewritten(recovered.from, checkNotNull(fingerprint), isCopy = false)
                    unfinished = recovered.document.takeIf { recovered.isUnfinished }
                }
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
        question = null
        unfinished = null
        changesSigned = false
        isDraftRead = false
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
        // Saved as a file from there it is a PDF
        val printed = if (format == DocumentFormat.PDF) name else name.withoutExtension(listOf(format)) + DocumentFormat.PDF.extensions.first()
        return DocumentPrinter(app.files, file?.copy() ?: return null, format, password, printed, document.pageCount, app.appScope)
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
                    val source = openDocument(file, password)
                    try {
                        val count = source.pageCount
                        check(count > 0) { "The document has no pages" }
                        Triple(source, count, source.size(0))
                    } catch (e: Throwable) {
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
                    val document = DocumentState(source, guideTo(source.format, guided, password, app.appScope), count, first, place?.first?.takeIf { it.page < count }, place?.second?.takeIf { it < count }, app.engine, viewModelScope, dark == true, margins, began, app.texts)
                    state = ReadingState.Ready(document)
                    keepOpening(document)
                    keepPlacesOf(document)
                    followBookmarks()
                    followAnnotations(document)
                    viewModelScope.launch { learnPrintable(document) }
                } else {
                    app.engine.post { source.close() }
                }
                null
            } catch (e: Exception) {
                e
            } catch (e: OutOfMemoryError) {
                e
            }
        }
        currentCoroutineContext().ensureActive()
        if (refusal != null) state = refused(refusal, file, tried = password != null)
    }

    private suspend fun refused(error: Throwable, file: DocumentFile, tried: Boolean): ReadingState = when {
        // Said only of a password that is missing or wrong
        error is SecurityException -> if (opensProtectedFiles) ReadingState.Locked(((state as? ReadingState.Locked)?.refused ?: 0) + if (tried) 1 else 0) else ReadingState.Failed(OpenProblem.PASSWORD_UNSUPPORTED, error.describe())
        else -> ReadingState.Failed(withContext(Dispatchers.IO) { runCatching { OpenProblem.ofContent(file) }.getOrDefault(OpenProblem.OTHER) }, error.describe())
    }

    private fun leaveDocument() {
        keeping?.cancel()
        marking?.cancel()
        val last = annotating
        last?.cancel()
        fingerprint?.let {
            app.appScope.launch {
                // A draft may just be on its way to the disk
                last?.join()
                app.annotations.drafts.release(it, holder)
            }
        }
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

    // The annotations

    /** Keeps those not saved yet, and takes those changed off the pages, for as long as the document is open. Those kept from an earlier time come back at once. */
    private fun followAnnotations(document: DocumentState) {
        val annotations = document.annotations
        annotating?.cancel()
        annotating = viewModelScope.launch {
            takeTools(annotations)
            fingerprint?.let { app.annotations.drafts.open(it, holder) }?.takeIf { document.takesAnnotations }?.let { draft ->
                annotations.open(draft.toCopy || unfinished != null || !app.annotations.isWritable(uri), draft.edits)
            }
            isDraftRead = true
            launch {
                snapshotFlow { Draft(annotations.unsaved, annotations.toCopy).takeUnless { annotations.isSaving } }.filterNotNull().drop(1).collect { draft -> fingerprint?.let { app.annotations.drafts.keep(it, draft, holder) } }
            }
            snapshotFlow { annotations.toHide to annotations.hidden }.filter { (wanted, now) -> wanted != now }.collect { renewing.withLock { hide(document) } }
        }
    }

    /** The inks and looks used last. */
    private suspend fun takeTools(annotations: DocumentAnnotations) {
        annotations.ink = app.preferences.highlighter.first()
        annotations.penInk = app.preferences.pen.first()
        annotations.penWidth = app.preferences.penWidth.first()
        annotations.textLook = app.preferences.textLook.first()
    }

    /** Writes down a tool's ink or look for the next time. A full disk mustn't end the app in the middle of the work: the choice holds for this time then. */
    private fun remember(write: suspend Preferences.() -> Unit) {
        app.appScope.launch {
            try {
                app.preferences.write()
            } catch (_: IOException) {
                // It is on the screen already
            }
        }
    }

    private suspend fun hide(document: DocumentState) {
        val annotations = document.annotations
        val all = annotations.toHide
        val before = annotations.hidden
        if (all == before) return
        val file = file ?: return
        val pages = (all - before + (before - all)).mapTo(HashSet()) { it.page }
        try {
            if (all.isEmpty()) return document.renew(pages, null, { openDocument(file, password) }) { annotations.hidden = all }
            app.annotations.hiding(file, password, all.groupBy({ it.page }, { it.place ?: 0 }).mapValues { it.value.toSet() }).use { copy ->
                document.renew(pages, null, { openDocument(copy, password) }) { annotations.hidden = all }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            annotations.giveUp()
            sent.trySend(ReadingMessage.AnnotationNotChanged(e.describe()))
        }
    }

    /** Opens the frame of the annotations, unless something has to be asked before, and does [what] in it. */
    fun annotate(what: DocumentAnnotations.() -> Unit = {}) {
        val document = (state as? ReadingState.Ready)?.document ?: return
        if (document.annotations.isOpen) return document.annotations.what()
        viewModelScope.launch {
            // Settings may have been reset or restored since the document was opened
            takeTools(document.annotations)
            val question = when {
                !document.guide.canBeWritten() -> {
                    sent.trySend(ReadingMessage.NotAnnotatable)
                    return@launch
                }
                unfinished != null -> null
                !app.annotations.isWritable(uri) -> AnnotatingQuestion.READ_ONLY
                !changesSigned && document.guide.isSigned() -> AnnotatingQuestion.SIGNED
                else -> null
            }
            // Another document may have come meanwhile
            if ((state as? ReadingState.Ready)?.document !== document || document.annotations.isOpen) return@launch
            if (question == null) return@launch begin(document, toCopy = false, what)
            wanted = what
            this@ReadingViewModel.question = question
        }
    }

    /** The answer to [question]. */
    fun annotateIn(copy: Boolean) {
        question = null
        val document = (state as? ReadingState.Ready)?.document ?: return
        if (!copy) changesSigned = true
        begin(document, copy, wanted)
        wanted = {}
    }

    fun dropQuestion() {
        question = null
        wanted = {}
    }

    private fun begin(document: DocumentState, toCopy: Boolean, what: DocumentAnnotations.() -> Unit) {
        document.selection.clear()
        document.search.close()
        document.closeBeside()
        // An original that isn't whole takes no more
        document.annotations.open(toCopy || unfinished != null)
        document.annotations.what()
    }

    fun chooseInk(ink: Ink) {
        val annotations = (state as? ReadingState.Ready)?.document?.annotations
        when (ink) {
            is HighlighterInk -> {
                annotations?.ink = ink
                remember { setHighlighter(ink) }
            }
            is PenInk -> {
                annotations?.penInk = ink
                remember { setPen(ink) }
            }
        }
    }

    fun chooseWidth(width: PenWidth) {
        (state as? ReadingState.Ready)?.document?.annotations?.penWidth = width
        remember { setPenWidth(width) }
    }

    /** The look of the text being typed, and of those to come. */
    fun changeText(change: (TextLook) -> TextLook) {
        val annotations = (state as? ReadingState.Ready)?.document?.annotations ?: return
        annotations.changeText(change)
        val look = annotations.textLook
        remember { setTextLook(look) }
    }

    /** Back to reading; what hasn't been saved is gone. */
    fun leaveAnnotations() {
        val document = (state as? ReadingState.Ready)?.document ?: return
        val annotations = document.annotations
        if (annotations.isSaving) return
        annotations.close()
        fingerprint?.let { app.appScope.launch { app.annotations.drafts.forget(it, holder) } }
        viewModelScope.launch {
            renewing.withLock {
                val file = file ?: return@launch
                val pages = annotations.hidden.mapTo(HashSet()) { it.page }
                if (pages.isEmpty() || annotations.isOpen) return@launch
                try {
                    document.renew(pages, null, { openDocument(file, password) }) { annotations.hidden = emptySet() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // They are drawn over the pages, where they look the same; only a stamp the app can't draw is missing until the document is opened again
                }
            }
        }
    }

    /** Saves the annotations in the document, or with it in [target], a file the user has just named. Goes on when the screen is left. */
    fun saveAnnotations(target: Uri? = null) {
        viewModelScope.launch {
            var saved: Saved? = null
            try {
                // The picker can outlive the process, and then the document and its annotations are still being opened
                if (target != null) snapshotFlow { state is ReadingState.Failed || state is ReadingState.Ready && isDraftRead }.first { it }
                (state as? ReadingState.Ready)?.document?.annotations?.settle()
                saved = (state as? ReadingState.Ready)?.document?.takeIf { !it.annotations.isSaving && !it.annotations.edits.isEmpty }?.let(::toSave)
            } finally {
                if (saved == null && target != null) app.appScope.launch { app.files.discard(target) }
            }
            if (saved == null) return@launch
            val annotations = saved.document.annotations
            annotations.cancel()
            annotations.isSaving = true
            app.appScope.launch(Dispatchers.Main.immediate) {
                try {
                    saved.file.use { renewing.withLock { save(saved, target) } }
                } finally {
                    annotations.isSaving = false
                }
            }
        }
    }

    /** What is saved, as it was when that was asked for: another document may take its place on the screen meanwhile. [file] is a copy of its own. */
    private class Saved(val document: DocumentState, val file: DocumentFile, val fingerprint: String, val password: String?, val address: Uri, val unfinished: AnnotationFiles.NewDocument?)

    private fun toSave(document: DocumentState): Saved? {
        val fingerprint = fingerprint ?: return null
        return Saved(document, file?.copy() ?: return null, fingerprint, password, uri, unfinished)
    }

    /** First the whole new document is made, then it takes the place of the open one on the screen, and only then is anything written where the user has it. */
    private suspend fun save(saved: Saved, target: Uri?) {
        val document = saved.document
        val old = saved.file
        val from = saved.fingerprint
        val password = saved.password
        val annotations = document.annotations
        val steps = annotations.steps
        fun failed(error: Exception) {
            sent.trySend(ReadingMessage.AnnotationsNotSaved(error.describe()))
        }
        val (new, fingerprint) = try {
            // Annotations are known by their places in the file: in another one they would be others
            if (app.files.fingerprint(old) != from) throw IOException("The file has changed since it was opened")
            val new = app.annotations.make(old, password, document.pageCount, steps.now)
            new to app.files.fingerprint(new.file)
        } catch (e: Exception) {
            if (target != null) app.files.discard(target)
            return failed(e)
        }
        val pages = steps.now.pages + annotations.hidden.map { it.page }
        // The screen may have been left meanwhile: then there is nothing to show, and the document is saved for all that
        val isShown = try {
            show(document, new.file, password, pages) {
                annotations.drop()
                annotations.hidden = emptySet()
            }
            true
        } catch (e: Exception) {
            if (!document.isClosed) {
                app.annotations.done(new)
                new.file.close()
                if (target != null) app.files.discard(target)
                return failed(e)
            }
            false
        }
        // They read the file that is about to be written over
        copiers.toList().joinAll()
        var isWhole = true
        try {
            if (target == null) app.annotations.replace(saved.address, old, from, new) else app.annotations.saveCopy(target, old, saved.address, from, new, saved.unfinished)
        } catch (_: OriginalIncompleteException) {
            isWhole = false
        } catch (e: Exception) {
            if (target != null) app.files.discard(target)
            if (isShown && !document.isClosed) try {
                show(document, old, password, pages) { annotations.takeBack(steps) }
            } catch (_: Exception) {
                // What has gone from memory is all that is missing on the screen; what was done isn't lost
                annotations.takeBack(steps)
            }
            new.file.close()
            return failed(e)
        }
        app.annotations.drafts.forget(from, holder)
        app.history.rewritten(from, fingerprint, isCopy = target != null)
        if (document.isClosed || (state as? ReadingState.Ready)?.document !== document) return new.file.close()
        file?.close()
        file = new.file
        this.fingerprint = fingerprint
        kept = null
        changesSigned = false
        annotations.close()
        if (target != null) {
            moveTo(target)
            fileName = app.files.facts(target).name ?: fileName
        }
        unfinished = if (isWhole) null else new
        if (isWhole) sent.trySend(ReadingMessage.AnnotationsSaved)
        keepOpening(document)
        followBookmarks()
    }

    private suspend fun show(document: DocumentState, file: DocumentFile, password: String?, pages: Set<Int>, onShown: () -> Unit) {
        val guide = guideTo(document.format, file.copy(), password, app.appScope)
        try {
            document.renew(pages, guide, { openDocument(file, password) }, onShown)
        } catch (e: Throwable) {
            guide.close()
            throw e
        }
    }

    /** Saves the document whose original isn't whole in [target], and goes on with it there. */
    fun saveUnfinished(target: Uri) {
        viewModelScope.launch {
            // The picker can outlive the process here too
            snapshotFlow { state is ReadingState.Failed || state is ReadingState.Locked || state is ReadingState.Ready && isDraftRead }.first { it }
            val new = unfinished ?: return@launch app.files.discard(target)
            try {
                app.files.copy(new.file, target) {}
                // It is the only whole one
                app.files.requireWhole(target, new.file.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sent.trySend(ReadingMessage.CopyFailed(e.describe()))
                return@launch
            }
            app.annotations.done(new)
            unfinished = null
            moveTo(target)
            fileName = app.files.facts(target).name ?: fileName
            sent.trySend(ReadingMessage.CopySaved)
            (state as? ReadingState.Ready)?.let { keepOpening(it.document) }
        }
    }

    private fun moveTo(address: Uri) {
        uri = address
        handle[ADDRESS] = address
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
        copiers += copy.job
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
            copiers -= copy.job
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
            val job = currentCoroutineContext().job
            copiers += job
            try {
                file.use {
                    sent.trySend(
                        try {
                            ReadingMessage.CopyForOthers(app.files.forOtherApps(it, fileName.orEmpty(), format), action)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ReadingMessage.ShareFailed(action, e.describe())
                        }
                    )
                }
            } finally {
                copiers -= job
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
        private const val ADDRESS = "address"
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
        fun withoutExtension(name: String): String = name.withoutExtension(DocumentFormat.entries).ifBlank { name }
    }
}
