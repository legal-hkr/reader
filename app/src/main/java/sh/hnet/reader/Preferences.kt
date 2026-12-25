package sh.hnet.reader

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences.Key
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import sh.hnet.reader.backup.BackupSettings

// A damaged file starts over with the defaults instead of crashing every start (as Dialer)
private val Context.settings by preferencesDataStore("settings", corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() })

/** Choices the user made in the UI that outlive the process (app-private, not backed up by the system). */
class Preferences(private val context: Context) {
    /** Whether documents are remembered (SPEC §4.5). Changed through [sh.hnet.reader.data.History], which clears what is remembered. */
    val history: Flow<Boolean> = flag(HISTORY)

    /** Whether the screen stays on while a document is read (SPEC §6.13.2). */
    val screenOn: Flow<Boolean> = flag(SCREEN_ON)

    // All of them are on until turned off
    private fun flag(key: Key<Boolean>): Flow<Boolean> = context.settings.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.map { it[key] ?: true }.distinctUntilChanged()

    /** Throws when the settings can't be read: a history that may have been turned off isn't written then. */
    suspend fun isHistoryOn(): Boolean = context.settings.data.first()[HISTORY] ?: true

    suspend fun setHistory(on: Boolean) = set(HISTORY, on)

    suspend fun setScreenOn(on: Boolean) = set(SCREEN_ON, on)

    private suspend fun set(key: Key<Boolean>, on: Boolean) {
        context.settings.edit { it[key] = on }
    }

    /** Restore defaults (Settings › Reset): every setting of this store back to its default. */
    suspend fun restoreDefaults() = context.settings.edit { it.clear() }

    /** For a backup; throws when the settings can't be read, rather than giving the defaults for them. */
    suspend fun snapshot(): BackupSettings = context.settings.data.first().let { BackupSettings(screenOn = it[SCREEN_ON] ?: true, history = it[HISTORY] ?: true) }

    /** A backup's settings in place of these; one it doesn't have goes back to its default. The history switch is the caller's. */
    suspend fun replace(settings: BackupSettings) {
        context.settings.edit { stored ->
            val history = stored[HISTORY]
            stored.clear()
            history?.let { stored[HISTORY] = it }
            settings.screenOn?.let { stored[SCREEN_ON] = it }
        }
    }

    private companion object {
        val HISTORY = booleanPreferencesKey("history")
        val SCREEN_ON = booleanPreferencesKey("screen_on")
    }
}
