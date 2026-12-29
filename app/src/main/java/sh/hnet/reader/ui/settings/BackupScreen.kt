@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.reader.ui.settings

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.unit.dp
import androidx.core.text.htmlEncode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.hnet.reader.R
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.backup.BackupCheck
import sh.hnet.reader.backup.BackupManager
import sh.hnet.reader.ui.components.ConfirmDestructiveDialog
import sh.hnet.reader.ui.components.Messages
import sh.hnet.reader.ui.components.RowIcon
import sh.hnet.reader.ui.components.SettingsDescription
import sh.hnet.reader.ui.components.SettingsGroup
import sh.hnet.reader.ui.components.SettingsPage
import sh.hnet.reader.ui.components.boldNamesResource
import sh.hnet.reader.ui.components.settingsRowColors
import sh.hnet.reader.ui.reading.describe

/** The picker's types for a backup: JSON plus what files often arrive as. */
private val BACKUP_MIME_TYPES = arrayOf("application/json", "application/octet-stream", "text/plain")

/** "reader_backup_20261116_142005.json", as the family names its backups. */
private fun backupFileName(): String = "reader_backup_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.json"

/** "16 Nov 2026, 14:20" in the app's language. */
private fun backupDate(context: Context, millis: Long): String = DateUtils.formatDateTime(
    context, millis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME,
)

/** A backup's ISO date as [backupDate], or as written when it can't be read. */
private fun backupDate(context: Context, iso: String): String = runCatching { backupDate(context, Instant.parse(iso).toEpochMilli()) }.getOrDefault(iso)

/** Restoring from a file: the picker, the check of the picked file, the confirmation with what the file brings, then the restore. Errors come as a snackbar with Show. */
private class RestoreAction(val pick: () -> Unit)

@Composable
private fun rememberRestoreAction(messages: Messages): RestoreAction {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    var pending by remember { mutableStateOf<BackupManager.Picked?>(null) }
    val notOurs = stringResource(R.string.error_backup_not_ours)
    val newer = stringResource(R.string.error_backup_newer)
    val unreadable = stringResource(R.string.error_backup_unreadable)
    val restored = stringResource(R.string.msg_restored)
    val restoreFailed = stringResource(R.string.error_restore)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        messages.scope.launch {
            val picked = app.backup.read(uri)
            val name = picked.fileName.htmlEncode()
            when (val check = picked.check) {
                is BackupCheck.Valid -> pending = picked
                null -> messages.fail(AnnotatedString.fromHtml(unreadable.format(name)).text, picked.details.orEmpty())
                is BackupCheck.NotOurs -> messages.fail(AnnotatedString.fromHtml(notOurs.format(name)).text, check.details)
                is BackupCheck.Newer -> messages.fail(newer, "formatVersion ${check.formatVersion}")
            }
        }
    }

    pending?.let { picked ->
        val backup = (picked.check as BackupCheck.Valid).backup
        ConfirmDestructiveDialog(
            icon = R.drawable.ic_settings_backup_restore,
            title = AnnotatedString(stringResource(R.string.title_restore_confirm)),
            confirmLabel = stringResource(R.string.button_restore),
            onConfirm = {
                pending = null
                messages.scope.launch {
                    try {
                        // To its end, also when the page is left meanwhile
                        app.appScope.async { app.backup.restore(backup) }.await()
                        messages.say(restored)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The settings couldn't be written (a full disk), or the history not cleared
                        messages.fail(restoreFailed, e.describe())
                    }
                }
            },
            onDismiss = { pending = null },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(boldNamesResource(R.string.msg_restore_from, picked.fileName, backupDate(context, backup.createdAt), backup.appVersion))
                Text(stringResource(R.string.msg_restore_replaces))
                // What that switch does by itself, but there it can be undone
                if (backup.settings?.history == false) Text(stringResource(R.string.msg_restore_clears_history))
            }
        }
    }
    return remember(picker) { RestoreAction { picker.launch(BACKUP_MIME_TYPES) } }
}

/** Settings › Backup (SPEC §6.13.4), the family's page: what a backup holds and what it doesn't, Create a backup and Restore from a backup. */
@Composable
fun BackupScreen(onBack: () -> Unit, messages: Messages) {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    val lastBackup by app.backup.lastBackup.collectAsStateWithLifecycle()
    var saving by remember { mutableStateOf(false) }
    val savedText = stringResource(R.string.msg_backup_saved)
    val writeError = stringResource(R.string.error_backup_write)
    val restore = rememberRestoreAction(messages)

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        messages.scope.launch {
            // The row shows Saving… only when it takes a moment
            val indicator = launch { delay(300); saving = true }
            val result = app.backup.create(uri)
            indicator.cancel()
            saving = false
            when (result) {
                is BackupManager.Created.Saved -> messages.say(AnnotatedString.fromHtml(savedText.format(result.fileName.htmlEncode())).text)
                is BackupManager.Created.Failed -> messages.fail(AnnotatedString.fromHtml(writeError.format(result.fileName.htmlEncode())).text, result.details)
            }
        }
    }

    SettingsPage(title = stringResource(R.string.title_backup), onBack = onBack) {
        SettingsDescription(stringResource(R.string.msg_backup_intro))
        SettingsGroup {
            row { shapes ->
                CreateBackupRow(shapes, saving, lastBackup?.let { stringResource(R.string.label_last_backup, backupDate(context, it)) } ?: stringResource(R.string.label_no_backup)) {
                    create.launch(backupFileName())
                }
            }
            row { shapes ->
                SegmentedListItem(
                    onClick = restore.pick,
                    shapes = shapes,
                    colors = settingsRowColors(),
                    leadingContent = { RowIcon(R.drawable.ic_settings_backup_restore) },
                    supportingContent = { Text(stringResource(R.string.desc_restore_backup)) },
                ) {
                    Text(stringResource(R.string.label_restore_backup))
                }
            }
        }
    }
}

@Composable
private fun CreateBackupRow(shapes: ListItemShapes, saving: Boolean, supporting: String, onClick: () -> Unit) {
    val savingText = stringResource(R.string.label_saving_backup)
    SegmentedListItem(
        onClick = onClick,
        enabled = !saving,
        shapes = shapes,
        colors = settingsRowColors(),
        leadingContent = {
            if (saving) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(40.dp)) }
            else RowIcon(R.drawable.ic_save)
        },
        supportingContent = { Text(if (saving) savingText else supporting) },
        modifier = Modifier.semantics { if (saving) stateDescription = savingText },
    ) {
        Text(stringResource(R.string.label_create_backup))
    }
}
