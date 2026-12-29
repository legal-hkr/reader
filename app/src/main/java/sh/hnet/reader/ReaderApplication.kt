package sh.hnet.reader

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import sh.hnet.reader.backup.BackupManager
import sh.hnet.reader.data.DocumentRecord
import sh.hnet.reader.data.History
import sh.hnet.reader.data.Removed
import sh.hnet.reader.document.AnnotationFiles
import sh.hnet.reader.document.FileAccess
import sh.hnet.reader.document.Previews
import sh.hnet.reader.document.TextSetter
import sh.hnet.reader.pages.PageEngine

class ReaderApplication : Application() {
    /** Work that outlives a screen; lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob())

    val preferences: Preferences by lazy { Preferences(this) }

    val files: FileAccess by lazy { FileAccess(this) }

    val texts: TextSetter by lazy { TextSetter(this) }

    val annotations: AnnotationFiles by lazy { AnnotationFiles(this, files, texts) }

    val history: History by lazy { History(this, preferences) }

    /** The history, followed from the first look on: a document closed after hours of reading fades out over a start screen that is up to date from its first frame. Null until it is read. */
    val entries: StateFlow<List<DocumentRecord>?> by lazy { history.entries.stateIn(appScope, SharingStarted.Lazily, null) }

    /** Whether documents are remembered, known at once in the same way. */
    val historyOn: StateFlow<Boolean?> by lazy { preferences.history.stateIn(appScope, SharingStarted.Lazily, null) }

    /** Whether pages are dark unless a document has its own choice, known at once in the same way. */
    val darkPages: StateFlow<Boolean?> by lazy { preferences.darkPages.stateIn(appScope, SharingStarted.Lazily, null) }

    /** Whether one page is shown at a time unless a document has its own choice, known at once in the same way. */
    val singlePage: StateFlow<Boolean?> by lazy { preferences.singlePage.stateIn(appScope, SharingStarted.Lazily, null) }

    private val lazyPreviews = lazy { Previews(files, engine) }
    val previews: Previews by lazyPreviews

    val backup: BackupManager by lazy { BackupManager(this, getSharedPreferences("backup_stamps", MODE_PRIVATE)) }

    private val lazyEngine = lazy {
        // A quarter of the memory an app gets on this phone (SPEC §5.1)
        PageEngine(getSystemService(ActivityManager::class.java).memoryClass * (1L shl 20) / 4)
    }

    /** Draws the pages of every open document. */
    val engine: PageEngine by lazyEngine

    /** Undo isn't offered any more, or never was: of the documents remembered nothing stays, not even the copies made for other apps. */
    suspend fun forgetAll(removed: Removed) {
        history.forget(removed)
        files.dropCopies()
    }

    override fun onCreate() {
        super.onCreate()
        files.clean()
        annotations.clean()
        // Accesses an earlier process had no time to give back, also when no document is opened this time (LOGIKA §5a, H4)
        appScope.launch { history.prepare() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN && lazyEngine.isInitialized()) engine.trim()
        if (level >= TRIM_MEMORY_UI_HIDDEN) appScope.launch { files.dropOldCopies() }
        if (level >= TRIM_MEMORY_BACKGROUND && lazyPreviews.isInitialized()) previews.clear()
    }
}
