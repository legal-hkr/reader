package sh.hnet.reader.structure

import sh.hnet.reader.pages.PageBox

/** A highlight as the file has it (LOGIKA §5i, A2): lines of text with rounded corners, laid over the page so that its print stays black. [color] is 0xRRGGBB. */
fun highlight(page: Int, on: PdfPage, lines: List<PageBox>, color: Int): PdfEditor.Added {
    val boxes = lines.map { on.placed(it) }
    val whole = doubleArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
    val parts = listOf(color shr 16, color shr 8, color).map { (it and 0xFF) / 255.0 }
    val content = StringBuilder("/G gs ${parts.joinToString(" ") { PdfWriting.number(it) }} rg\n")
    // The line's height lies across on a page turned on its side
    for (box in boxes) content.rounded(box, (if (on.quarters % 2 == 0) box[3] - box[1] else box[2] - box[0]) * CORNER)
    content.append("f\n")
    return PdfEditor.Added(
        page,
        mapOf(
            "Subtype" to PdfName("Highlight"),
            "C" to PdfArray(parts.map(::PdfNumber)),
            "QuadPoints" to PdfArray(boxes.flatMap { listOf(it[0], it[3], it[2], it[3], it[0], it[1], it[2], it[1]) }.map(::PdfNumber)),
        ),
        PdfEditor.Drawn(whole, PdfDictionary(mapOf("ExtGState" to PdfDictionary(mapOf("G" to PdfDictionary(mapOf("BM" to PdfName("Multiply"))))))), content.toString().toByteArray()),
    )
}

private fun StringBuilder.rounded(box: DoubleArray, corner: Double) {
    val (left, bottom, right, top) = box
    val round = minOf(corner, (right - left) / 2, (top - bottom) / 2)
    val bend = round * (1 - ARC)
    fun order(sign: String, vararg numbers: Double) = append(numbers.joinToString(" ", postfix = " $sign\n") { PdfWriting.number(it) })
    order("m", left + round, bottom)
    order("l", right - round, bottom)
    order("c", right - bend, bottom, right, bottom + bend, right, bottom + round)
    order("l", right, top - round)
    order("c", right, top - bend, right - bend, top, right - round, top)
    order("l", left + round, top)
    order("c", left + bend, top, left, top - bend, left, top - round)
    order("l", left, bottom + round)
    order("c", left, bottom + bend, left + bend, bottom, left + round, bottom)
    append("h\n")
}

/** As the marks of selected text have it: a part of the line's height. */
private const val CORNER = 0.2

/** How far a curve's handles reach to draw a quarter of a circle. */
private const val ARC = 0.5523
