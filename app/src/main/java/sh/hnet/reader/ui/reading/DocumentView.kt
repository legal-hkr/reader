package sh.hnet.reader.ui.reading

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.magnifier
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import sh.hnet.reader.annotations.Annotation
import sh.hnet.reader.annotations.AnnotationKey
import sh.hnet.reader.annotations.Drawing
import sh.hnet.reader.annotations.ForeignMark
import sh.hnet.reader.annotations.Highlight
import sh.hnet.reader.annotations.TextBox as WrittenText
import sh.hnet.reader.annotations.textMargin
import sh.hnet.reader.document.PageMatches
import sh.hnet.reader.document.PageSize
import sh.hnet.reader.pages.Frame
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.Leaf
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageLink
import sh.hnet.reader.pages.PageLook
import sh.hnet.reader.pages.PageRect
import sh.hnet.reader.pages.Picture
import sh.hnet.reader.pages.Piece
import sh.hnet.reader.pages.RenderPlan
import sh.hnet.reader.pages.Taps
import sh.hnet.reader.pages.Viewport
import sh.hnet.reader.pages.follow
import sh.hnet.reader.structure.TEXT_UNITS
import sh.hnet.reader.text.Box as TextBox
import sh.hnet.reader.text.Found

/** The gap between two pages at the width (SPEC §5.1); it grows with the zoom. */
internal val PAGE_GAP = 8.dp

/** Soft to sharp and paper to soft. */
private const val CROSSFADE_NANOS = 150_000_000L

/** A page is no wider than this on a tablet (SPEC §10); on a phone it always fills the width. */
private val WIDEST_PAGE = 840.dp
private const val TABLET_WIDTH_DP = 600

/** Free at each side of a column that a double tap fits to the screen (SPEC §6.3.4). */
private val COLUMN_SIDE = 12.dp

/** From this speed in a second on a page let go is turned, however far it is, as in M3's pager. */
private val TURN_SPEED = 400.dp

/** A drag this close to the vertical (tangent of 30°) keeps the column in place (SPEC §6.3.3). */
private const val COLUMN_TANGENT = 0.577f

/**
 * The pages one under another (SPEC §5.1), or one at a time, turned from the side (LOGIKA §5h, J). Scrolling, zoom and drawing share one record of the place, [DocumentState.viewport]; what is drawn is whatever of it is in memory, stretched until the sharp pieces come.
 *
 * @param isOnePage One page at a time
 * @param colors Those pages are shown in; the theme's have to go with them
 * @param room The width it has beside the strip of pages, and the room kept free of a page at both edges as long as it isn't zoomed: the camera's. The view itself is laid out in it with [beside]
 * @param bar The room kept above the first page and under the top bar; the page goes up and down with it
 * @param bottomRoom The one under the last page: the same whether the bars show or not
 * @param keyboard What the keyboard of the search covers, with the toolbar over it, or the tools of the annotations, in pixels; read while laying out
 * @param onTap A single tap on the page, [onLink] one on a link, [onAnnotation] one on an annotation that can be changed; null where none can
 * @param onPicture A long press on a page that is only a picture, where there is no text to select
 */
