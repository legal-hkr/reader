package sh.hnet.reader

import androidx.datastore.preferences.core.mutablePreferencesOf
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import sh.hnet.reader.Preferences.Companion.clearSettings
import sh.hnet.reader.Preferences.Companion.takeOver
import sh.hnet.reader.Preferences.Companion.toBackup
import sh.hnet.reader.backup.BackupSettings

class PreferencesTest {
    /** Every setting other than its default. The history is the caller's in a restore. */
    private val other = BackupSettings(singlePage = true, darkPages = true, volumeKeys = true, screenOn = false, screenOnMinutes = 4, highlighter = "blue", pen = "green", penWidth = "thick", textInk = "red", textSize = "large", textBackground = false, history = true)
    private val defaults = mutablePreferencesOf().toBackup()

    @Test
    fun aRestoreBringsEverySettingBack() {
        // One forgotten in either direction would come out as its default
        for (field in BackupSettings::class.java.declaredFields.filter { it.name != "history" && !Modifier.isStatic(it.modifiers) }) {
            field.isAccessible = true
            assertNotEquals(field.name, field.get(defaults), field.get(other))
        }
        val stored = mutablePreferencesOf()
        stored.takeOver(other)
        assertEquals(other, stored.toBackup())
    }

    @Test
    fun whatABackupDoesNotHaveIsTheDefault() {
        val stored = mutablePreferencesOf()
        stored.takeOver(other)
        stored.takeOver(BackupSettings())
        assertEquals(defaults, stored.toBackup())
    }

    @Test
    fun aHistoryThatIsOffStaysOff() {
        val stored = mutablePreferencesOf()
        stored.takeOver(other)
        stored.clearSettings()
        assertEquals(defaults, stored.toBackup())
        val off = mutablePreferencesOf(Preferences.HISTORY to false)
        off.takeOver(other)
        assertEquals(other.copy(history = false), off.toBackup())
        off.clearSettings()
        assertEquals(defaults.copy(history = false), off.toBackup())
    }
}
