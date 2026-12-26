package sh.hnet.reader.ui.reading

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filterNotNull
import sh.hnet.reader.R
import sh.hnet.reader.pages.Thumbnails

private val PAGE_CORNER = RoundedCornerShape(6.dp)

/** A page higher than this many of its widths (a till receipt) is shown narrower: else it would take several screens. */
private const val HIGHEST_PAGE = 2.0

/** Has the pages seen in a [grid] of pages [cell] pixels wide drawn, for as long as it is there; returns how wide their pictures are. */
@Composable
fun shownThumbnails(document: DocumentState, grid: LazyGridState, cell: Int, columns: Int): Int {
    // The soft pages of the page view, when they are about as large: one picture for both
    val soft = document.softWidth
    val width = if (soft in cell..cell * 3 / 2) soft else cell
    LaunchedEffect(document, grid, width, columns) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { it.first().index..it.last().index } }.filterNotNull().collect {
            document.showThumbnails(grid, Thumbnails(it, width, ahead = 2 * columns))
        }
    }
    DisposableEffect(document, grid) { onDispose { document.showThumbnails(grid, null) } }
    return width
}

/** A page and its number; blank paper until it is drawn. */
@Composable
fun PageCell(document: DocumentState, pages: PageColors, page: Int, width: Int, current: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ratio by remember(document, page) { derivedStateOf { document.ratio(page) } }
    val picture by remember(document, page, width) {
        derivedStateOf {
            document.drawn
            document.thumbnail(page, width)?.image
        }
    }
    val alpha by animateFloatAsState(if (picture == null) 0f else 1f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "page")
    val failed = picture == null && (page in document.failures || page in document.thumbnailFailures)
    Column(Modifier.clip(PAGE_CORNER).clickable(onClickLabel = stringResource(R.string.title_go_to_page), role = Role.Button, onClick = onClick).semantics { selected = current }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .fillMaxWidth(min(1.0, HIGHEST_PAGE / ratio).toFloat())
                .aspectRatio((1 / ratio).toFloat())
                .clip(PAGE_CORNER)
                .drawBehind {
                    if (failed) return@drawBehind drawRect(colors.surfaceContainer)
                    val whole = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    drawPaper(pages, document.look(page), IntOffset.Zero, whole) { print -> picture?.let { with(print) { draw(it, IntOffset.Zero, whole, alpha) } } }
                }
                .border(if (current) 3.dp else 1.dp, if (current) colors.primary else colors.outlineVariant, PAGE_CORNER),
            contentAlignment = Alignment.Center,
        ) {
            if (failed) Icon(painterResource(R.drawable.ic_broken_image), contentDescription = null, tint = colors.onSurfaceVariant)
        }
        Text(
            (page + 1).toString(),
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = if (current) colors.onPrimary else colors.onSurface,
            modifier = Modifier.then(if (current) Modifier.background(colors.primary, CircleShape) else Modifier).padding(horizontal = 10.dp, vertical = 2.dp),
        )
    }
}
