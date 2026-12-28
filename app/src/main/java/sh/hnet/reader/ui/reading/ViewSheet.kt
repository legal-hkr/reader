@file:OptIn(ExperimentalMaterial3Api::class)

package sh.hnet.reader.ui.reading

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sh.hnet.reader.R
import sh.hnet.reader.ui.components.ConnectedChoice
import sh.hnet.reader.ui.components.SettingsGroup
import sh.hnet.reader.ui.components.SettingsNote
import sh.hnet.reader.ui.components.SettingsSwitchRow
import sh.hnet.reader.ui.components.settingsRowColors

/** How the pages of this document look (SPEC §6.2.6). Without a scrim: the page is to be seen as it changes. [onSingle]: null for a document of one page, which has nothing to choose. [cropped]: whether the margins are; [croppable]: whether there are any, null while the pages are still being looked at; [gain]: how much larger the text is with that, in percent. */
@Composable
fun ViewSheet(single: Boolean, onSingle: ((Boolean) -> Unit)?, dark: Boolean, onDark: (Boolean) -> Unit, cropped: Boolean, croppable: Boolean?, gain: Int, onCrop: (Boolean) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        scrimColor = Color.Transparent,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.title_view), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp).semantics { heading() })
            if (onSingle != null) ConnectedChoice(viewChoices(), single, onChoose = onSingle)
            SettingsGroup {
                row { shapes -> SettingsSwitchRow(shapes, R.drawable.ic_dark_mode, stringResource(R.string.label_dark_pages), dark, onDark, supporting = stringResource(R.string.desc_dark_pages), colors = settingsRowColors(MaterialTheme.colorScheme.surfaceContainerHighest)) }
                row { shapes ->
                    val result = when (croppable) {
                        null -> stringResource(R.string.desc_checking_margins)
                        true -> stringResource(R.string.desc_cut_margins, gain)
                        false -> stringResource(R.string.desc_no_margins)
                    }
                    SettingsSwitchRow(shapes, R.drawable.ic_crop, stringResource(R.string.label_cut_margins), cropped, onCrop, supporting = result, enabled = croppable == true, colors = settingsRowColors(MaterialTheme.colorScheme.surfaceContainerHighest))
                }
            }
            SettingsNote(stringResource(R.string.desc_view_scope))
        }
    }
}

/** The two views, each with whether it shows one page at a time. */
@Composable
fun viewChoices(): List<Pair<Boolean, String>> = listOf(false to stringResource(R.string.label_view_continuous), true to stringResource(R.string.label_view_single))
