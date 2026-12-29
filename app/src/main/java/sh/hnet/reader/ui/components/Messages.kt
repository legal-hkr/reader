package sh.hnet.reader.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import kotlinx.coroutines.CoroutineScope

/** Shows a message in place of the one that shows; returns whether [action] was tapped. */
suspend fun SnackbarHostState.say(message: String, action: String? = null): Boolean {
    currentSnackbarData?.dismiss()
    return showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed
}

/** What the app's shell says for its pages: messages outlive the page they come from, and so do an error's details, which Show opens wherever the user is by then. */
@Stable
class Messages(private val snackbars: SnackbarHostState, val scope: CoroutineScope, private val error: MutableState<ErrorDetails?>, private val show: String) {
    /** In place of the message that shows; returns whether [action] was tapped. */
    suspend fun say(message: String, action: String? = null): Boolean = snackbars.say(message, action)

    fun fail(message: String, details: String) {
        scope.reportFailure(snackbars, message, details, show) { error.value = it }
    }
}
