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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.min
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filter
import sh.hnet.reader.R
import sh.hnet.reader.pages.Thumbnails

private val PAGE_CORNER = RoundedCornerShape(6.dp)

/** A page higher than this many of its widths (a till receipt) is shown narrower: else it would take several screens. */
private const val HIGHEST_PAGE = 2.0

/** A page in a row, as on the start screen. */
internal val ROW_PAGE_WIDTH = 44.dp
private val ROW_PAGE_HEIGHT = 62.dp

/** Has the pages seen in a [grid] of pages [cell] pixels wide drawn, for as long as it is there; returns how wide their pictures are. */
@Composable
fun shownThumbnails(document: DocumentState, grid: LazyGridState, cell: Int, columns: Int): Int =
    shownThumbnails(document, grid, cell, ahead = 2 * columns) { grid.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { (it.first().index..it.last().index).toList() }.orEmpty() }

/** The same for any list that shows the pages [seen], with [ahead] more drawn before and after them. */
@Composable
fun shownThumbnails(document: DocumentState, grid: Any, cell: Int, ahead: Int, seen: () -> List<Int>): Int {
    // The soft pages of the page view, when they are about as large: one picture for both
    val soft = document.softWidth
    val width = if (soft in cell..cell * 3 / 2) soft else cell
    LaunchedEffect(document, grid, width, ahead) {
        snapshotFlow(seen).filter { it.isNotEmpty() }.collect { document.showThumbnails(grid, Thumbnails(it, width, ahead)) }
    }
    DisposableEffect(document, grid) { onDispose { document.showThumbnails(grid, null) } }
    return width
}

/** Height by width of a page, as far as it is known. */
@Composable
private fun rememberRatio(document: DocumentState, page: Int): Double {
    val ratio by remember(document, page) { derivedStateOf { document.ratio(page) } }
    return ratio
}

/** A small page in a row of a list, no wider and no higher than the row's others. */
@Composable
fun RowPage(document: DocumentState, pages: PageColors, page: Int, width: Int) {
    val ratio = rememberRatio(document, page)
    Box(Modifier.size(ROW_PAGE_WIDTH, ROW_PAGE_HEIGHT), contentAlignment = Alignment.Center) {
        PagePicture(document, pages, page, width, Modifier.width(min(ROW_PAGE_WIDTH, ROW_PAGE_HEIGHT / ratio.toFloat())).aspectRatio((1 / ratio).toFloat()))
    }
}

/** A page and its number. */
@Composable
fun PageCell(document: DocumentState, pages: PageColors, page: Int, width: Int, current: Boolean, bookmarked: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ratio = rememberRatio(document, page)
    Column(Modifier.clip(PAGE_CORNER).clickable(onClickLabel = stringResource(R.string.title_go_to_page), role = Role.Button, onClick = onClick).semantics { selected = current }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PagePicture(document, pages, page, width, Modifier.fillMaxWidth(min(1.0, HIGHEST_PAGE / ratio).toFloat()).aspectRatio((1 / ratio).toFloat()), current, bookmarked)
        Text(
            (page + 1).toString(),
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = if (current) colors.onPrimary else colors.onSurface,
            modifier = Modifier.then(if (current) Modifier.background(colors.primary, CircleShape) else Modifier).padding(horizontal = 10.dp, vertical = 2.dp),
        )
    }
}

/** A page in the size [modifier] gives; blank paper until it is drawn. */
@Composable
private fun PagePicture(document: DocumentState, pages: PageColors, page: Int, width: Int, modifier: Modifier, current: Boolean = false, bookmarked: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val picture by remember(document, page, width) {
        derivedStateOf {
            document.drawn
            document.thumbnail(page, width)?.image
        }
    }
    val alpha by animateFloatAsState(if (picture == null) 0f else 1f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "page")
    val failed = picture == null && (page in document.failures || page in document.thumbnailFailures)
    Box(
        modifier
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
        // On a ground of its own, as the current page's number: a page may be of any color, and dark pages turn it over
        if (bookmarked) Icon(
            painterResource(R.drawable.ic_bookmark),
            contentDescription = stringResource(R.string.content_description_bookmark_on_page),
            tint = colors.onPrimary,
            modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(20.dp).background(colors.primary, CircleShape).padding(3.dp),
        )
    }
}
