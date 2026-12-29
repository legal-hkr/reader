package sh.hnet.reader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.ui.components.DestructiveButton
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.components.SettingsGroup
import sh.hnet.reader.ui.components.SettingsPage
import sh.hnet.reader.ui.components.SettingsSwitchRow
import sh.hnet.reader.ui.start.ClearHistoryDialog
import sh.hnet.reader.ui.start.attempt
import sh.hnet.reader.ui.start.turnOffWithUndo

/** Settings › History (SPEC §6.13.3): one switch for the list, the reading places and the bookmarks. Turning it off clears them all. */
@Composable
fun HistorySettingsScreen(onBack: () -> Unit, messages: Messages) {
    val app = LocalContext.current.applicationContext as ReaderApplication
    val history by app.preferences.history.collectAsStateWithLifecycle(null)
    val entries by app.entries.collectAsStateWithLifecycle()
    var clearing by rememberSaveable { mutableStateOf(false) }
    SettingsPage(title = stringResource(R.string.title_settings_history), onBack = onBack) {
        val on = history ?: return@SettingsPage
        SettingsGroup {
            row { shapes ->
                SettingsSwitchRow(shapes, R.drawable.ic_history, stringResource(R.string.label_remember_documents), on, onCheckedChange = { turnOn ->
                    if (turnOn) messages.scope.launch { messages.attempt(app, R.string.error_history) { app.history.turnOn() } } else messages.turnOffWithUndo(app)
                }, supporting = stringResource(R.string.desc_remember_documents))
            }
        }
        if (on) DestructiveButton(stringResource(R.string.button_clear_history), R.drawable.ic_delete, { clearing = true })
    }
    if (clearing) ClearHistoryDialog(app, messages, entries.orEmpty().size) { clearing = false }
}
