package sh.hnet.reader.ui.start

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class DaysTest {
    @Test
    fun names() {
        val today = LocalDate.of(2027, 1, 3)
        assertEquals(DayName.TODAY, dayName(today, today))
        // The clock was set back
        assertEquals(DayName.TODAY, dayName(today.plusDays(1), today))
        assertEquals(DayName.YESTERDAY, dayName(today.minusDays(1), today))
        assertEquals(DayName.WEEKDAY, dayName(today.minusDays(6), today))
        assertEquals(DayName.DATE_WITH_YEAR, dayName(today.minusDays(7), today))
        assertEquals(DayName.DATE, dayName(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 25)))
    }
}