@Composable
fun DocumentView(state: DocumentState, isOnePage: Boolean, colors: PageColors, room: StripRoom, bar: BarRoom, bottomRoom: Dp, keyboard: Density.() -> Int, onTap: () -> Unit, onLink: (PageLink) -> Unit, onAnnotation: ((AnnotationKey) -> Unit)?, onPicture: () -> Unit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val overscroll = rememberOverscrollEffect()
    val zoomSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val tapped by rememberUpdatedState(onTap)
    val followed by rememberUpdatedState(onLink)
    val touched by rememberUpdatedState(onAnnotation)
    val pressedPicture by rememberUpdatedState(onPicture)
    val haptic = LocalHapticFeedback.current
    val selection = state.selection
    // Not with every step of a scroll: they are the page's own
    val selected by remember(selection) { derivedStateOf { selection.current?.boxes() } }
    val search = state.search
    val annotations = state.annotations
    val inkPaths = remember(state) { InkPaths() }
    val papers = remember(state, colors) { Papers(state, colors) }
    val handles = MaterialTheme.colorScheme.run { listOf(primary, inversePrimary) }
    // Print at the width is small; read closely it needs only what the system's own text fields have
    val lens by remember(state) { derivedStateOf { if ((state.viewport?.zoom ?: 1.0) < CLOSE_ZOOM) LENS else LENS_CLOSE } }
    // Which of them is seen on the document's own paper differs between themes and palettes
    val marks = MaterialTheme.colorScheme.run { listOf(primaryFixedDim, inversePrimary, primaryContainer, onPrimaryFixedVariant, secondaryFixedDim, secondaryContainer, onSecondaryFixedVariant) }
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= TABLET_WIDTH_DP
    // Called while laying out: again with each step of the strip and of the bar, and before that step is drawn
    val measure = { size: IntSize ->
        if (size.width > 0 && size.height > 0) with(density) {
            val part = room.part()
            val whole = size.width + room.taken(this, part)
            fun frame(part: Float, top: Dp): Frame {
                val width = whole - room.taken(this, part)
                val side = room.side(part).roundToPx()
                val free = width - 2 * side
                val page = if (tablet) min(free, WIDEST_PAGE.roundToPx()) else free
                val leaf = if (isOnePage) Leaf(bar.camera.roundToPx(), size.height - bottomRoom.roundToPx()) else null
                return Frame(width, size.height, top.roundToPx(), max(bottomRoom.roundToPx(), keyboard()), PAGE_GAP.toPx().toDouble(), side, page, sideways = whole > size.height, leaf)
            }
            val now = frame(part, bar.now)
            // Only the room is watched: the view would be laid out for every step of a scroll too
            Snapshot.withoutReadObservation { state.frameChanged(now, rest = frame(room.end, bar.end)) }
        }
    }
    val side = room.side(room.end)

    // A new picture fades in: frames are drawn until the last one is opaque
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(state) {
        // Not read while composing: with every piece drawn the whole view would be composed again
        snapshotFlow { state.drawn }.collectLatest {
            val end = System.nanoTime() + CROSSFADE_NANOS
            while (withFrameNanos { it } < end) tick++
            tick++
        }
    }

    // Around both, so that the page can be moved by the text being typed too
    val gestures = Modifier.pointerInput(state, overscroll, zoomSpec, side) {
        readingGestures(state, overscroll, zoomSpec, haptic, onTap = { tapped() }, onLink = { followed(it) }, onAnnotation = { touched }, onPicture = { pressedPicture() }, onDoubleTap = { state.toggleZoom(it, max(COLUMN_SIDE, side).toPx(), zoomSpec) })
    }
    Box(modifier.fillMaxSize().clipToBounds().then(gestures)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val content = measurable.measure(constraints)
                    measure(IntSize(content.width, content.height))
                    layout(content.width, content.height) { content.place(0, 0) }
                }
                .clipToBounds()
                .overscroll(overscroll)
                .magnifier(sourceCenter = { selection.lens() }, zoom = lens),
        ) {
            // Read here, so that a new picture and a step of the crossfade draw again without composing
            state.drawn
            tick
            val view = state.viewport ?: return@Canvas
            drawPages(state, colors, view, System.nanoTime())
            inkPaths.nextFrame()
            for (page in view.visiblePages()) {
                if (page in state.failures || !view.layout.isChecked(page)) continue
                val drawn = annotations.drawnOn(page)
                if (drawn.isNotEmpty()) within(view, page) { for (one in drawn) drawAnnotation(one, view.rect(page), colors, state.look(page), annotations.pointOn(page), inkPaths, annotations::lettersOf) }
            }
            annotations.typing?.takeUnless { view.isAside(it.key.page) }?.now?.let { text ->
                val page = text.key.page
                within(view.slot(page)) {
                    drawTextBox(text, view.rect(page), colors, state.look(page), annotations.pointOn(page), letters = null)
                    drawChosen(text.box, view.rect(page), clearestOn(state.paperOf(page, text.box, colors), handles), hasHandles = false)
                }
            }
            annotations.chosen?.takeUnless { view.isAside(it.key.page) }?.let { chosen ->
                val page = chosen.key.page
                val area = annotations.areaOf(chosen)
                within(view.slot(page)) { drawChosen(area, view.rect(page), clearestOn(state.paperOf(page, (chosen as? Highlight)?.lines?.first() ?: area, colors), handles), hasHandles = chosen is WrittenText) }
            }
            for (page in view.visiblePages()) search.on(page)?.let { found -> within(view, page) { drawFound(found, search.currentOn(page), view.rect(page), papers.of(page, found.size), marks, handles) } }
            state.pressed?.takeUnless { (page, _) -> view.isAside(page) }?.let { (page, link) -> within(view, page) { drawMark(link, view.rect(page), markOn(state.paperOf(page, link.boxes.first(), colors), marks)) } }
            val on = selection.current?.on?.takeUnless { view.isAside(it.page) } ?: return@Canvas
            val boxes = selected?.takeIf { it.isNotEmpty() } ?: return@Canvas
            val paper = papers.of(on.page, on.size)
            within(view, on.page) { drawMarks(on.size, boxes, view.rect(on.page)) { markOn(paper(it), marks) } }
            within(view.slot(on.page)) {
                for (isEnd in listOf(false, true)) {
                    val handle = selection.handle(isEnd, HANDLE.toPx()) ?: continue
                    if (handle.box.bottom < 0 || handle.box.top > size.height) continue
                    drawHandle(handle, clearestOn(paper(if (isEnd) boxes.last() else boxes.first()), handles))
                }
            }
        }
        annotations.typing?.let { TypingField(state, it, colors) }
    }
}

/** Only in the room of one page, when it has one of its own ([Viewport.slot]). */
internal fun DrawScope.within(slot: ClosedFloatingPointRange<Float>?, draw: DrawScope.() -> Unit) {
    if (slot == null) draw() else clipRect(left = slot.start, right = slot.endInclusive) { draw() }
}

/** Only on what is shown of a page: not on its cropped margins, nor on the page beside it. */
internal fun DrawScope.within(view: Viewport, page: Int, draw: DrawScope.() -> Unit) = within(view.slot(page)) {
    if (!view.layout.isCropped(page)) return@within draw()
    val shown = view.window(page)
    clipRect(shown.left.toFloat(), shown.top.toFloat(), shown.right.toFloat(), shown.bottom.toFloat()) { draw() }
}

