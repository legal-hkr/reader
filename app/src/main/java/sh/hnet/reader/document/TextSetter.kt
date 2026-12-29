package sh.hnet.reader.document

import android.content.Context
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import sh.hnet.reader.annotations.TextBox
import sh.hnet.reader.annotations.TextExtent
import sh.hnet.reader.annotations.TextPage
import sh.hnet.reader.annotations.lineIn
import sh.hnet.reader.annotations.textMargin
import sh.hnet.reader.structure.TEXT_UNITS
import sh.hnet.reader.structure.textUnits

/** Sets the texts that are written on pages, for the screen and for the file by the same rules and in the same measure, [TEXT_UNITS] to a point: their lines break at the same places (LOGIKA §5i, T1, T2). */
class TextSetter(private val context: Context) {
    // For the main thread alone: what it keeps isn't made for several
    private var kept: Pair<Any, TextMeasurer>? = null

    /** Made anew when the user has set the system to bold letters or to other languages: those choose the fonts, and a measurer asks only once. */
    private val onScreen: TextMeasurer
        get() {
            val now = context.resources.configuration.run { fontWeightAdjustment to locales }
            return (kept?.takeIf { it.first == now } ?: (now to measurer(KEPT)).also { kept = it }).second
        }

    private fun measurer(kept: Int) = TextMeasurer(createFontFamilyResolver(context), LocaleList(context.resources.configuration.locales.toLanguageTags()), Density(1f), LayoutDirection.Ltr, kept)

    /** On the main thread. */
    fun set(text: String, size: Double, width: Int): TextLayoutResult = onScreen.set(text, size, width)

    /** The same, only how large it is. */
    fun measure(text: String, size: Double, width: Int): TextExtent = set(text, size, width).size.let { TextExtent(it.width, it.height) }

    /** A document of one page with nothing on it but [text], for a box of so many points. On any thread. */
    fun draw(text: TextBox, width: Double, height: Double): ByteArray {
        // The box is a part of its page, whose size only the caller knows
        val page = TextPage(width / text.box.width, height / text.box.height)
        val layout = measurer(0).set(text.text, text.size, text.lineIn(page))
        val margin = textMargin(text.size).toFloat()
        val document = PdfDocument()
        try {
            val sheet = document.startPage(PdfDocument.PageInfo.Builder(textUnits(width), textUnits(height), 1).create())
            sheet.canvas.translate(margin, margin)
            // The box was made for these letters. Should the fonts have changed since, the text gets smaller rather than lose its last line
            val room = textUnits(height) - 2 * margin
            if (layout.size.height > room + 1) (room / layout.size.height).let { sheet.canvas.scale(it, it) }
            layout.multiParagraph.paint(Canvas(sheet.canvas), Color(OPAQUE or text.color))
            document.finishPage(sheet)
            return ByteArrayOutputStream().also(document::writeTo).toByteArray()
        } finally {
            document.close()
        }
    }

    private fun TextMeasurer.set(text: String, size: Double, width: Int) = measure(text, style((size * TEXT_UNITS).sp), TextOverflow.Visible, constraints = Constraints(maxWidth = width.coerceAtLeast(1)))

    companion object {
        /** How every text is written, wherever it is laid out. The letters grow evenly with their size, so that the same line is as long in every measure; which way a line runs is decided by what is in it. */
        fun style(size: TextUnit, color: Color = Color.Unspecified) = TextStyle(color = color, fontSize = size, textMotion = TextMotion.Animated, textDirection = TextDirection.Content)

        private const val KEPT = 64
        private const val OPAQUE = 0xFF shl 24
    }
}
