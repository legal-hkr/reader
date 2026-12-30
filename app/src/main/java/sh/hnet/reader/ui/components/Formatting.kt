package sh.hnet.reader.ui.components

import android.annotation.SuppressLint
import android.os.LocaleList
import android.content.Context
import android.content.res.Configuration
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.core.text.htmlEncode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import sh.hnet.reader.R

/** The language dates and numbers are written in: that of the texts around them. A phone set to a language the app doesn't have shows it in English. */
@Composable
fun appLocale(): Locale = localeOfTexts(LocalConfiguration.current.locales[0], stringResource(R.string.app_locale))

/** The [phone]'s own locale when it is in the language of the [texts], for the order and signs of its region. */
fun localeOfTexts(phone: Locale, texts: String): Locale = if (phone.language == texts) phone else Locale.forLanguageTag(texts)

/** A moment by the parts named in the [skeleton] and the time, with the phone's 12 or 24 hours. */
fun formatMoment(context: Context, moment: Instant, skeleton: String, locale: Locale): String {
    val pattern = DateFormat.getBestDateTimePattern(locale, skeleton + if (DateFormat.is24HourFormat(context)) "Hm" else "hm")
    return DateTimeFormatter.ofPattern(pattern, locale).format(moment.atZone(ZoneId.systemDefault()))
}

/** The size of a file: "2.4 MB". The app is given out whole, never in parts by language, which is what lint worries about. */
@SuppressLint("AppBundleLocaleChanges")
@Composable
fun formatSize(bytes: Long): String = Formatter.formatFileSize(LocalContext.current.createConfigurationContext(Configuration().apply { setLocales(LocaleList(appLocale())) }), bytes)

/** A count in the locale's format ("8,214", "8 214"). */
@Composable
fun formatCount(value: Int): String = NumberFormat.getIntegerInstance(appLocale()).format(value)

/** A string whose arguments (names the user gave) are escaped and set in bold by its own `<b>` tags. */
@Composable
fun boldNamesResource(@StringRes id: Int, vararg names: String): AnnotatedString =
    AnnotatedString.fromHtml(stringResource(id, *names.map { it.htmlEncode() }.toTypedArray()))
