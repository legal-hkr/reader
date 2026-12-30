package sh.hnet.reader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sh.hnet.reader.BuildConfig
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.ui.components.SettingsGroup
import sh.hnet.reader.ui.components.SettingsNavigationRow
import sh.hnet.reader.ui.components.SettingsPage
import sh.hnet.reader.ui.components.formatCount

/** The Settings root (opened from the home, so with Back), grouped as the family's: the app's own rows, App (language), Data (backup, reset), then About on its own. */
@Composable
fun SettingsRootScreen(onBack: () -> Unit, onOpenReading: () -> Unit, onOpenHistory: () -> Unit, onOpenLanguage: () -> Unit, onOpenBackup: () -> Unit, onOpenReset: () -> Unit, onOpenAbout: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    val singlePage by app.preferences.singlePage.collectAsStateWithLifecycle(false)
    val darkPages by app.preferences.darkPages.collectAsStateWithLifecycle(false)
    val screenOn by app.preferences.screenOn.collectAsStateWithLifecycle(true)
    val history by app.preferences.history.collectAsStateWithLifecycle(true)
    val entries by app.entries.collectAsStateWithLifecycle()
    val version = BuildConfig.VERSION_NAME.removePrefix("v")
    val language = appLanguages.firstOrNull { it.tag == currentLanguageTag(context) } ?: appLanguages.first()
    SettingsPage(title = stringResource(R.string.title_settings), onBack = onBack) {
        SettingsGroup {
            row { shapes ->
                val reading = listOfNotNull(stringResource(if (singlePage) R.string.desc_reading_single else R.string.desc_reading_continuous), if (darkPages) stringResource(R.string.desc_reading_dark) else null, if (screenOn) stringResource(R.string.desc_reading_screen_on) else null).joinToString(stringResource(R.string.separator_parts))
                SettingsNavigationRow(shapes, R.drawable.ic_menu_book, stringResource(R.string.title_settings_reading), reading, onClick = onOpenReading)
            }
            row { shapes ->
                val state = if (history) stringResource(R.string.desc_history, formatCount(entries.orEmpty().size)) else stringResource(R.string.desc_history_off)
                SettingsNavigationRow(shapes, R.drawable.ic_history, stringResource(R.string.title_settings_history), state, onClick = onOpenHistory)
            }
        }
        SettingsGroup(stringResource(R.string.title_settings_group_app)) {
            row { shapes ->
                SettingsNavigationRow(shapes, R.drawable.ic_translate, stringResource(R.string.title_settings_language), stringResource(language.name), onClick = onOpenLanguage)
            }
        }
        SettingsGroup(stringResource(R.string.title_settings_group_data)) {
            row { shapes ->
                SettingsNavigationRow(shapes, R.drawable.ic_settings_backup_restore, stringResource(R.string.title_backup), stringResource(R.string.desc_backup_row), onClick = onOpenBackup)
            }
            row { shapes ->
                SettingsNavigationRow(shapes, R.drawable.ic_restart_alt, stringResource(R.string.title_settings_reset), stringResource(R.string.desc_settings_reset_row), onClick = onOpenReset)
            }
        }
        SettingsGroup {
            row { shapes ->
                SettingsNavigationRow(shapes, R.drawable.ic_info, stringResource(R.string.title_settings_about), stringResource(R.string.label_version_value, version), onClick = onOpenAbout)
            }
        }
    }
}
