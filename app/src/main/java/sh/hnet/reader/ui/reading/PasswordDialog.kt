package sh.hnet.reader.ui.reading

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.drop
import sh.hnet.reader.R
import sh.hnet.reader.ui.components.DialogConfirmButton
import sh.hnet.reader.ui.components.DialogDismissButton
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.boldNamesResource

/** Asks for the document's password (SPEC §6.7). Stays open while one is tried; a wrong one is said in the field, with the text selected for another try. */
@Composable
fun PasswordDialog(name: String, state: ReadingState.Locked, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    // Not rememberTextFieldState: that one writes the text into the saved state, and a password never leaves the memory
    val field = remember { TextFieldState() }
    var visible by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val open = { if (field.text.isNotEmpty() && !state.checking) onOpen(field.text.toString()) }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(state.refused) {
        wrong = state.refused > 0
        if (wrong) field.edit { selectAll() }
    }
    // The error is about the password that was tried, not about the one being typed
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.drop(1).collect { wrong = false } }

    AlertDialog(
        onDismissRequest = onDismiss,
        // Beside the dialog there is nothing to go back to: a slip of the finger would close the document
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.title_password)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (name.isNotEmpty()) Text(boldNamesResource(R.string.msg_password, name))
                OutlinedSecureTextField(
                    state = field,
                    label = { Text(stringResource(R.string.hint_password)) },
                    isError = wrong,
                    supportingText = if (wrong) {
                        { Text(stringResource(R.string.error_wrong_password)) }
                    } else null,
                    textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                    trailingIcon = {
                        if (visible) TooltipIconButton(R.drawable.ic_visibility_off, stringResource(R.string.content_description_hide_password), { visible = false })
                        else TooltipIconButton(R.drawable.ic_visibility, stringResource(R.string.content_description_show_password), { visible = true })
                    },
                    onKeyboardAction = { open() },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        },
        dismissButton = { DialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.button_cancel)) } },
        confirmButton = { DialogConfirmButton(onClick = open, enabled = field.text.isNotEmpty() && !state.checking) { Text(stringResource(R.string.button_open)) } },
    )
}
