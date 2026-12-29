@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sh.hnet.reader.R
import sh.hnet.reader.annotations.Drawing
import sh.hnet.reader.annotations.ForeignMark
import sh.hnet.reader.annotations.Highlight
import sh.hnet.reader.annotations.HighlighterInk
import sh.hnet.reader.annotations.Ink
import sh.hnet.reader.annotations.PenInk
import sh.hnet.reader.annotations.PenWidth
import sh.hnet.reader.ui.components.DialogConfirmButton
import sh.hnet.reader.ui.components.DialogDismissButton
import sh.hnet.reader.ui.components.TooltipIconButton

/** The bar of the frame in which annotations are made (SPEC §6.12.1). */
@Composable
fun AnnotationTopBar(annotations: DocumentAnnotations, insets: WindowInsets, onClose: () -> Unit, onSave: () -> Unit) {
    val isSaving = annotations.isSaving
    TopAppBar(
        title = {},
        navigationIcon = { TooltipIconButton(R.drawable.ic_close, stringResource(R.string.content_description_close_annotations), onClose, enabled = !isSaving) },
        actions = {
            TooltipIconButton(R.drawable.ic_undo, stringResource(R.string.content_description_undo), annotations::undo, enabled = !isSaving && annotations.canUndo)
            TooltipIconButton(R.drawable.ic_redo, stringResource(R.string.content_description_redo), annotations::redo, enabled = !isSaving && annotations.steps.canRedo)
            Button(onClick = onSave, enabled = !isSaving && annotations.isChanged, modifier = Modifier.padding(horizontal = 8.dp)) {
                if (isSaving) LoadingIndicator(Modifier.padding(end = 8.dp).size(20.dp))
                Text(stringResource(if (isSaving) R.string.button_saving else if (annotations.toCopy) R.string.button_save_copy else R.string.button_save))
            }
        },
        windowInsets = insets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

/** The tools, and under them the widths and inks of the one in hand, or what can be done with the annotation that is selected. The same height either way, so that the page stays where it is. */
@Composable
fun AnnotationPanel(annotations: DocumentAnnotations, insets: WindowInsets, onInk: (Ink) -> Unit, onWidth: (PenWidth) -> Unit, modifier: Modifier = Modifier) {
    val enabled = !annotations.isSaving
    val chosen = annotations.chosen
    val window = LocalWindowInfo.current.containerDpSize
    Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        val room = Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = 16.dp, vertical = 8.dp)
        val options = @Composable {
            Row(Modifier.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (chosen != null) {
                    when (chosen) {
                        is Highlight -> Inks(HighlighterInk.entries, chosen.color, enabled, annotations::recolor)
                        is Drawing -> Inks(PenInk.entries, chosen.color, enabled, annotations::recolor)
                        is ForeignMark -> Unit
                    }
                    TooltipIconButton(R.drawable.ic_delete, stringResource(R.string.tooltip_delete), annotations::delete, enabled, IconButtonDefaults.filledTonalIconButtonColors())
                } else when (annotations.tool) {
                    Tool.HIGHLIGHTER -> Inks(HighlighterInk.entries, annotations.ink.color, enabled, onInk)
                    Tool.PEN -> {
                        Widths(annotations.penWidth, enabled, onWidth)
                        Inks(PenInk.entries, annotations.penInk.color, enabled, onInk)
                    }
                    // Without a question: Undo brings them back
                    Tool.SELECT, Tool.ERASER -> FilledTonalButton(onClick = annotations::clear, enabled = enabled && annotations.canClear) {
                        Icon(painterResource(R.drawable.ic_delete_sweep), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Text(stringResource(R.string.button_delete_all_annotations), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                }
            }
        }
        if (window.width > window.height) Row(room.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            Tools(annotations.tool, enabled, annotations::choose)
            options()
        } else Column(room, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Tools(annotations.tool, enabled, annotations::choose)
            options()
        }
    }
}

@get:StringRes
private val Tool.label: Int
    get() = when (this) {
        Tool.SELECT -> R.string.tool_select
        Tool.HIGHLIGHTER -> R.string.tool_highlighter
        Tool.PEN -> R.string.tool_pen
        Tool.ERASER -> R.string.tool_eraser
    }

@get:DrawableRes
private val Tool.icon: Int
    get() = when (this) {
        Tool.SELECT -> R.drawable.ic_drag_pan
        Tool.HIGHLIGHTER -> R.drawable.ic_ink_highlighter
        Tool.PEN -> R.drawable.ic_ink_pen
        Tool.ERASER -> R.drawable.ic_ink_eraser
    }

/** Gallery's connected tools, but all by their icons alone: with a name there is no room for the fifth one (deviation from SPEC §6.12.2). A tap on the one in hand puts it down, and then the finger selects. */
@Composable
private fun Tools(inHand: Tool, enabled: Boolean, onChoose: (Tool) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        for (tool in Tool.entries) {
            val name = stringResource(tool.label)
            TooltipBox(
                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                tooltip = { PlainTooltip { Text(name) } },
                state = rememberTooltipState(),
            ) {
                ToggleButton(
                    checked = tool == inHand,
                    onCheckedChange = { onChoose(if (it) tool else Tool.SELECT) },
                    enabled = enabled,
                    shapes = when (tool) {
                        Tool.entries.first() -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        Tool.entries.last() -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    // One container level above the panel, as Gallery's tools: M3's own is that very color
                    colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(width = 56.dp, height = 48.dp).semantics { contentDescription = name },
                ) {
                    Icon(painterResource(tool.icon), contentDescription = null, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@get:StringRes
private val PenWidth.label: Int
    get() = when (this) {
        PenWidth.THIN -> R.string.content_description_size_small
        PenWidth.MEDIUM -> R.string.content_description_size_medium
        PenWidth.THICK -> R.string.content_description_size_large
    }

/** The widths of the pen as dots, as Gallery has them. */
@Composable
private fun Widths(width: PenWidth, enabled: Boolean, onChoose: (PenWidth) -> Unit) {
    Row(Modifier.selectableGroup()) {
        for (one in PenWidth.entries) {
            val isChosen = one == width
            val name = stringResource(one.label)
            Box(Modifier.size(width = 40.dp, height = 48.dp).selectable(isChosen, enabled = enabled, role = Role.RadioButton) { onChoose(one) }.semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
                if (isChosen) Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape))
                Box(Modifier.size((6 + one.ordinal * 5).dp).background(if (isChosen) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
            }
        }
    }
}

@get:StringRes
private val Ink.label: Int
    get() = when (this) {
        HighlighterInk.YELLOW -> R.string.color_yellow
        HighlighterInk.GREEN, PenInk.GREEN -> R.string.color_green
        HighlighterInk.BLUE, PenInk.BLUE -> R.string.color_blue
        HighlighterInk.PINK -> R.string.color_pink
        PenInk.BLACK -> R.string.color_black
        PenInk.RED -> R.string.color_red
    }

/** The inks as Gallery has them: the chosen one with a ring. [color]: the one of now, which may be another program's. */
@Composable
private fun Inks(inks: List<Ink>, color: Int, enabled: Boolean, onChoose: (Ink) -> Unit) {
    Row(Modifier.selectableGroup()) {
        for (ink in inks) {
            val isChosen = ink.color == color
            val name = stringResource(ink.label)
            Box(Modifier.size(48.dp).selectable(isChosen, enabled = enabled, role = Role.RadioButton) { onChoose(ink) }.semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
                if (isChosen) Box(Modifier.size(40.dp).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape))
                // Part of the document, as the paper is: the same in every theme (SPEC §6.12.3)
                Box(Modifier.size(32.dp).background(Color(OPAQUE or ink.color), CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
            }
        }
    }
}

/** What is asked before the first annotation. [onAnswer]: whether they go into a copy. */
@Composable
fun AnnotatingDialog(question: AnnotatingQuestion, onAnswer: (toCopy: Boolean) -> Unit, onDismiss: () -> Unit) {
    val isSigned = question == AnnotatingQuestion.SIGNED
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isSigned) R.string.title_signed else R.string.title_annotate_copy)) },
        text = { Text(stringResource(if (isSigned) R.string.msg_signed else R.string.msg_annotate_copy)) },
        dismissButton = {
            DialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.button_cancel)) }
            if (isSigned) OutlinedButton(onClick = { onAnswer(false) }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(stringResource(R.string.button_change_original)) }
        },
        confirmButton = { DialogConfirmButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.button_add_to_copy)) } },
    )
}

@Composable
fun DiscardAnnotationsDialog(onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.title_discard_changes)) },
        text = { Text(stringResource(R.string.desc_discard_annotations)) },
        dismissButton = { DialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.button_keep_editing)) } },
        confirmButton = { DialogConfirmButton(onClick = onDiscard) { Text(stringResource(R.string.button_discard)) } },
    )
}

/** Only a part of the new document has reached the original (SPEC §6.12.6). Put off, it is asked again when the document is opened. */
@Composable
fun UnfinishedDialog(onSaveCopy: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_error), contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.title_original_incomplete)) },
        text = { Text(stringResource(R.string.msg_original_incomplete)) },
        confirmButton = { DialogConfirmButton(onClick = onSaveCopy) { Text(stringResource(R.string.button_save_copy)) } },
    )
}
