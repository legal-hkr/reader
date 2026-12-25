package sh.hnet.reader.ui.reading

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.document.LinkAddress
import sh.hnet.reader.ui.components.DialogConfirmButton
import sh.hnet.reader.ui.components.DialogDismissButton

private val TEXT_ROOM = 16.dp

/** Shows where a link leads before another app opens it (SPEC §6.8.2): its words may say something else. */
@Composable
fun AddressDialog(address: LinkAddress, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val text = remember(address, colors) {
        buildAnnotatedString {
            append(address.before)
            withStyle(SpanStyle(color = colors.onSurface, fontWeight = FontWeight.Medium)) { append(address.strong) }
            address.encoded?.let { append(" ($it)") }
        }
    }
    val scroll = rememberScrollState()
    // How far down the part that says whose address it is ends. A document could hide it under a long name before the @, so the box opens with it in sight
    var named by remember(text) { mutableStateOf<Float?>(null) }
    val room = with(LocalDensity.current) { TEXT_ROOM.toPx() }
    LaunchedEffect(named) { named?.let { scroll.scrollTo((it + 2 * room - scroll.viewportSize).roundToInt().coerceAtLeast(0)) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (address.kind == LinkAddress.Kind.WEB) R.string.title_open_browser else R.string.title_open_other_app)) },
        text = {
            Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text + AnnotatedString(address.after),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant,
                    onTextLayout = { if (named == null) named = it.getLineBottom(it.getLineForOffset(text.length)) },
                    modifier = Modifier.heightIn(max = 240.dp).verticalScroll(scroll).padding(TEXT_ROOM),
                )
            }
        },
        dismissButton = {
            DialogDismissButton(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, address.copied)))
                        onDismiss()
                    }
                },
            ) { Text(stringResource(R.string.button_copy_address)) }
        },
        confirmButton = { DialogConfirmButton(onClick = onOpen) { Text(stringResource(R.string.button_open)) } },
    )
}

/** Hands the address to the app for it: the browser, the mail app, the dialer, which waits for a tap before it calls. Throws when there is none. */
fun Context.open(address: LinkAddress) {
    val uri = address.uri.toUri()
    startActivity(
        when (address.kind) {
            LinkAddress.Kind.WEB -> Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            LinkAddress.Kind.MAIL -> Intent(Intent.ACTION_SENDTO, uri)
            LinkAddress.Kind.PHONE -> Intent(Intent.ACTION_DIAL, uri)
        },
    )
}
