@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.reading

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import sh.hnet.reader.annotations.HighlighterInk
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

/** The tools and their inks, or what can be done with the highlight that is selected. The same height either way, so that the page stays where it is. */
@Composable
fun AnnotationPanel(annotations: DocumentAnnotations, insets: WindowInsets, onInk: (HighlighterInk) -> Unit, modifier: Modifier = Modifier) {
    val enabled = !annotations.isSaving
    val chosen = annotations.chosen
    val window = LocalWindowInfo.current.containerDpSize
    Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        val room = Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = 16.dp, vertical = 8.dp)
        val tool = @Composable {
            if (chosen == null) HighlighterButton(annotations.marks, enabled) { annotations.marks = it }
            else FilledTonalButton(onClick = annotations::delete, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Text(stringResource(R.string.tooltip_delete), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
        }
        val inks = @Composable {
            Inks(if (chosen == null) annotations.ink.color else chosen.color, enabled) {
                if (chosen != null) return@Inks annotations.recolor(it)
                onInk(it)
                // A color is taken to mark with it
                annotations.marks = true
            }
        }
        if (window.width > window.height) Row(room, horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            tool()
            inks()
        } else Column(room, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tool()
            inks()
        }
    }
}

@Composable
private fun HighlighterButton(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    // One container level above the panel, as Gallery's tools: M3's own is that very color
    ToggleButton(checked, onChange, enabled = enabled, colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Icon(painterResource(R.drawable.ic_ink_highlighter), contentDescription = null, modifier = Modifier.size(ToggleButtonDefaults.IconSize))
        Text(stringResource(R.string.tool_highlighter), modifier = Modifier.padding(start = ToggleButtonDefaults.IconSpacing), maxLines = 1)
    }
}

@get:StringRes
private val HighlighterInk.label: Int
    get() = when (this) {
        HighlighterInk.YELLOW -> R.string.color_yellow
        HighlighterInk.GREEN -> R.string.color_green
        HighlighterInk.BLUE -> R.string.color_blue
        HighlighterInk.PINK -> R.string.color_pink
    }

/** The inks as Gallery has them: the chosen one with a ring. [color]: the one of now, which may be another program's. */
@Composable
private fun Inks(color: Int, enabled: Boolean, onChoose: (HighlighterInk) -> Unit) {
    Row(Modifier.selectableGroup()) {
        for (ink in HighlighterInk.entries) {
            val isChosen = ink.color == color
            val name = stringResource(ink.label)
            Box(Modifier.size(width = 52.dp, height = 48.dp).selectable(isChosen, enabled = enabled, role = Role.RadioButton) { onChoose(ink) }.semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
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
