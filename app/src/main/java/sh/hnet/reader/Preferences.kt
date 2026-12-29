package sh.hnet.reader

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences as Stored
import androidx.datastore.preferences.core.Preferences.Key
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import sh.hnet.reader.annotations.HighlighterInk
import sh.hnet.reader.annotations.PenInk
import sh.hnet.reader.annotations.PenWidth
import sh.hnet.reader.annotations.TextLook
import sh.hnet.reader.annotations.TextSize
import sh.hnet.reader.backup.BackupSettings

// A damaged file starts over with the defaults instead of crashing every start (as Dialer)
private val Context.settings by preferencesDataStore("settings", corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() })

/** Choices the user made in the UI that outlive the process (app-private, not backed up by the system). */
class Preferences(private val context: Context) {
    /** The defaults when the settings can't be read, until they can: a failed read doesn't end it. */
    private val stored: Flow<Stored> = context.settings.data.retryWhen { cause, attempt ->
        if (cause !is IOException) return@retryWhen false
        emit(emptyPreferences())
        delay(1_000 * (attempt + 1).coerceAtMost(30))
        true
    }

    /** Whether documents are remembered (SPEC §4.5). Changed through [sh.hnet.reader.data.History], which clears what is remembered. */
    val history: Flow<Boolean> = flag(HISTORY)

    /** Whether pages are dark, unless something else is chosen for a document (SPEC §6.4). */
    val darkPages: Flow<Boolean> = flag(DARK_PAGES, missing = false)

    /** Whether one page is shown at a time, unless something else is chosen for a document (SPEC §6.13.2). */
    val singlePage: Flow<Boolean> = flag(SINGLE_PAGE, missing = false)

    /** Whether the volume keys turn pages (LOGIKA §5h, G). */
    val volumeKeys: Flow<Boolean> = flag(VOLUME_KEYS, missing = false)

    /** Whether the screen stays on while a document is read (SPEC §6.13.2). */
    val screenOn: Flow<Boolean> = flag(SCREEN_ON)

    /** For how long after the last touch it stays on, in minutes. */
    val screenOnMinutes: Flow<Int> = stored.map { it.minutes }.distinctUntilChanged()

    /** The highlighter's ink used last (SPEC §6.12.3). */
    val highlighter: Flow<HighlighterInk> = stored.map { HighlighterInk.named(it[HIGHLIGHTER]) }.distinctUntilChanged()

    /** The same of the pen, with how thick it draws. */
    val pen: Flow<PenInk> = stored.map { PenInk.named(it[PEN]) }.distinctUntilChanged()
    val penWidth: Flow<PenWidth> = stored.map { PenWidth.named(it[PEN_WIDTH]) }.distinctUntilChanged()

    /** How texts are written, as they were last. */
    val textLook: Flow<TextLook> = stored.map { it.textLook }.distinctUntilChanged()

    private fun flag(key: Key<Boolean>, missing: Boolean = true): Flow<Boolean> = stored.map { it[key] ?: missing }.distinctUntilChanged()

    /** Throws when the settings can't be read: a history that may have been turned off isn't written then. */
    suspend fun isHistoryOn(): Boolean = context.settings.data.first()[HISTORY] ?: true

    suspend fun setHistory(on: Boolean) = set(HISTORY, on)

    suspend fun setDarkPages(on: Boolean) = set(DARK_PAGES, on)

    suspend fun setSinglePage(on: Boolean) = set(SINGLE_PAGE, on)

    suspend fun setVolumeKeys(on: Boolean) = set(VOLUME_KEYS, on)

    suspend fun setScreenOn(on: Boolean) = set(SCREEN_ON, on)

    suspend fun setScreenOnMinutes(minutes: Int) {
        context.settings.edit { it[SCREEN_ON_TIME] = minutes.coerceIn(SCREEN_ON_RANGE) }
    }

    suspend fun setHighlighter(ink: HighlighterInk) {
        context.settings.edit { it[HIGHLIGHTER] = ink.id }
    }

    suspend fun setPen(ink: PenInk) {
        context.settings.edit { it[PEN] = ink.id }
    }

    suspend fun setPenWidth(width: PenWidth) {
        context.settings.edit { it[PEN_WIDTH] = width.id }
    }

