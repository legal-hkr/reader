@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import android.content.ClipData
import android.content.Context
import android.content.res.Configuration
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ui.components.appLocale
import sh.hnet.reader.ui.components.formatCount
import sh.hnet.reader.ui.components.formatMoment
import sh.hnet.reader.ui.components.groupShapes

/** What is known about the document (SPEC §6.11), as Gallery's Info: rows to read, a long press copies one. */
@Composable
fun DetailsSheet(model: ReadingViewModel, onDismiss: () -> Unit) {
    // The sheet rises with all its rows: ones added on the way would move it (the owner about Gallery's, 19 Nov 2026)
    var details by remember { mutableStateOf<DocumentDetails?>(null) }
    LaunchedEffect(model) { details = model.details() ?: return@LaunchedEffect onDismiss() }
    val shown = details ?: return

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sheet = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = if (landscape) setOf(SheetValue.Hidden, SheetValue.Expanded) else setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded),
    )
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val rows = rows(shown)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.menu_details), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp, bottom = 12.dp).semantics { heading() })
            rows.forEachIndexed { index, (label, value) ->
                SegmentedListItem(
                    onClick = {},
                    onLongClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, value))) } },
                    onLongClickLabel = stringResource(R.string.button_copy),
                    shapes = groupShapes(index, rows.size),
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

/** The labels with their values; what isn't known has no row. */
@Composable
private fun rows(details: DocumentDetails): List<Pair<String, String>> {
    val context = LocalContext.current
    val locale = appLocale()
    val count = formatCount(details.pageCount)
    return listOf(
        stringResource(R.string.label_file_name) to details.fileName,
        stringResource(R.string.label_title) to details.info.title,
        stringResource(R.string.label_author) to details.info.author,
        stringResource(R.string.label_page_count) to (details.paper?.let { stringResource(R.string.value_page_count, count, it.joinToString(stringResource(R.string.separator_parts))) } ?: count),
        stringResource(R.string.label_size) to Formatter.formatFileSize(context, details.size),
        stringResource(R.string.label_created) to details.info.created?.let { dayAndTime(it, context, locale) },
        stringResource(R.string.label_changed) to details.info.modified?.let { dayAndTime(it, context, locale) },
        stringResource(R.string.label_opened_from) to details.openedFrom,
    ).mapNotNull { (label, value) -> value?.let { label to it } }
}

/** "3 March 2026, 11:20", with the phone's 12 or 24 hours. */
private fun dayAndTime(moment: Instant, context: Context, locale: Locale): String {
    val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(moment.atZone(ZoneId.systemDefault()))
    return context.getString(R.string.value_day_time, day, formatMoment(context, moment, "", locale))
}
