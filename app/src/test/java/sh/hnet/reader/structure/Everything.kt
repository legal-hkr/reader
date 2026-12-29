package sh.hnet.reader.structure

import java.io.IOException
import java.util.zip.InflaterInputStream

/** The highlights on a page. */
internal fun PdfGuide.highlights(page: Int): List<PageHighlight> = annotations(page).filterIsInstance<PageHighlight>()

/** All there is in a file, also what nothing leads to any more: every object that can be found in it, decrypted and unpacked. */
internal fun everything(bytes: ByteArray, password: String = "u"): String {
    val key = PdfStructure.read(ByteArraySource(bytes), password)!!.protectedBy
    val input = PdfInput(ByteArraySource(bytes))
    val all = StringBuilder(String(bytes, Charsets.ISO_8859_1))
    fun texts(value: PdfObject, number: Int, generation: Int) {
        when (value) {
            is PdfString -> all.append(String(key?.decryptString(value.bytes, number, generation) ?: value.bytes, Charsets.ISO_8859_1)).append('\n')
            is PdfArray -> value.items.forEach { texts(it, number, generation) }
            is PdfDictionary -> value.entries.values.forEach { texts(it, number, generation) }
            is PdfStream -> texts(value.dictionary, number, generation)
            else -> Unit
        }
    }
    for (match in Regex("(\\d+) \\d+ obj").findAll(String(bytes, Charsets.ISO_8859_1))) {
        val found = PdfParser(input, match.range.first.toLong()).indirect()
        texts(found.value, found.number, found.generation)
        val stream = found.value as? PdfStream ?: continue
        val raw = bytes.copyOfRange(stream.start.toInt(), input.find("endstream", stream.start).toInt())
        // The table alone isn't encrypted
        for (content in listOfNotNull(raw, key?.decryptStream(raw.dropLastWhile { it == '\n'.code.toByte() }.toByteArray(), found.number, found.generation), key?.decryptStream(raw, found.number, found.generation))) {
            all.append(String(content, Charsets.ISO_8859_1))
            try {
                InflaterInputStream(content.inputStream()).use { all.append(String(it.readBytes(), Charsets.ISO_8859_1)) }
            } catch (_: IOException) {
                // Not packed
            }
        }
    }
    return all.toString()
}
