package sh.hnet.reader.ui.reading

import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.document.FileFacts
import sh.hnet.reader.document.openPdf
import sh.hnet.reader.pages.Place

/** What the reading screen shows. */
sealed interface ReadingState {
    /** [progress] from 0 to 1 while a file that comes only as a stream is read, null when it isn't known. */
    data class Opening(val progress: Float? = null) : ReadingState

    /** [details]: what the system said. */
    data class Failed(val details: String) : ReadingState

    class Ready(val document: DocumentState) : ReadingState
}

/** One document on the reading screen: opened once, kept through a turn; after the process was ended, opened again at the place it was at. */
class ReadingViewModel(private val app: ReaderApplication, private val uri: Uri, private val handle: SavedStateHandle) : ViewModel() {
    var state by mutableStateOf<ReadingState>(ReadingState.Opening())
        private set

    /** The file's name without its extension; null until the app that gives it has answered. */
    var name by mutableStateOf<String?>(null)
        private set

    /** The bars show until a tap on the page hides them, and come back only with the next one (SPEC §6.2.3). */
    var barsShown by mutableStateOf(handle[BARS] ?: true)
        private set

    private var opening: Job? = null
    private var fingerprint: String? = null

    /** The place to open the document at, from before the process was ended. */
    private var saved: Place? = handle.get<Bundle>(PLACE)?.takeIf { it.containsKey(PAGE) }?.let { Place(it.getInt(PAGE), it.getDouble(DOWN), it.getDouble(ACROSS), it.getDouble(ZOOM)) }

    init {
        // Asked for only when the system saves the screen
        handle.setSavedStateProvider(PLACE) {
            val place = (state as? ReadingState.Ready)?.document?.place() ?: saved
            Bundle().apply {
                if (place != null) {
                    putInt(PAGE, place.page)
                    putDouble(DOWN, place.down)
                    putDouble(ACROSS, place.across)
                    putDouble(ZOOM, place.zoom)
                }
            }
        }
        open()
    }

    fun toggleBars() {
        barsShown = !barsShown
        handle[BARS] = barsShown
    }

    /**
     * The same address was opened again from another app. Usually it is the same file and the reader goes on where they were; but some apps hand over every attachment under one address, so another document there takes its place. One that couldn't be read gets a new chance.
     */
    fun openAgain() {
        when (state) {
            is ReadingState.Opening -> Unit
            is ReadingState.Failed -> open()
            is ReadingState.Ready -> {
                opening?.cancel()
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
        if (closingOnFailure(file) { app.files.fingerprint(file) } == fingerprint) {
            file.close()
            return
        }
        (state as? ReadingState.Ready)?.document?.close()
        state = ReadingState.Opening()
        saved = null
        // Every document opens with the bars (SPEC §6.2.3)
        if (!barsShown) toggleBars()
        showing { show(facts, file, began) }
    }

    private fun open() {
        opening?.cancel()
        state = ReadingState.Opening()
        opening = viewModelScope.launch {
            val began = SystemClock.elapsedRealtime()
            showing {
                val facts = app.files.facts(uri)
                name = facts.name?.let(::withoutExtension)
                show(facts, app.files.open(uri, facts.size) { progress -> viewModelScope.launch { if (state is ReadingState.Opening) state = ReadingState.Opening(progress) } }, began)
            }
        }
    }

    private inline fun showing(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state = ReadingState.Failed(e.describe())
        }
    }

    private inline fun <T> closingOnFailure(file: ParcelFileDescriptor, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        file.close()
        throw e
    }

    /** Takes [file] over: it is closed with the document, or here when there is none. */
    private suspend fun show(facts: FileFacts, file: ParcelFileDescriptor, began: Long) {
        name = facts.name?.let(::withoutExtension)
        fingerprint = closingOnFailure(file) { app.files.fingerprint(file) }
        val screen = currentCoroutineContext().job
        // Not left half way: a document opened for a screen that has just gone still has to be closed
        withContext(NonCancellable) {
            val (source, count, first) = app.engine.run {
                val source = openPdf(file)
                try {
                    val count = source.pageCount
                    check(count > 0) { "The document has no pages" }
                    Triple(source, count, source.size(0))
                } catch (e: Exception) {
                    source.close()
                    throw e
                }
            }
            if (screen.isActive) state = ReadingState.Ready(DocumentState(source, count, first, saved, app.engine, viewModelScope, began)) else app.engine.post { source.close() }
        }
    }

    override fun onCleared() {
        (state as? ReadingState.Ready)?.document?.close()
    }

    companion object {
        private const val BARS = "bars"
        private const val PLACE = "place"
        private const val PAGE = "page"
        private const val DOWN = "down"
        private const val ACROSS = "across"
        private const val ZOOM = "zoom"

        fun factory(app: ReaderApplication, uri: Uri) = viewModelFactory {
            initializer { ReadingViewModel(app, uri, createSavedStateHandle()) }
        }

        /** "Report 1.2.pdf" is "Report 1.2", and so is "Report 1.2": some apps give the name without the extension, and what follows its last dot isn't one. */
        fun withoutExtension(name: String): String = if (name.endsWith(".pdf", ignoreCase = true)) name.dropLast(4).ifBlank { name } else name
    }
}