private fun DrawScope.drawPages(state: DocumentState, colors: PageColors, view: Viewport, now: Long) {
    val softWidth = RenderPlan.softWidth(view.frame)
    val tiles = RenderPlan.tiles(view, extra = 0).groupBy { it.page }
    for (page in view.visiblePages()) {
        // A page that can't be drawn has its own surface instead of paper
        if (page in state.failures) continue
        val rect = view.rect(page)
        // Blank until it is certain that nothing on it is cut
        val isReady = view.layout.isChecked(page)
        within(view, page) { drawPaper(colors, state.look(page), IntOffset(rect.left, rect.top), IntSize(rect.width, rect.height)) { if (isReady) drawPage(state, it, page, rect, softWidth, tiles[page].orEmpty(), now) } }
    }
}

/** Lines drawn by hand as they are on a page of a certain size: they are drawn with every frame, and stay the same while the page is only scrolled. Kept from one frame to the next, no longer: a line being drawn or moved is another one in each. */
private class InkPaths {
    /** [area]: the room it takes on the page, without its width. */
    class Shape(val path: Path, val area: Rect, val width: Int, val height: Int)

    // By the line itself, not by what is in it: that would take as long as drawing it
    private var before = IdentityHashMap<List<InkPoint>, Shape>()
    private var now = IdentityHashMap<List<InkPoint>, Shape>()

    fun nextFrame() {
        val old = before
        before = now
        now = old.apply { clear() }
    }

    fun of(line: List<InkPoint>, isStraight: Boolean, page: PageRect): Shape =
        now.getOrPut(line) { before[line]?.takeIf { it.width == page.width && it.height == page.height } ?: shape(line, isStraight, page) }

    private fun shape(line: List<InkPoint>, isStraight: Boolean, page: PageRect): Shape {
        val path = Path()
        fun x(point: InkPoint) = (point.x * page.width).toFloat()
        fun y(point: InkPoint) = (point.y * page.height).toFloat()
        line.follow(isStraight, begin = { path.moveTo(x(it), y(it)) }, bend = { by, to -> path.quadraticTo(x(by), y(by), x(to), y(to)) }, straight = { path.lineTo(x(it), y(it)) })
        return Shape(path, if (line.size == 1) Rect(Offset(x(line[0]), y(line[0])), 0f) else path.getBounds(), page.width, page.height)
    }
}

/** What the system's picture of the page doesn't have. [point]: how many pixels a point of the page takes. */
private fun DrawScope.drawAnnotation(one: Annotation, page: PageRect, colors: PageColors, look: PageLook?, point: Double, paths: InkPaths, lettersOf: (WrittenText) -> TextLayoutResult) = when (one) {
    is Highlight -> drawHighlight(one.lines, one.color, page, colors, look)
    is Drawing -> drawDrawing(one, page, colors, look, point, paths)
    is WrittenText -> drawTextBox(one, page, colors, look, point, lettersOf(one))
    is ForeignMark -> drawTextLines(one, page, colors, look, point)
}

/** A text as it is or will be in the file; without [letters] only what is behind them. */
private fun DrawScope.drawTextBox(text: WrittenText, page: PageRect, colors: PageColors, look: PageLook?, point: Double, letters: TextLayoutResult?) {
    val area = text.box.on(page)
    if (!area.overlaps(size.toRect())) return
    val across = text.box.left.coerceIn(0.0, 1.0)
    val down = text.box.top.coerceIn(0.0, 1.0)
    if (text.hasBackground) drawRect(colors.shown(OPAQUE or WHITE, look, across, down), area.topLeft, area.size)
    if (letters == null) return
    val unit = (point / TEXT_UNITS).toFloat()
    val margin = textMargin(text.size) * unit
    withTransform({
        translate(area.left + margin, area.top + margin)
        scale(unit, unit, Offset.Zero)
    }) { drawText(letters, colors.shown(OPAQUE or text.color, look, across, down)) }
}

/** Lines drawn by hand, as they are or will be in the file. */
private fun DrawScope.drawDrawing(drawing: Drawing, page: PageRect, colors: PageColors, look: PageLook?, point: Double, paths: InkPaths) {
    val place = drawing.lines.first().first()
    val color = colors.shown(OPAQUE or drawing.color, look, place.x.coerceIn(0.0, 1.0), place.y.coerceIn(0.0, 1.0))
    val width = max((drawing.width * point).toFloat(), 1f)
    val stroke = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val left = page.left.toFloat()
    val top = page.top.toFloat()
    val screen = size.toRect().translate(-left, -top)
    val shapes = drawing.lines.map { paths.of(it, drawing.isStraight, page) to it }.filter { (shape, _) -> shape.area.inflate(width).overlaps(screen) }
    if (shapes.isEmpty()) return
    translate(left, top) {
        // All at once: where the lines of a pale drawing cross they are no darker
        val isPale = drawing.opacity < 1
        val canvas = drawContext.canvas
        if (isPale) canvas.saveLayer(shapes.map { it.first.area }.reduce { one, other -> Rect(min(one.left, other.left), min(one.top, other.top), max(one.right, other.right), max(one.bottom, other.bottom)) }.inflate(width).intersect(screen), Paint().apply { alpha = drawing.opacity.toFloat() })
        for ((shape, line) in shapes) if (line.size == 1) drawCircle(color, width / 2, shape.area.center) else drawPath(shape.path, color, style = stroke)
        if (isPale) canvas.restore()
    }
}

