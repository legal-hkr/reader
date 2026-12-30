@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.start

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToInt
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.data.DocumentRecord
import sh.hnet.reader.document.Preview
import sh.hnet.reader.document.PreviewSize
import sh.hnet.reader.ui.components.RowIcon
import sh.hnet.reader.ui.components.SwipeToRemove
import sh.hnet.reader.ui.components.origin
import sh.hnet.reader.ui.components.settingsRowColors
import sh.hnet.reader.ui.reading.PageColors
import sh.hnet.reader.ui.reading.drawPreview

private val CARD_CORNER = 28.dp

private val WINDOW_HEIGHT = 142.dp

/** A row's picture: as wide as this, or as high (SPEC §6.1.1). */
private val PICTURE_WIDTH = 44.dp
private val PICTURE_HEIGHT = 62.dp
private val PICTURE_CORNER = 6.dp

/** Between two pages, as on the reading screen. */
private val PAGE_GAP = 8.dp

/** What is seen of the document's file; what was drawn before stays until there is something newer. */
@Composable
private fun rememberPreview(entry: DocumentRecord, size: PreviewSize, dark: Boolean, visits: Int): State<Preview> {
    val app = LocalContext.current.applicationContext as ReaderApplication
    val place = entry.place.takeIf { size is PreviewSize.Window }
    return produceState(app.previews.last(entry, size), entry.fingerprint, entry.address, place, size, dark, visits) { value = app.previews.look(entry, size, dark) }
}

/** "Page 3 of 6, yesterday" */
@Composable
private fun placeText(entry: DocumentRecord, gone: Boolean, today: LocalDate): String {
    val day = dayText(entry.openedAt, today)
    return when {
        gone -> stringResource(R.string.label_file_unavailable_when, day)
        entry.pageCount == 1 -> stringResource(R.string.label_pages_when, 1, day)
        else -> stringResource(R.string.label_page_of_when, entry.current + 1, entry.pageCount, day)
    }
}

/**
 * The last document (SPEC §5.3): a window into the page at the place where reading stopped. Swiped away as a row is.
 *
 * @param pages The colors this document's pages are shown in
 * @param onOpen Told whether the file seems to be gone
 */
@Composable
fun WindowCard(entry: DocumentRecord, pages: PageColors, today: LocalDate, visits: Int, onOpen: (Boolean) -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val size = with(LocalDensity.current) { PreviewSize.Window(constraints.maxWidth, WINDOW_HEIGHT.roundToPx(), PAGE_GAP.roundToPx(), 6.dp.roundToPx()) }
        val preview by rememberPreview(entry, size, pages.isDark, visits)
        val gone = preview is Preview.Gone
        val touch = remember { MutableInteractionSource() }
        val pressed by touch.collectIsPressedAsState()
        val corner by animateDpAsState(if (pressed) 16.dp else CARD_CORNER, MaterialTheme.motionScheme.fastSpatialSpec())
        val shape = RoundedCornerShape(corner)
        SwipeToRemove(shape, stringResource(R.string.label_remove_from_history), onRemove) {
            Surface(onClick = { onOpen(gone) }, modifier = Modifier.fillMaxWidth(), shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh, interactionSource = touch) {
                Column {
                    Box(Modifier.fillMaxWidth().height(WINDOW_HEIGHT).origin(entry.address, preview, topCorner = CARD_CORNER, bottomCorner = 0.dp), contentAlignment = Alignment.Center) {
                        when (val shown = preview) {
                            Preview.Blank -> Box(Modifier.fillMaxSize().background(pages.paper))
                            is Preview.Drawn -> Canvas(Modifier.fillMaxSize().background(pages.ground).clipToBounds()) {
                                val width = this.size.width
                                drawPreview(shown, pages, IntOffset.Zero, IntSize(width.roundToInt(), (width * shown.image.height / shown.image.width).roundToInt()))
                            }
                            Preview.Locked -> WindowIcon(R.drawable.ic_lock)
                            Preview.Unreadable -> WindowIcon(R.drawable.ic_description)
                            Preview.Gone -> WindowIcon(R.drawable.ic_link_off, error = true)
                        }
                    }
                    Column(Modifier.padding(start = 20.dp, top = 14.dp, end = 20.dp, bottom = 18.dp)) {
                        Text(stringResource(R.string.label_continue_reading), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(entry.title, style = MaterialTheme.typography.titleMedium, maxLines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis)
                        Text(placeText(entry, gone, today), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun WindowIcon(@DrawableRes icon: Int, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(if (error) colors.errorContainer else colors.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, tint = if (error) colors.onErrorContainer else colors.onSurfaceVariant, modifier = Modifier.size(48.dp))
    }
}

/** A document opened before the last one (SPEC §6.1.1), with its first page. */
@Composable
fun DocumentRow(entry: DocumentRecord, pages: PageColors, shapes: ListItemShapes, today: LocalDate, visits: Int, onOpen: (Boolean) -> Unit) {
    val size = with(LocalDensity.current) { PreviewSize.FirstPage(PICTURE_WIDTH.roundToPx(), PICTURE_HEIGHT.roundToPx()) }
    val preview by rememberPreview(entry, size, pages.isDark, visits)
    val gone = preview is Preview.Gone
    SegmentedListItem(
        onClick = { onOpen(gone) },
        shapes = shapes,
        colors = settingsRowColors(),
        leadingContent = {
            // As wide for every kind of picture, so that the names stand in one line
            Box(Modifier.width(PICTURE_WIDTH).height(PICTURE_HEIGHT), contentAlignment = Alignment.Center) {
                when (val shown = preview) {
                    Preview.Blank -> Page { Box(Modifier.size(PICTURE_WIDTH, PICTURE_HEIGHT).background(pages.paper)) }
                    is Preview.Drawn -> Page(Modifier.origin(entry.address, shown, PICTURE_CORNER)) { with(LocalDensity.current) { Canvas(Modifier.size(shown.image.width.toDp(), shown.image.height.toDp())) { drawPreview(shown, pages, IntOffset.Zero, IntSize(shown.image.width, shown.image.height)) } } }
                    Preview.Locked -> RowIcon(R.drawable.ic_lock)
                    Preview.Unreadable -> RowIcon(R.drawable.ic_description)
                    Preview.Gone -> RowIcon(R.drawable.ic_link_off, error = true)
                }
            }
        },
        // A date with its year doesn't fit in one line in every language
        supportingContent = { Text(placeText(entry, gone, today), maxLines = 2, overflow = TextOverflow.Ellipsis) },
    ) {
        Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Page(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(PICTURE_CORNER)
    Box(modifier.clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)) { content() }
}
