package sh.hnet.reader.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import sh.hnet.reader.R

/**
 * Confirmation of something that can't be undone: the icon in the error color, Cancel, then the
 * verb in the error color, last. [onConfirm] does the work and closes the dialog.
 */
@Composable
fun ConfirmDestructiveDialog(
    @DrawableRes icon: Int,
    title: AnnotatedString,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    text: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(title) },
        text = text,
        dismissButton = { DialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.button_cancel)) } },
        confirmButton = { DialogConfirmButton(onClick = onConfirm, destructive = true) { Text(confirmLabel) } },
    )
}

/**
 * A dialog's confirming action as Android's own dialogs draw it since M3 Expressive (the owner, 27 Nov 2026: instead of text buttons; decisions-m3 item 6): a filled pill in primary, or in error / onError for a [destructive] one (as the in-call End). The component's default 40 dp: a dialog's buttons are not full-width ones.
 */
@Composable
fun DialogConfirmButton(onClick: () -> Unit, enabled: Boolean = true, destructive: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
        content = content,
    )
}

/** A dialog's dismissing or second action (Cancel, Close): an outlined pill, beside [DialogConfirmButton] (the owner, 27 Nov 2026). */
@Composable
fun DialogDismissButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, content = content)
}

/** [ConfirmDestructiveDialog] with a plain title and one paragraph of text. */
@Composable
fun ConfirmDestructiveDialog(
    @DrawableRes icon: Int,
    title: String,
    text: AnnotatedString,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) = ConfirmDestructiveDialog(icon, AnnotatedString(title), confirmLabel, onConfirm, onDismiss) { Text(text) }

/**
 * A page's single destructive action (Remove folder, Clear queue, Restore defaults): a full-width
 * outlined button in the error color (owner's decision); it opens a [ConfirmDestructiveDialog] or
 * offers Undo in a snackbar.
 */
@Composable
fun DestructiveButton(text: String, @DrawableRes icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        // At least 56 dp, as the family's other full-width buttons (the owner, 27 Nov 2026): M3's default 40 dp made it much lower than them
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text, modifier = Modifier.padding(start = 8.dp))
    }
}
