package sh.hnet.reader.ui.components

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattingTest {
    @Test
    fun datesAreInTheLanguageOfTheTexts() {
        assertEquals(Locale.UK, localeOfTexts(Locale.UK, "en"))
        assertEquals(Locale.forLanguageTag("de-AT"), localeOfTexts(Locale.forLanguageTag("de-AT"), "de"))
        // A language the app doesn't have, and one written in other signs than its Chinese
        assertEquals("en", localeOfTexts(Locale.ITALY, "en").language)
        assertEquals("en", localeOfTexts(Locale.TAIWAN, "en").language)
    }
}
