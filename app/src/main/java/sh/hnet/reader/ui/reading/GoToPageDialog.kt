package sh.hnet.reader.ui.reading

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.flow.drop
import sh.hnet.reader.R
import sh.hnet.reader.ui.components.DialogConfirmButton
import sh.hnet.reader.ui.components.DialogDismissButton

/** Asks for a page's number (SPEC §6.3.2). [current] and what [onGo] is told are counted from 0. */
@Composable
fun GoToPageDialog(current: Int, count: Int, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    val now = (current + 1).toString()
    val field = rememberTextFieldState(now, TextRange(0, now.length))
    var outside by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val go = {
        val page = field.text.toString().toIntOrNull()
        if (page != null && page in 1..count) onGo(page - 1) else outside = field.text.isNotEmpty()
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The error is about the number that was tried, not about the one being typed
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.drop(1).collect { outside = false } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.title_go_to_page)) },
        text = {
            OutlinedTextField(
                state = field,
                label = { Text(stringResource(R.string.hint_page_range, count)) },
                isError = outside,
                supportingText = if (outside) {
                    { Text(stringResource(R.string.error_page_range, count)) }
                } else null,
                inputTransformation = InputTransformation { if (!asCharSequence().all { it in '0'..'9' } || length > MOST_DIGITS) revertAllChanges() },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                onKeyboardAction = { go() },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        dismissButton = { DialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.button_cancel)) } },
        confirmButton = { DialogConfirmButton(onClick = go) { Text(stringResource(R.string.button_go)) } },
    )
}

/** Enough for any document, and never too large for an Int. */
private const val MOST_DIGITS = 7