package sh.hnet.reader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import sh.hnet.reader.Preferences
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.document.opensProtectedFiles
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.components.SettingsGroup
import sh.hnet.reader.ui.components.SettingsNote
import sh.hnet.reader.ui.components.SettingsPage
import sh.hnet.reader.ui.components.SettingsSliderRow
import sh.hnet.reader.ui.components.SettingsSwitchRow
import sh.hnet.reader.ui.start.attempt

/** Settings › Reading (SPEC §6.13.2). The view and the volume keys come with their stages. */
@Composable
fun ReadingSettingsScreen(onBack: () -> Unit, messages: Messages) {
    val app = LocalContext.current.applicationContext as ReaderApplication
    val darkPages by app.preferences.darkPages.collectAsStateWithLifecycle(null)
    val screenOn by app.preferences.screenOn.collectAsStateWithLifecycle(null)
    val screenOnMinutes by app.preferences.screenOnMinutes.collectAsStateWithLifecycle(null)
    SettingsPage(title = stringResource(R.string.title_settings_reading), onBack = onBack) {
        // Not before it is read, or the switch would turn by itself
        val dark = darkPages ?: return@SettingsPage
        val on = screenOn ?: return@SettingsPage
        val minutes = screenOnMinutes ?: return@SettingsPage
        SettingsGroup {
            row { shapes ->
                SettingsSwitchRow(shapes, R.drawable.ic_dark_mode, stringResource(R.string.label_dark_pages), dark, onCheckedChange = { messages.scope.launch { messages.attempt(app, R.string.error_setting_not_saved) { app.preferences.setDarkPages(it) } } }, supporting = stringResource(R.string.desc_dark_pages_all))
            }
        }
        SettingsGroup {
            row { shapes ->
                SettingsSwitchRow(shapes, R.drawable.ic_light_mode, stringResource(R.string.label_screen_on), on, onCheckedChange = { messages.scope.launch { messages.attempt(app, R.string.error_setting_not_saved) { app.preferences.setScreenOn(it) } } }, supporting = stringResource(R.string.desc_screen_on))
            }
            if (on) row { shapes ->
                val range = Preferences.SCREEN_ON_RANGE
                SettingsSliderRow(
                    shapes,
                    stringResource(R.string.label_screen_on_time),
                    minutes.toFloat(),
                    range.first.toFloat()..range.last.toFloat(),
                    steps = range.last - range.first - 1,
                    valueText = { stringResource(R.string.value_minutes, it.roundToInt()) },
                    onChange = { messages.scope.launch { messages.attempt(app, R.string.error_setting_not_saved) { app.preferences.setScreenOnMinutes(it.roundToInt()) } } },
                )
            }
        }
        // The one place that says what is missing on an Android 14 without the newer component
        if (!opensProtectedFiles) SettingsNote(stringResource(R.string.desc_old_component) + " " + stringResource(R.string.desc_old_component_text))
    }
}