/** The lines under a text or through it that another program has made; the system leaves them out. */
private fun DrawScope.drawTextLines(mark: ForeignMark, page: PageRect, colors: PageColors, look: PageLook?, point: Double) {
    fun on(place: InkPoint) = Offset((page.left + place.x * page.width).toFloat(), (page.top + place.y * page.height).toFloat())
    for (line in mark.lines) {
        val color = colors.shown(OPAQUE or mark.color, look, line.from.x.coerceIn(0.0, 1.0), line.from.y.coerceIn(0.0, 1.0))
        drawLine(color, on(line.from), on(line.to), max((line.width * point).toFloat(), 1f), alpha = mark.opacity.toFloat())
    }
}

/** A highlight as it will be in the file: a rounded box for each line, all in one shape, under the print. On dark pages the paper takes the color turned over as the page is, and the light print stays over it. */
private fun DrawScope.drawHighlight(lines: List<PageBox>, color: Int, page: PageRect, colors: PageColors, look: PageLook?) {
    val shape = Path()
    for (line in lines) {
        val area = line.on(page)
        if (area.bottom > 0 && area.top < size.height) shape.addRoundRect(RoundRect(area, CornerRadius(MARK_ROUND * area.height)))
    }
    if (shape.isEmpty) return
    val first = lines.first()
    val isTurned = colors.isDark && look?.isPhoto((first.left + first.right) / 2, (first.top + first.bottom) / 2) != true
    drawPath(shape, colors.shown(OPAQUE or color, look, (first.left + first.right) / 2, (first.top + first.bottom) / 2), blendMode = if (isTurned) BlendMode.Lighten else BlendMode.Multiply)
}

/** Around the annotation that is being changed (SPEC §6.12.4); the width of a text is changed by its corners. */
private fun DrawScope.drawChosen(whole: PageBox, page: PageRect, color: Color, hasHandles: Boolean) {
    val line = CHOSEN_LINE.toPx()
    val area = whole.on(page).inflate(CHOSEN_ROOM.toPx() + line / 2)
    drawRoundRect(color, area.topLeft, area.size, CornerRadius(CHOSEN_ROOM.toPx()), Stroke(line))
    if (hasHandles) for (corner in listOf(area.topLeft, area.topRight, area.bottomLeft, area.bottomRight)) drawCircle(color, CHOSEN_CORNER.toPx() / 2, corner)
}

/** Where a part of a page is on the screen. */
private fun PageBox.on(page: PageRect) = Rect((page.left + left * page.width).toFloat(), (page.top + top * page.height).toFloat(), (page.left + right * page.width).toFloat(), (page.top + bottom * page.height).toFloat())

/** On a link while a finger is on it. */
private fun DrawScope.drawMark(link: PageLink, page: PageRect, mark: Mark) {
    val room = MARK_ROOM.toPx()
    for (box in link.boxes) {
        val left = page.left + (box.left * page.width).toFloat() - room
        val top = page.top + (box.top * page.height).toFloat() - room
        val size = Size(((box.right - box.left) * page.width).toFloat() + 2 * room, ((box.bottom - box.top) * page.height).toFloat() + 2 * room)
        drawRoundRect(mark.color, Offset(left, top), size, CornerRadius(MARK_CORNER.toPx()), blendMode = mark.blend)
    }
}

internal fun TextBox.partOf(page: PageSize) = PageBox(left.toDouble() / page.width, top.toDouble() / page.height, right.toDouble() / page.width, bottom.toDouble() / page.height)

private fun clearestOn(paper: Color, colors: List<Color>): Color = colors[clearest(colors.map { it.luminance() }, listOf(paper.luminance()))]

/** What lines of text are printed on, as soon as they are on the screen; looked at anew when their page is drawn anew. */
private class Papers(private val state: DocumentState, private val colors: PageColors) {
    private class Page(val picture: Any?, val look: Any?, val size: PageSize) {
        val papers = HashMap<TextBox, Color>()
    }

    private val pages = HashMap<Int, Page>()

    /** Of the boxes on a page of [size]. */
    fun of(page: Int, size: PageSize): (TextBox) -> Color {
        val picture = state.paperPicture(page)
        val look = state.look(page)
        val known = pages[page]?.takeIf { it.picture === picture && it.look === look && it.size == size } ?: Page(picture, look, size).also {
            if (pages.size >= MOST_PAPERS) pages.clear()
            pages[page] = it
        }
        return { box -> known.papers.getOrPut(box) { state.paperOf(page, box.partOf(size), colors) } }
    }
}

/** What the search has found on a page: marked as selected text is, with a ring around the match the reader is at. */
private fun DrawScope.drawFound(found: PageMatches, current: Found?, page: PageRect, paper: (TextBox) -> Color, marks: List<Color>, rings: List<Color>) {
    drawMarks(found.size, found.all.flatMap { it.boxes }, page) { markOn(paper(it), marks) }
    for (box in current?.boxes.orEmpty()) {
        val area = markArea(box, found.size, page)
        val line = max(RING_PART * area.height, RING_LEAST.toPx())
        val ring = area.inflate(line / 2)
        drawRoundRect(clearestOn(paper(box), rings), ring.topLeft, ring.size, CornerRadius(MARK_ROUND * area.height + line / 2), Stroke(line))
    }
}

