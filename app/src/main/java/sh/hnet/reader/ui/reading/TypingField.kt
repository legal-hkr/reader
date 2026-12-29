package sh.hnet.reader.ui.reading

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import sh.hnet.reader.annotations.lineIn
import sh.hnet.reader.annotations.longestLine
import sh.hnet.reader.annotations.textMargin
import sh.hnet.reader.document.TextSetter
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.TEXT_UNITS

/**
 * The letters of the text being typed, over their place on the page (LOGIKA §5i, T5); the box behind them is drawn with the page. In the pixels of the screen, not laid out for the file and enlarged: the system's magnifier and the drops under the cursor know no enlarged fields. The box itself is always that of the file.
 */
@Composable
fun TypingField(document: DocumentState, typing: Typing, colors: PageColors) {
    val page = typing.key.page
    // Not with every step of a scroll
    val point by remember(document, typing) { derivedStateOf { (document.viewport?.rect(page)?.width ?: 0) / typing.page.width } }
    if (point == 0.0) return
    val focus = remember(typing) { FocusRequester() }
    LaunchedEffect(typing) { focus.requestFocus() }
    val density = LocalDensity.current
    // The line that is typed is followed, and it is brought back from under the keyboard; a page the user moves stays where it is
    LaunchedEffect(document, typing, density) {
        val aside = with(density) { ASIDE.toPx() }
        var last: Pair<PageBox, Int>? = null
        snapshotFlow { document.annotations.cursorIn(typing) to (document.viewport?.frame?.run { height - top - bottom } ?: 0) }.collect { now ->
            // With the keyboard gone there is more room, and nothing to bring back
            val isOnlyRoom = last?.first == now.first
            val isLeft = isOnlyRoom && (now.second >= (last?.second ?: 0) || document.viewport?.isAside(page) == true)
            if (!isLeft) document.follow(page, now.first, aside)
            last = now
        }
    }
    val now = typing.now
    val color = colors.shown(OPAQUE or now.color, document.look(page), now.box.left.coerceIn(0.0, 1.0), now.box.top.coerceIn(0.0, 1.0))
    val unit = point / TEXT_UNITS
    // The size of the letters is the page's, not that of the system's settings
    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
        Box(
            Modifier.layout { measurable, constraints ->
                val margin = textMargin(now.size) * unit
                // As wide as its box, for a tap beside that is meant beside. A line that hasn't come to the edge may go on into half of the margin: here it isn't as long to the pixel
                val width = min(now.longestLine(typing.page) * unit, now.lineIn(typing.page) * unit + margin / 2)
                val content = measurable.measure(Constraints.fixedWidth(ceil(width).toInt().coerceAtLeast(1)))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val rect = document.viewport?.rect(page) ?: return@layout
                    content.place((rect.left + now.box.left * rect.width + margin).roundToInt(), (rect.top + now.box.top * rect.height + margin).roundToInt())
                }
            },
            propagateMinConstraints = true,
        ) {
            BasicTextField(
                typing.field,
                Modifier.focusRequester(focus),
                inputTransformation = InputTransformation.maxLengthTrim(MOST_SIGNS),
                textStyle = TextSetter.style(with(LocalDensity.current) { (now.size * point).toFloat().toSp() }, color),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                cursorBrush = SolidColor(color),
            )
        }
    }
}

/** More than fits on a page. */
private const val MOST_SIGNS = 10_000

/** So much room the line being typed has around it. */
private val ASIDE = 16.dp
