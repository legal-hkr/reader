package sh.hnet.reader.backup

import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import sh.hnet.reader.BuildConfig
import sh.hnet.reader.ReaderApplication
import sh.hnet.reader.ui.reading.describe

/** Backup and restore (SPEC §6.13.4), as the family's: writes a file the user picked and reads one back; a restore replaces the settings with the file's. Nothing is logged. */
class BackupManager(private val app: ReaderApplication, private val stamps: SharedPreferences) {
    private val resolver = app.contentResolver
    private val _lastBackup = MutableStateFlow(stamps.getLong(LAST_BACKUP, 0L).takeIf { it > 0 })

    /** When the last backup was saved on this phone; null before the first. Not a setting. */
    val lastBackup: StateFlow<Long?> = _lastBackup.asStateFlow()

    sealed interface Created {
        data class Saved(val fileName: String) : Created
        data class Failed(val fileName: String, val details: String) : Created
    }

    /** A picked file: checked ([check]), or not readable at all ([check] null, with [details]). */
    data class Picked(val fileName: String, val check: BackupCheck?, val details: String? = null)

    suspend fun create(uri: Uri): Created {
        return withContext(Dispatchers.IO) {
            val fileName = displayName(uri) ?: uri.lastPathSegment.orEmpty()
            try {
                val text = Backup.encode(snapshot())
                (resolver.openOutputStream(uri, "wt") ?: throw IOException("No output")).use { it.write(text.toByteArray()) }
                val now = System.currentTimeMillis()
                stamps.edit { putLong(LAST_BACKUP, now) }
                _lastBackup.value = now
                Created.Saved(fileName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Other apps' providers fail in every way there is
                Created.Failed(fileName, e.describe())
            }
        }
    }

    /** Reads the picked file once and checks it; nothing changes yet. */
    suspend fun read(uri: Uri): Picked = withContext(Dispatchers.IO) {
        val fileName = displayName(uri) ?: uri.lastPathSegment.orEmpty()
        try {
            val bytes = (resolver.openInputStream(uri) ?: throw IOException("No input")).use { input ->
                val read = input.readNBytes(MAX_BYTES + 1)
                if (read.size > MAX_BYTES) return@withContext Picked(fileName, BackupCheck.NotOurs("Larger than ${MAX_BYTES / 1_048_576} MB"))
                read
            }
            Picked(fileName, Backup.check(bytes.toString(Charsets.UTF_8)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Picked(fileName, null, e.describe())
        }
    }

    /** Replaces the settings with the backup's. A history turned off there is turned off and cleared here, as by its switch, but without Undo: the dialog has said so. */
    suspend fun restore(backup: BackupFile) {
        val settings = backup.settings ?: return
        app.preferences.replace(settings)
        when (settings.history) {
            true -> app.history.turnOn()
            false -> app.forgetAll(app.history.turnOff())
            null -> Unit
        }
    }

    private suspend fun snapshot() = BackupFile(
        appVersion = BuildConfig.VERSION_NAME.removePrefix("v"),
        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
        createdAt = Instant.now().toString(),
        settings = app.preferences.snapshot(),
    )

    /** The name the picker shows for [uri]; null when its provider doesn't say. Never logged. */
    private fun displayName(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val LAST_BACKUP = "last_backup"
        /** Far above any real backup. */
        const val MAX_BYTES = 1_048_576
    }
}