/** Where the mark over a line of text lies on the screen: a little higher than the line. */
private fun markArea(box: TextBox, size: PageSize, page: PageRect): Rect {
    val part = box.partOf(size)
    val room = TextSelection.MARK_PART * (part.bottom - part.top) * page.height
    return Rect((page.left + part.left * page.width).toFloat(), (page.top + part.top * page.height - room).toFloat(), (page.left + part.right * page.width).toFloat(), (page.top + part.bottom * page.height + room).toFloat())
}

/** On the selected text: a rounded box for each line, as AktyPrawne's highlights (the owner, 26 Dec 2026). All lines on the same paper in one shape: where two of them meet the mark is no darker. A page may have both kinds of paper, light and dark, and a mark for one can't be seen on the other. */
private fun DrawScope.drawMarks(pageSize: PageSize, boxes: List<TextBox>, page: PageRect, markOf: (TextBox) -> Mark) {
    val shapes = LinkedHashMap<Mark, Path>()
    for (box in boxes) {
        val area = markArea(box, pageSize, page)
        if (area.bottom > 0 && area.top < size.height) shapes.getOrPut(markOf(box)) { Path() }.addRoundRect(RoundRect(area, CornerRadius(MARK_ROUND * area.height)))
    }
    for ((mark, shape) in shapes) drawPath(shape, mark.color, blendMode = mark.blend)
}

/** A round drop with one corner, which points at the end of the text, as in the system's text fields. */
private fun DrawScope.drawHandle(handle: Handle, color: Color) {
    val round = CornerRadius(handle.box.width / 2)
    val point = CornerRadius.Zero
    val shape = Path()
    shape.addRoundRect(RoundRect(handle.box, topLeft = if (handle.pointsLeft) point else round, topRight = if (handle.pointsLeft) round else point, bottomRight = round, bottomLeft = round))
    drawPath(shape, color)
}

private fun Picture.alpha(now: Long): Float = ((now - born).toFloat() / CROSSFADE_NANOS).coerceIn(0f, 1f)

private fun DrawScope.drawPage(state: DocumentState, print: Print, page: Int, rect: PageRect, softWidth: Int, tiles: List<Piece.Tile>, now: Long) {
    fun put(image: ImageBitmap, at: IntOffset, size: IntSize, alpha: Float) = with(print) { draw(image, at, size, alpha) }
    val sharp = tiles.map { it to state.picture(it) }
    val complete = sharp.isNotEmpty() && sharp.all { (_, picture) -> picture != null && picture.alpha(now) == 1f }
    if (!complete) {
        for (piece in state.standIns(page, rect.width)) {
            val picture = state.picture(piece) ?: continue
            when (piece) {
                is Piece.Soft -> put(picture.image, IntOffset(rect.left, rect.top), IntSize(rect.width, rect.height), if (piece.width == softWidth) picture.alpha(now) else 1f)
                is Piece.Tile -> {
                    // Edges rounded each on its own, so neighbors meet without a line between them
                    val scale = rect.width.toDouble() / piece.pageWidth
                    val left = rect.left + (piece.column * RenderPlan.TILE * scale).roundToInt()
                    val top = rect.top + (piece.row * RenderPlan.TILE * scale).roundToInt()
                    val right = rect.left + ((piece.column * RenderPlan.TILE + picture.image.width) * scale).roundToInt()
                    val bottom = rect.top + ((piece.row * RenderPlan.TILE + picture.image.height) * scale).roundToInt()
                    if (right > 0 && left < size.width && bottom > 0 && top < size.height) put(picture.image, IntOffset(left, top), IntSize(right - left, bottom - top), 1f)
                }
            }
        }
    }
    for ((tile, picture) in sharp) {
        if (picture != null) put(picture.image, IntOffset(rect.left + tile.column * RenderPlan.TILE, rect.top + tile.row * RenderPlan.TILE), IntSize(picture.image.width, picture.image.height), picture.alpha(now))
    }
}

/** The only way a drag moves the page, decided at its beginning and kept to its end. */
private enum class Lock {
    NONE, DOWN, ACROSS;

    fun of(delta: Offset): Offset = when (this) {
        NONE -> delta
        DOWN -> delta.copy(x = 0f)
        ACROSS -> delta.copy(y = 0f)
    }

    fun of(velocity: Velocity): Velocity = of(Offset(velocity.x, velocity.y)).let { Velocity(it.x, it.y) }
}

/**
 * All of the reading screen's gestures (LOGIKA §2.3, §3), in one place because they share one finger: scrolling with its fling, turning the pages of the one-page view, a pinch that also moves, a tap, a double tap, a tap on a link or an annotation, which waits for no second one, a long press that selects text, the handles of the selected text, and the tools of the annotations (SPEC §6.12.2).
 */
