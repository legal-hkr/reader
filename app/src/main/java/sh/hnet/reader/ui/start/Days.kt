package sh.hnet.reader.ui.start

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import sh.hnet.reader.R

/** How a day is said in the history (SPEC §6.1.1). */
enum class DayName { TODAY, YESTERDAY, WEEKDAY, DATE, DATE_WITH_YEAR }

/** A day later than [today] (the clock was set back) counts as today. */
fun dayName(day: LocalDate, today: LocalDate): DayName {
    val days = ChronoUnit.DAYS.between(day, today)
    return when {
        days <= 0 -> DayName.TODAY
        days == 1L -> DayName.YESTERDAY
        days <= 6 -> DayName.WEEKDAY
        day.year == today.year -> DayName.DATE
        else -> DayName.DATE_WITH_YEAR
    }
}

/** The day of a moment, as it stands inside a sentence: "yesterday", "Monday", "December 19". */
@Composable
fun dayText(millis: Long, today: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    val day = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (dayName(day, today)) {
        DayName.TODAY -> stringResource(R.string.label_day_today)
        DayName.YESTERDAY -> stringResource(R.string.label_day_yesterday)
        DayName.WEEKDAY -> day.inWords("EEEE", locale)
        DayName.DATE -> day.inWords("MMMMd", locale)
        DayName.DATE_WITH_YEAR -> day.inWords("yMMMMd", locale)
    }
}

private fun LocalDate.inWords(skeleton: String, locale: Locale): String = format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))
