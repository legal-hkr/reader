package sh.hnet.reader.structure

import kotlin.math.abs
import kotlin.math.ceil
import sh.hnet.reader.pages.PageBox

/** What a text is written with: its [size] in points of the page, the ink's [color] as 0xRRGGBB. [isFixed]: its width was set by hand, so it doesn't grow with what is typed. */
data class TextShape(val color: Int, val size: Double, val hasBackground: Boolean, val isFixed: Boolean)

/** So many units of a drawn text are a point of the page (LOGIKA §5i, T2): the finer, the less is lost where the system counts in whole ones. */
const val TEXT_UNITS = 10

/** The size of the page a text of so many points is drawn on, in [TEXT_UNITS]. */
fun textUnits(points: Double): Int = ceil(points * TEXT_UNITS).toInt().coerceAtLeast(1)

/** A text as the file has it (LOGIKA §5i, T3), in a [box] of the page as it is seen. [drawn]: a document of one page that shows it, from its upper left corner on, [TEXT_UNITS] to a point. */
fun text(page: Int, on: PdfPage, box: PageBox, text: String, shape: TextShape, drawn: ByteArray): PdfEditor.Added {
    val source = PdfStructure.read(ByteArraySource(drawn), null, searches = false) ?: throw PdfFormatException("The text wasn't drawn")
    val sheet = PdfGuide(source).pages.singleOrNull() ?: throw PdfFormatException("The text wasn't drawn")
    val content = source.content((source.resolve(sheet.entry) as? PdfDictionary)?.get("Contents"), MOST_CONTENT) ?: throw PdfFormatException("The text wasn't drawn")
    val resources = source.resolve(sheet.resources) as? PdfDictionary ?: PdfDictionary(emptyMap())
    val place = on.placed(box)
    val across = place[2] - place[0]
    val up = place[3] - place[1]
    val width = on.widthOf(place)
    val height = on.heightOf(place)
    val orders = StringBuilder()
    fun order(sign: String, vararg numbers: Double) = orders.append(numbers.joinToString(" ", postfix = " $sign\n") { PdfWriting.number(it) })
    if (shape.hasBackground) {
        order("rg", 1.0, 1.0, 1.0)
        order("re", 0.0, 0.0, across, up)
        orders.append("f\n")
    }
    orders.append("q\n")
    // Upright for the reader, however the page is turned
    when (on.quarters) {
        0 -> Unit
        1 -> order("cm", 0.0, 1.0, -1.0, 0.0, height, 0.0)
        2 -> order("cm", -1.0, 0.0, 0.0, -1.0, width, height)
        else -> order("cm", 0.0, -1.0, 1.0, 0.0, 0.0, width)
    }
    order("cm", 1.0 / TEXT_UNITS, 0.0, 0.0, 1.0 / TEXT_UNITS, 0.0, height - sheet.height / TEXT_UNITS)
    return PdfEditor.Added(page, textEntries(text, shape, width, height), PdfEditor.Drawn(place, resources, orders.toString().toByteArray() + content + "\nQ\n".toByteArray(), room = doubleArrayOf(0.0, 0.0, across, up), source = source))
}

/** The same text where it looks as before, only stands elsewhere: [form] of [source] is its look. */
fun text(page: Int, on: PdfPage, box: PageBox, text: String, shape: TextShape, source: PdfStructure, form: Int): PdfEditor.Added {
    val place = on.placed(box)
    return PdfEditor.Added(page, textEntries(text, shape, on.widthOf(place), on.heightOf(place)), PdfEditor.Copied(place, source, form))
}

/** What becomes of a text of the file itself that is only moved from one [box] to another. */
fun moved(on: PdfPage, from: PageBox, box: PageBox, text: String, shape: TextShape): PdfEditor.Moved {
    val before = on.placed(from)
    val place = on.placed(box)
    return PdfEditor.Moved(place[0] - before[0], place[1] - before[1], textEntries(text, shape, on.widthOf(place), on.heightOf(place)) - "Subtype")
}

/** The size of a [place] on the page as it is seen, in points. */
private fun PdfPage.widthOf(place: DoubleArray) = if (quarters % 2 == 0) place[2] - place[0] else place[3] - place[1]
private fun PdfPage.heightOf(place: DoubleArray) = if (quarters % 2 == 0) place[3] - place[1] else place[2] - place[0]

/** All that is written about a text beside its look. */
private fun textEntries(text: String, shape: TextShape, width: Double, height: Double): Map<String, PdfObject> {
    val parts = listOf(shape.color shr 16, shape.color shr 8, shape.color).map { (it and 0xFF) / 255.0 }
    return buildMap {
        put("Subtype", PdfName("FreeText"))
        put("Contents", PdfTexts.written(text))
        // For programs that write the text anew when it is changed in them
        put("DA", PdfString("/Helv ${PdfWriting.number(shape.size)} Tf ${parts.joinToString(" ") { PdfWriting.number(it) }} rg".toByteArray()))
        put("BS", PdfDictionary(mapOf("W" to PdfNumber(0.0))))
        // The format calls the background of a text its color
        if (shape.hasBackground) put("C", PdfArray(List(3) { PdfNumber(1.0) }))
        put(TEXT_SHAPE, PdfArray(listOf(PdfNumber(shape.size), PdfNumber(width), PdfNumber(height), PdfBoolean(shape.isFixed))))
    }
}

/** What [textEntries] has written about a text of [width] and [height] as it is seen; null for one of another program, and for one that program has stretched. */
internal fun textShape(own: List<PdfObject?>?, width: Double, height: Double, color: Int?, hasBackground: Boolean): TextShape? {
    if (own == null || own.size != 4) return null
    val (size, wide, high) = own.take(3).map { (it as? PdfNumber)?.value ?: return null }
    if (size !in LEAST_SIZE..MOST_SIZE || abs(wide - width) > SAME || abs(high - height) > SAME) return null
    return TextShape(color ?: return null, size, hasBackground, (own[3] as? PdfBoolean)?.value ?: return null)
}

/** The entry of this app's own texts. */
internal const val TEXT_SHAPE = "HNet_Text"

private const val MOST_CONTENT = 16L shl 20

/** The letters of a label a few points high are smaller than a point too. */
private const val LEAST_SIZE = 0.05
private const val MOST_SIZE = 1000.0

/** A difference in points that is a matter of rounding. */
private const val SAME = 0.05
