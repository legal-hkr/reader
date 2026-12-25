package sh.hnet.reader.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the app's shell says for its pages: messages outlive the page they come from, and so do an error's details, which Show opens wherever the user is by then. */
@Stable
class Messages(private val snackbars: SnackbarHostState, val scope: CoroutineScope, private val error: MutableState<ErrorDetails?>, private val show: String) {
    /** In place of the message that shows; returns whether [action] was tapped. */
    suspend fun say(message: String, action: String? = null): Boolean {
        snackbars.currentSnackbarData?.dismiss()
        return snackbars.showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed
    }

    fun fail(message: String, details: String) {
        scope.launch { if (say(message, show)) error.value = ErrorDetails(message, details) }
    }
}
