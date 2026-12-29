package sh.hnet.reader.ui.start

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.data.Removed
import sh.hnet.reader.ui.components.ConfirmDestructiveDialog
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.components.formatCount
import sh.hnet.reader.ui.reading.ReaderActivity
import sh.hnet.reader.ui.reading.describe

/** Takes something out of the history at once and offers Undo. The access to the files is given back when the snackbar has gone (SPEC §6.1.2). */
private fun Messages.withUndo(app: ReaderApplication, message: String, take: suspend () -> Removed, forget: suspend (Removed) -> Unit, putBack: suspend (Removed) -> Unit) = scope.launch {
    // Neither this nor what follows is left half way when the screen goes
    val removal = app.appScope.async { take() }
    var undone = false
    try {
        removal.await()
        undone = say(message, app.getString(R.string.button_undo))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fail(app.getString(R.string.error_history), e.describe())
    } finally {
        app.appScope.launch {
            val removed = runCatching { removal.await() }.getOrNull() ?: return@launch
            if (undone) putBack(removed) else forget(removed)
        }
    }
}

fun Messages.removeWithUndo(app: ReaderApplication, fingerprint: String) = withUndo(app, app.getString(R.string.msg_removed_from_history), { app.history.remove(fingerprint) }, app.history::forget) { app.history.undo(it) }

fun Messages.turnOffWithUndo(app: ReaderApplication) = withUndo(app, app.getString(R.string.msg_history_turned_off), {
    app.previews.clear()
    app.history.turnOff()
}, app::forgetAll) {
    attempt(app, R.string.error_history) {
        app.history.turnOn()
        app.history.undo(it)
    }
}

/** Does what must be done whether the page stays or not, and says when it couldn't be. */
suspend fun Messages.attempt(app: ReaderApplication, @StringRes error: Int, block: suspend () -> Unit) {
    try {
        app.appScope.async { block() }.await()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fail(app.getString(error), e.describe())
    }
}

/** "Clear history?" (SPEC §6.1.3), on the start screen and in Settings. [count]: the documents in the list. */
@Composable
fun ClearHistoryDialog(app: ReaderApplication, messages: Messages, count: Int, onDismiss: () -> Unit) {
    ConfirmDestructiveDialog(
        icon = R.drawable.ic_delete,
        title = stringResource(R.string.title_clear_history),
        text = AnnotatedString(stringResource(R.string.msg_clear_history, formatCount(count))),
        confirmLabel = stringResource(R.string.button_clear),
        onConfirm = {
            onDismiss()
            app.previews.clear()
            messages.scope.launch { messages.attempt(app, R.string.error_history) {
                    app.history.clear()
                    app.files.dropCopies()
                }
            }
        },
        onDismiss = onDismiss,
    )
}

/** Goes to the document's own entry in the system's Recents, when another app has opened it there and it is still open (SPEC §3.3). It is told that it was asked for again, as by that app. */
fun Context.bringForward(document: Uri): Boolean {
    val open = getSystemService(ActivityManager::class.java).appTasks.any { task ->
        try {
            val intent = task.taskInfo?.baseIntent
            intent?.data == document && intent.component?.className == ReaderActivity::class.java.name
        } catch (_: IllegalArgumentException) {
            // Closed just now
            false
        }
    }
    if (open) startActivity(ReaderActivity.intent(this, document))
    return open
}
