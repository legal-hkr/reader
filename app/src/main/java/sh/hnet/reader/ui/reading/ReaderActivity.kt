package sh.hnet.reader.ui.reading

import android.app.ActivityManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.ui.theme.ReaderTheme

/**
 * A file opened from another app (SPEC §3.2, §3.3): an entry of its own in the system's Recents, under the file's name, so that Back returns to the app the file came from. The system brings the same entry back when the same file is opened again.
 */
class ReaderActivity : ComponentActivity() {
    private val model by viewModels<ReadingViewModel> { ReadingViewModel.factory(application as ReaderApplication, requireNotNull(intent.data)) }

    // Dark theme or the language switched in place (configChanges has uiMode and locale): the system bars' icons follow the mode again
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (intent.data == null) {
            finish()
            return
        }
        setContent {
            ReaderTheme {
                val name = model.name
                LaunchedEffect(name) { if (name != null) setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(name).build()) }
                ReadingScreen(model, onClose = ::finish)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The same address by the system's rule of documents; its access is new, though
        if (intent.data == this.intent.data) model.openAgain()
    }
}
