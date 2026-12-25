package sh.hnet.reader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.document.opensProtectedFiles
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.components.SettingsGroup
import sh.hnet.reader.ui.components.SettingsNote
import sh.hnet.reader.ui.components.SettingsPage
import sh.hnet.reader.ui.components.SettingsSwitchRow
import sh.hnet.reader.ui.start.attempt

/** Settings › Reading (SPEC §6.13.2). The view, dark pages and the volume keys come with their stages. */
@Composable
fun ReadingSettingsScreen(onBack: () -> Unit, messages: Messages) {
    val app = LocalContext.current.applicationContext as ReaderApplication
    val screenOn by app.preferences.screenOn.collectAsStateWithLifecycle(null)
    SettingsPage(title = stringResource(R.string.title_settings_reading), onBack = onBack) {
        // Not before it is read, or the switch would turn by itself
        val on = screenOn ?: return@SettingsPage
        SettingsGroup {
            row { shapes ->
                SettingsSwitchRow(shapes, R.drawable.ic_light_mode, stringResource(R.string.label_screen_on), on, onCheckedChange = { messages.scope.launch { messages.attempt(app, R.string.error_setting_not_saved) { app.preferences.setScreenOn(it) } } }, supporting = stringResource(R.string.desc_screen_on))
            }
        }
        // The one place that says what is missing on an Android 14 without the newer component
        if (!opensProtectedFiles) SettingsNote(stringResource(R.string.desc_old_component))
    }
}
