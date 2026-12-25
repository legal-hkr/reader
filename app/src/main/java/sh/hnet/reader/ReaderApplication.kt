package sh.hnet.reader

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import sh.hnet.reader.backup.BackupManager
import sh.hnet.reader.data.DocumentRecord
import sh.hnet.reader.data.History
import sh.hnet.reader.document.FileAccess
import sh.hnet.reader.document.Previews
import sh.hnet.reader.pages.PageEngine

class ReaderApplication : Application() {
    /** Work that outlives a screen; lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob())

    val preferences: Preferences by lazy { Preferences(this) }

    val files: FileAccess by lazy { FileAccess(this) }

    val history: History by lazy { History(this, preferences) }

    /** The history as it was last seen, so that the start screen has it at once when it comes back; null until it is read. */
    val entries: StateFlow<List<DocumentRecord>?> by lazy { history.entries.stateIn(appScope, SharingStarted.WhileSubscribed(5_000), null) }

    private val lazyPreviews = lazy { Previews(files, engine) }
    val previews: Previews by lazyPreviews

    val backup: BackupManager by lazy { BackupManager(this, getSharedPreferences("backup_stamps", MODE_PRIVATE)) }

    private val lazyEngine = lazy {
        // A quarter of the memory an app gets on this phone (SPEC §5.1)
        PageEngine(getSystemService(ActivityManager::class.java).memoryClass * (1L shl 20) / 4)
    }

    /** Draws the pages of every open document. */
    val engine: PageEngine by lazyEngine

    override fun onCreate() {
        super.onCreate()
        files.clean()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN && lazyEngine.isInitialized()) engine.trim()
        if (level >= TRIM_MEMORY_BACKGROUND && lazyPreviews.isInitialized()) previews.clear()
    }
}
