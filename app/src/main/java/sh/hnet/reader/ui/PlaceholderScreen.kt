@file:OptIn(ExperimentalMaterial3Api::class)

package sh.hnet.reader.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sh.hnet.reader.R
import sh.hnet.reader.document.DOCUMENT_TYPES
import sh.hnet.reader.ui.components.EmptyState
import sh.hnet.reader.ui.components.MainActionButton
import sh.hnet.reader.ui.components.TooltipIconButton
import sh.hnet.reader.ui.components.mainActionPlace

/** The start screen until stage 2a: the title, Settings, "In development" and the way to a file. */
@Composable
fun PlaceholderScreen(title: String, onOpenSettings: () -> Unit, onOpenFile: (Uri) -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onOpenFile(it) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
                actions = { TooltipIconButton(R.drawable.ic_settings, stringResource(R.string.title_settings), onOpenSettings) },
            )
            // The app's mark is drawn on the launcher icon's canvas, hence the larger size
            EmptyState(R.drawable.ic_launcher_monochrome, stringResource(R.string.msg_in_development), iconSize = 108.dp)
        }
        MainActionButton(R.drawable.ic_folder_open, stringResource(R.string.button_open_file), onClick = { picker.launch(DOCUMENT_TYPES) }, Modifier.align(Alignment.BottomCenter).mainActionPlace())
    }
}