    suspend fun setTextLook(look: TextLook) {
        context.settings.edit {
            it[TEXT_INK] = look.ink
            it[TEXT_SIZE] = look.size.id
            it[TEXT_BACKGROUND] = look.hasBackground
        }
    }

    private suspend fun set(key: Key<Boolean>, on: Boolean) {
        context.settings.edit { it[key] = on }
    }

    /** Restore defaults (Settings › Reset): every setting of this store back to its default. Only a history that is off stays off: nobody's documents begin to be remembered by the way. */
    suspend fun restoreDefaults() = context.settings.edit { it.clearSettings() }

    /** For a backup; throws when the settings can't be read, rather than giving the defaults for them. */
    suspend fun snapshot(): BackupSettings = context.settings.data.first().toBackup()

    /** A backup's settings in place of these; one it doesn't have goes back to its default. The history switch is the caller's. */
    suspend fun replace(settings: BackupSettings) {
        context.settings.edit { it.takeOver(settings) }
    }

    companion object {
        const val SCREEN_ON_MINUTES = 10
        val SCREEN_ON_RANGE = 1..15

        internal val HISTORY = booleanPreferencesKey("history")
        private val DARK_PAGES = booleanPreferencesKey("dark_pages")
        private val SINGLE_PAGE = booleanPreferencesKey("single_page")
        private val VOLUME_KEYS = booleanPreferencesKey("volume_keys")
        private val SCREEN_ON = booleanPreferencesKey("screen_on")
        private val SCREEN_ON_TIME = intPreferencesKey("screen_on_minutes")
        private val HIGHLIGHTER = stringPreferencesKey("highlighter")
        private val PEN = stringPreferencesKey("pen")
        private val PEN_WIDTH = stringPreferencesKey("pen_width")
        private val TEXT_INK = stringPreferencesKey("text_ink")
        private val TEXT_SIZE = stringPreferencesKey("text_size")
        private val TEXT_BACKGROUND = booleanPreferencesKey("text_background")

        private val Stored.textLook: TextLook get() = TextLook.of(this[TEXT_INK], this[TEXT_SIZE], this[TEXT_BACKGROUND])
        private val Stored.minutes: Int get() = (this[SCREEN_ON_TIME] ?: SCREEN_ON_MINUTES).coerceIn(SCREEN_ON_RANGE)

        internal fun Stored.toBackup() = BackupSettings(
            singlePage = this[SINGLE_PAGE] ?: false,
            darkPages = this[DARK_PAGES] ?: false,
            volumeKeys = this[VOLUME_KEYS] ?: false,
            screenOn = this[SCREEN_ON] ?: true,
            screenOnMinutes = minutes,
            highlighter = HighlighterInk.named(this[HIGHLIGHTER]).id,
            pen = PenInk.named(this[PEN]).id,
            penWidth = PenWidth.named(this[PEN_WIDTH]).id,
            textInk = textLook.ink,
            textSize = textLook.size.id,
            textBackground = textLook.hasBackground,
            history = this[HISTORY] ?: true,
        )

        internal fun MutablePreferences.takeOver(settings: BackupSettings) {
            val history = this[HISTORY]
            clear()
            history?.let { this[HISTORY] = it }
            settings.singlePage?.let { this[SINGLE_PAGE] = it }
            settings.darkPages?.let { this[DARK_PAGES] = it }
            settings.volumeKeys?.let { this[VOLUME_KEYS] = it }
            settings.screenOn?.let { this[SCREEN_ON] = it }
            settings.screenOnMinutes?.let { this[SCREEN_ON_TIME] = it.coerceIn(SCREEN_ON_RANGE) }
            settings.highlighter?.let { this[HIGHLIGHTER] = HighlighterInk.named(it).id }
            settings.pen?.let { this[PEN] = PenInk.named(it).id }
            settings.penWidth?.let { this[PEN_WIDTH] = PenWidth.named(it).id }
            settings.textInk?.let { this[TEXT_INK] = TextLook.of(it, null, null).ink }
            settings.textSize?.let { this[TEXT_SIZE] = TextSize.named(it).id }
            settings.textBackground?.let { this[TEXT_BACKGROUND] = it }
        }

        internal fun MutablePreferences.clearSettings() {
            val isHistoryOff = this[HISTORY] == false
            clear()
            if (isHistoryOff) this[HISTORY] = false
        }
    }
}
