package sh.hnet.reader.structure

import kotlin.math.round
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.follow

/** Lines drawn by hand as the file has them (LOGIKA §5i, P1): a stamp, as the system shows no Ink, with the lines themselves beside its look, so that they can be read again. [color] is 0xRRGGBB, [width] in points. */
fun drawing(page: Int, on: PdfPage, lines: List<List<InkPoint>>, color: Int, width: Double, opacity: Double = 1.0, isStraight: Boolean = false): PdfEditor.Added {
    val placed = lines.map { line -> line.map { point -> on.placed(point.x, point.y).let { (x, y) -> InkPoint(fine(x), fine(y)) } } }
    val points = placed.flatten()
    val room = width / 2
    val whole = doubleArrayOf(points.minOf { it.x } - room, points.minOf { it.y } - room, points.maxOf { it.x } + room, points.maxOf { it.y } + room)
    val parts = listOf(color shr 16, color shr 8, color).map { (it and 0xFF) / 255.0 }
    val content = StringBuilder()
    fun order(sign: String, vararg numbers: Double) = content.append(numbers.joinToString(" ", postfix = " $sign\n") { PdfWriting.number(it) })
    if (opacity < 1) content.append("/G gs\n")
    order("RG", *parts.toDoubleArray())
    order("w", width)
    // Round ends and corners
    content.append("1 J 1 j\n")
    for (line in placed) {
        var from = line.first()
        line.follow(
            isStraight,
            begin = { order("m", it.x, it.y) },
            bend = { by, to ->
                // The format knows only curves with two handles: the same curve has them two thirds of the way to the one
                order("c", from.x + (by.x - from.x) * 2 / 3, from.y + (by.y - from.y) * 2 / 3, to.x + (by.x - to.x) * 2 / 3, to.y + (by.y - to.y) * 2 / 3, to.x, to.y)
                from = to
            },
            straight = { order("l", it.x, it.y) },
        )
    }
    // All in one order: where the lines of a pale drawing cross they are no darker
    content.append("S\n")
    val states = if (opacity < 1) mapOf("ExtGState" to PdfDictionary(mapOf("G" to PdfDictionary(mapOf("CA" to PdfNumber(opacity)))))) else emptyMap()
    return PdfEditor.Added(
        page,
        mapOf(
            "Subtype" to PdfName("Stamp"),
            "C" to PdfArray(parts.map(::PdfNumber)),
            "BS" to PdfDictionary(mapOf("W" to PdfNumber(width), "S" to PdfName("S"))),
            "InkList" to inkList(placed),
        ),
        PdfEditor.Drawn(whole, PdfDictionary(states), content.toString().toByteArray()),
    )
}

/** What becomes of a drawing of the file that is only moved, by [by] of the page as it is seen. [lines]: where they are now. */
fun moved(on: PdfPage, lines: List<List<InkPoint>>, by: InkPoint): PdfEditor.Moved {
    val (x0, y0) = on.placed(0.0, 0.0)
    val (x1, y1) = on.placed(by.x, by.y)
    return PdfEditor.Moved(x1 - x0, y1 - y0, mapOf("InkList" to inkList(lines.map { line -> line.map { point -> on.placed(point.x, point.y).let { (x, y) -> InkPoint(fine(x), fine(y)) } } })))
}

private fun inkList(lines: List<List<InkPoint>>) = PdfArray(lines.map { line -> PdfArray(line.flatMap { listOf(PdfNumber(it.x), PdfNumber(it.y)) }) })

/** To a hundredth of a point: a line drawn by hand has many. */
private fun fine(value: Double) = round(value * 100) / 100