private suspend fun PointerInputScope.readingGestures(state: DocumentState, overscroll: OverscrollEffect?, turnSpec: AnimationSpec<Float>, haptic: HapticFeedback, onTap: () -> Unit, onLink: (PageLink) -> Unit, onAnnotation: () -> ((AnnotationKey) -> Unit)?, onPicture: () -> Unit, onDoubleTap: suspend (Offset) -> Unit) = coroutineScope {
    val selection = state.selection
    val annotations = state.annotations
    val decay = splineBasedDecay<Offset>(this@readingGestures)
    val taps = Taps(viewConfiguration.doubleTapTimeoutMillis, DOUBLE_TAP_SLOP.toPx())
    // The bars wait for a second tap, so that a double tap doesn't blink them
    var waiting: Job? = null
    var motion: Job? = null
    var tapOnField: PointerInputChange? = null

    fun single() {
        onTap()
        state.dropColumn()
    }

    /** [from]: the page the finger has begun on. */
    fun drag(delta: Offset, from: Int) {
        val turns = state.isOnePage && state.pageCount > 1
        // There is nothing to stretch where the page can't go at all
        val wanted = Offset(if (state.canMoveSideways || turns) delta.x else 0f, if (state.canMoveDown) delta.y else 0f)
        fun move(by: Offset) = if (state.isOnePage) state.swipe(by, from) else state.drag(by)
        if (overscroll == null) move(wanted) else overscroll.applyToScroll(wanted, NestedScrollSource.UserInput) { move(it) }
    }

    /** What the finger has left goes on by itself: a page half way comes or goes, else the page scrolls on. */
    suspend fun goOn(velocity: Velocity, from: Int, began: Double): Velocity {
        if (!state.isBetweenPages) return state.fling(velocity, decay)
        state.settle(velocity.x, from, began, TURN_SPEED.toPx(), turnSpec)
        return velocity
    }

    // The gestures began anew under a finger that was turning a page
    if (state.isBetweenPages && !state.isJumping) motion = launch { goOn(Velocity.Zero, state.currentPage, state.position) }

    fun selectedOther() = haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

    /** While a finger that selects rests near an edge of the view, the page goes on under it. */
    suspend fun pullPage() {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val pull = selection.pull(PULL_ZONE.toPx(), PULL_SIDE.toPx())
            // Squared: slow for most of the zone, so that a line can be aimed at
            val step = Offset(pull.x * abs(pull.x), pull.y * abs(pull.y)) * (PULL_SPEED.toPx() * (now - last) / 1_000_000_000f)
            if (step != Offset.Zero && selection.pullBy(step)) selectedOther()
            last = now
        }
    }

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // The field in which a text is typed takes a finger first. Its are the taps, and a long press with all that follows; a finger that moves before that, or a second one, moves the page, and is taken from the field before it sees it
        val onField = down.isConsumed
        // A stylus writes in it, and what follows a second tap selects by words
        val isRepeatedOnField = onField && tapOnField?.let { down.uptimeMillis - it.uptimeMillis <= viewConfiguration.doubleTapTimeoutMillis && (down.position - it.position).getDistance() <= DOUBLE_TAP_SLOP.toPx() } == true
        tapOnField = down.takeIf { isRepeatedOnField }
        if (isRepeatedOnField || onField && down.type != PointerType.Touch) return@awaitEachGesture
        val pass = if (onField) PointerEventPass.Initial else PointerEventPass.Main
        // The handles lie over links, and a finger on one never scrolls
        val grabbed = selection.take(down.position, HANDLE.toPx(), HANDLE_TOUCH.toPx() / 2)
        // With something selected, or a text being typed, a tap ends that, and does nothing else
        val ends = selection.current != null || annotations.typing != null
        val aimed = state.aimedPage
        // A press stops a fling, and that is all it does. A double tap's zoom goes on under it to its end; it is no tap either
        val repeated = !onField && taps.repeats(down.uptimeMillis, down.position.x, down.position.y)
        val stopped = grabbed || repeated || state.flinging || state.zooming
        val second = !onField && taps.pressed(down.uptimeMillis, down.position.x, down.position.y)
        if (second) waiting?.cancel()
        // Until a second finger comes: with two the page is moved
        var hand = if (repeated) null else annotations.take(down.position, down.type, (CHOSEN_ROOM + CHOSEN_LINE).toPx(), HANDLE_TOUCH.toPx())
        // The pen and the eraser work with a tap too
        val works = hand == Hand.DRAW || hand == Hand.ERASE
        // Annotations lie over links, and while they are made nothing is followed. They are selected while reading, or with the tool for that
        val selects = !annotations.isOpen || annotations.tool == Tool.SELECT
        val annotation = if (stopped || second || ends || !selects || onAnnotation() == null) null else annotations.at(down.position, ANNOTATION_ROOM.toPx())
        val link = if (stopped || second || ends || annotations.isOpen || annotation != null) null else state.linkAt(down.position, LEAST_TOUCH.toPx())
        val writes = annotations.writes && !stopped && !second && !ends
        // A stylus comes alone, and is meant from its first touch
        val slop = if (works && down.type != PointerType.Touch) 0f else viewConfiguration.touchSlop
        var stroking = false
        var isEnded = false
        if (hand == Hand.MARK) annotations.prepare(down.position)
        // Not at once: a drag may begin here
        val marking = link?.let {
            launch {
                delay(MARK_AFTER_MILLIS)
                state.pressed = it
            }
        }
        var selecting = grabbed
        val holding = if (grabbed || repeated || state.zooming || annotations.isOpen) null else launch {
            // Most fingers are gone or on their way by then: their pages needn't be read
            delay(READ_AFTER_MILLIS)
            selection.prepare(down.position)
            delay(viewConfiguration.longPressTimeoutMillis - READ_AFTER_MILLIS)
            when (selection.select(down.position)) {
                LongPress.SELECTED -> {
                    selecting = true
                    marking?.cancel()
                    state.pressed = null
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                // A link on a picture is followed when the finger goes up
                LongPress.PICTURE -> if (link == null) onPicture()
                LongPress.NOTHING -> Unit
            }
        }
        var pulling: Job? = null
        var follows = false
        if (!repeated) {
            if (!state.zooming) motion?.cancel()
            state.stopMoving()
        }
        // Also a page that is still on its way: quick swipes turn a page each. One a jump was only waiting for never came
        val from = aimed.takeIf { abs(it - state.currentPage) <= 1 } ?: state.currentPage
        val began = state.position
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var travel = Offset.Zero
        var dragging = false
        var pinching = false
        var lock = Lock.NONE
        var up = down
        fun moved() {
            if (dragging) return
            dragging = true
            state.isDragged = true
            marking?.cancel()
            state.pressed = null
            if (holding?.isActive == true) {
                holding.cancel()
                state.releaseText()
                state.dropColumn()
            }
            state.finishZoom()
            motion?.cancel()
            state.stopMoving()
        }
        try {
            while (true) {
                val event = awaitPointerEvent(pass)
                val pressed = event.changes.filter { it.pressed }
                if (onField && !dragging && event.changes.first().uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                if (pressed.isEmpty()) {
                    up = event.changes.first()
                    // With the lift the tracker knows that the finger had stopped before it
                    tracker.addPointerInputChange(up)
                    break
                }
                if (pressed.size > 1) {
                    if (stroking) {
                        // Both were meant for the page when they came down together
                        if (event.changes.first().uptimeMillis - down.uptimeMillis <= PAIR_MILLIS) annotations.cancel() else annotations.finish(event.changes.first().uptimeMillis)
                        stroking = false
                    }
                    hand = null
                    // What is selected stays
                    if (selecting) {
                        selecting = false
                        pulling?.cancel()
                        selection.end()
                    }
                    moved()
                    pinching = true
                    val before = event.calculateCentroid(useCurrent = false)
                    val now = event.calculateCentroid(useCurrent = true)
                    if (before.isSpecified && now.isSpecified) state.pinch(event.calculateZoom(), before, now)
                    tracker.resetTracking()
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (pinching) {
                    pinching = false
                    state.pinchEnded()
                    // The finger left over from a pinch turns no page seen whole
                    lock = if (state.isOnePage && !state.canMoveSideways) Lock.DOWN else Lock.NONE
                }
                val change = pressed.first()
                if (selecting) {
                    // A finger that only rests changes nothing
                    if (pulling == null && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) pulling = launch { pullPage() }
                    if (pulling != null && selection.moveTo(change.position)) selectedOther()
                    change.consume()
                    continue
                }
                val working = hand
                if (working != null) {
                    if (!stroking && (change.position - down.position).getDistance() > slop) {
                        stroking = true
                        // From where the finger came down, not from where it was found to move
                        annotations.begin(working, down.position, down.uptimeMillis, ERASER_REACH.toPx())
                    }
                    if (stroking) {
                        annotations.moveTo(change.position, change.historical.map { it.position })
                        change.consume()
                    }
                    continue
                }
                tracker.addPointerInputChange(change)
                val step = event.calculatePan()
                if (!dragging) {
                    travel += change.positionChange()
                    val distance = travel.getDistance()
                    if (distance > viewConfiguration.touchSlop) {
                        moved()
                        lock = when {
                            state.isBetweenPages -> Lock.ACROSS
                            !state.isOnePage || state.canMoveSideways -> if (abs(travel.x) <= COLUMN_TANGENT * abs(travel.y)) Lock.DOWN else Lock.NONE
                            else -> if (abs(travel.x) > abs(travel.y)) Lock.ACROSS else Lock.DOWN
                        }
                        // The quickest swipe is over with this very step
                        if (state.isOnePage) drag(lock.of(travel * (1 - viewConfiguration.touchSlop / distance)), from)
                    }
                } else if (step != Offset.Zero) {
                    drag(lock.of(step), from)
                }
                if (dragging) change.consume()
            }
            follows = link != null && !dragging && !selecting && !up.isConsumed
            isEnded = true
        } finally {
            // The gesture was taken over, or the view went away
            if (stroking && (!isEnded || up.isConsumed)) annotations.cancel()
            state.isDragged = false
            if (pinching) state.pinchEnded()
            marking?.cancel()
            holding?.cancel()
            pulling?.cancel()
            state.releaseText()
            if (selecting) selection.end()
            if (!follows) state.pressed = null
        }

        // Taken over by the system (a back swipe, the swipe for the hidden bars): Compose lifts the finger with an event already consumed. Neither a tap nor a throw
        val taken = up !== down && up.isConsumed
        when {
            onField && !dragging -> tapOnField = up.takeIf { it !== down }
            stroking -> {
                if (!taken) annotations.finish(up.uptimeMillis)
                if (taps.interrupted()) single()
            }
            // Still with one finger: a dot, or what lies under it goes. One that only stopped the page does nothing else
            works && hand != null -> {
                if (!taken && !stopped) {
                    annotations.begin(hand, down.position, down.uptimeMillis, ERASER_REACH.toPx())
                    annotations.finish(up.uptimeMillis)
                }
                if (taps.interrupted()) single()
            }
            selecting -> if (taps.interrupted()) single()
            dragging -> {
                if (taps.interrupted()) single()
                val limit = viewConfiguration.maximumFlingVelocity
                val measured = tracker.calculateVelocity(Velocity(limit, limit))
                // Where the page can't go there is no speed either: the edge would take it for its own
                val velocity = if (taken) Velocity.Zero else lock.of(measured).run { Velocity(if (state.canMoveSideways || state.isBetweenPages) x else 0f, if (state.canMoveDown && !state.isBetweenPages) y else 0f) }
                motion = launch {
                    // Also without speed: it lets a stretched page go back
                    if (overscroll == null) goOn(velocity, from, began) else overscroll.applyToFling(velocity) { goOn(it, from, began) }
                }
            }
            follows && link != null -> {
                // Seen also when the tap was a quick one
                state.pressed = link
                taps.followed(up.uptimeMillis, up.position.x, up.position.y)
                launch {
                    delay(MARK_AFTER_MILLIS)
                    if (state.pressed === link) state.pressed = null
                }
                onLink(link.second)
            }
            taken || up.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis -> if (taps.interrupted()) single()
            ends -> if (!stopped) {
                selection.clear()
                annotations.endTyping()
            }
            // At once: with this tool there is no double tap
            writes -> {
                taps.followed(up.uptimeMillis, up.position.x, up.position.y)
                annotations.write(up.position, ANNOTATION_ROOM.toPx())
            }
            annotation != null -> {
                taps.followed(up.uptimeMillis, up.position.x, up.position.y)
                onAnnotation()?.invoke(annotation)
            }
            else -> when (taps.lifted(up.uptimeMillis, up.position.x, up.position.y, stopped)) {
                Taps.Tap.NONE -> Unit
                Taps.Tap.FIRST -> {
                    state.prepareColumn(up.position)
                    waiting = launch {
                        delay(viewConfiguration.doubleTapTimeoutMillis)
                        single()
                    }
                }
                Taps.Tap.DOUBLE -> motion = launch { onDoubleTap(up.position) }
            }
        }
        // A finger that only stopped a page on its way
        if (!dragging && state.isBetweenPages && !state.isJumping) motion = launch { goOn(Velocity.Zero, from, began) }
    }
}

/** The least a link takes of the screen for a finger, both ways: a footnote's link is a single digit (SPEC §6.8.2). */
private val LEAST_TOUCH = 32.dp

/** Beside an annotation a finger still means it. */
private val ANNOTATION_ROOM = 8.dp

/** So far around the finger the eraser takes lines, as Gallery's. */
private val ERASER_REACH = 16.dp

/** The frame around an annotation that is being changed, and the room between them. */
private val CHOSEN_LINE = 2.dp
private val CHOSEN_ROOM = 6.dp

/** The handles at its corners. */
private val CHOSEN_CORNER = 12.dp
private const val WHITE = 0xFFFFFF

/** Two fingers that come down within this time belong together (SPEC §6.12.2). */
private const val PAIR_MILLIS = 100L
internal const val OPAQUE = 0xFF shl 24
private val MARK_ROOM = 2.dp
private val MARK_CORNER = 4.dp

/** The corners of the selected text are this part of a line's height, so that they grow with the text (the owner, 28 Dec 2026); AktyPrawne's highlights have the same proportion. */
internal const val MARK_ROUND = 0.2f

/** The ring around the match the reader is at, as a part of the line's height. */
private const val RING_PART = 0.1f
private val RING_LEAST = 1.5.dp

/** So many pages at most are remembered by the papers of their lines. */
private const val MOST_PAPERS = 16
private const val MARK_AFTER_MILLIS = 100L
private const val READ_AFTER_MILLIS = 100L

/** The drops under the ends of the selected text, as the system's text fields have them, and how much of the screen each takes for a finger. */
internal val HANDLE = 24.dp
private val HANDLE_TOUCH = 48.dp

/** This close to the top or the bottom a finger that selects takes the page along, and this close to its sides. */
private val PULL_ZONE = 64.dp
private val PULL_SIDE = 24.dp

/** How far the page goes in a second at most. */
private val PULL_SPEED = 1200.dp
private const val LENS = 2f
private const val LENS_CLOSE = 1.25f
private const val CLOSE_ZOOM = 1.8

/** How far apart the taps of a double tap may be. */
private val DOUBLE_TAP_SLOP = 48.dp

/** Something that stands in the middle of the part of [page] that is on the screen, and moves with it: the loading shape, what went wrong. */
@Composable
fun OnPage(state: DocumentState, page: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.layout { measurable, constraints ->
            val content = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val view = state.viewport ?: return@layout
                val rect = view.window(page)
                val slot = view.slot(page) ?: 0f..constraints.maxWidth.toFloat()
                val left = max(rect.left, slot.start.roundToInt()).coerceAtLeast(0)
                val right = min(rect.right, slot.endInclusive.roundToInt()).coerceAtMost(constraints.maxWidth)
                val top = max(rect.top, 0)
                val bottom = min(rect.bottom, constraints.maxHeight)
                // Never over the page next to it: with only a strip of this one on the screen it slides out with it
                content.place((left + right - content.width) / 2, ((top + bottom - content.height) / 2).coerceIn(rect.top, max(rect.top, rect.bottom - content.height)))
            }
        }.drawWithContent {
            val view = state.viewport ?: return@drawWithContent
            val rect = view.window(page)
            val slot = view.slot(page) ?: 0f..size.width
            clipRect(max(rect.left.toFloat(), slot.start), rect.top.toFloat(), min(rect.right.toFloat(), slot.endInclusive), rect.bottom.toFloat()) { this@drawWithContent.drawContent() }
        },
    ) { content() }
}
