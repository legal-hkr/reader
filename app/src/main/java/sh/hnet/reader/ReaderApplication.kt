package sh.hnet.reader

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import sh.hnet.reader.data.ReadingPlaces
import sh.hnet.reader.document.FileAccess
import sh.hnet.reader.pages.PageEngine

class ReaderApplication : Application() {
    /** Work that outlives a screen; lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob())

    val preferences: Preferences by lazy { Preferences(this) }

    val files: FileAccess by lazy { FileAccess(this) }

    val places: ReadingPlaces by lazy { ReadingPlaces(this) }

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
    }
}
