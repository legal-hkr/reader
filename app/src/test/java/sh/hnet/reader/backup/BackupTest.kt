package sh.hnet.reader.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {
    private val backup = BackupFile(appVersion = "0.1.0", appVersionCode = 1, createdAt = "2026-12-25T14:00:00Z", settings = BackupSettings(singlePage = true, darkPages = true, volumeKeys = true, screenOn = false, screenOnMinutes = 4, highlighter = "blue", pen = "green", penWidth = "thick", textInk = "black", textSize = "large", textBackground = false, history = true))

    @Test
    fun comesBackAsItWas() = assertEquals(BackupCheck.Valid(backup), Backup.check(Backup.encode(backup)))

    @Test
    fun withoutSettings() {
        val check = Backup.check("""{"format":"sh.hnet.reader.backup","formatVersion":1,"appVersion":"0.4.0","appVersionCode":9,"createdAt":""}""")
        assertNull((check as BackupCheck.Valid).backup.settings)
    }

    @Test
    fun settingsItDoesNotKnow() {
        val check = Backup.check("""{"format":"sh.hnet.reader.backup","formatVersion":1,"appVersion":"0.4.0","appVersionCode":9,"createdAt":"","settings":{"history":false,"ink":"red"},"more":[1]}""")
        assertEquals(BackupSettings(history = false), (check as BackupCheck.Valid).backup.settings)
    }

    @Test
    fun otherFiles() {
        for (text in listOf("", "no", "[]", "{}", """{"format":"sh.hnet.news.backup","formatVersion":1}""", """{"format":{}}""", """{"format":"sh.hnet.reader.backup"}""", """{"format":"sh.hnet.reader.backup","formatVersion":1}""", """{"format":"sh.hnet.reader.backup","formatVersion":{}}""")) {
            assertTrue(text, Backup.check(text) is BackupCheck.NotOurs)
        }
        assertEquals(BackupCheck.Newer(2), Backup.check("""{"format":"sh.hnet.reader.backup","formatVersion":2}"""))
    }
}
