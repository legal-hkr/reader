package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.TreeMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Writes the objects of a PDF one after another, and at the end the table of where they are.
 *
 * @param position Where [out] stands, counted from the file's header
 * @param next The first number that is free for new objects
 * @param packs Whether objects may stand inside streams; the table is a stream too then
 */
internal class PdfOutput(private val out: OutputStream, private var position: Long, next: Int, private val packs: Boolean, private val encryption: PdfEncryption?) {
    /** Where an object is: at [place] in the file, or with [stream], as the one of index [place] in it. */
    private class Place(val place: Long, val generation: Int, val stream: Int = 0)

    /** The next number that is free. */
    var next = next
        private set

    private val places = TreeMap<Int, Place>()
    private val waiting = ArrayList<Pair<Int, ByteArray>>()

    fun newNumber(): Int = next++

    fun write(bytes: ByteArray) {
        out.write(bytes)
        position += bytes.size
    }

    fun write(text: String) = write(text.toByteArray(Charsets.ISO_8859_1))

    /** An object of the file as it stands there. */
    fun copy(stored: PdfStructure.Stored) {
        if (stored.packed) return pack(stored.number, stored.input.bytes(stored.start, (stored.end - stored.start).toInt()))
        begin(stored.number, stored.generation)
        var at = stored.start
        while (at < stored.end) {
            val piece = stored.input.bytes(at, minOf(stored.end - at, PIECE).toInt())
            if (piece.isEmpty()) throw PdfFormatException("The file ends in object ${stored.number}")
            write(piece)
            at += piece.size
        }
        write(if (stored.value is PdfStream) "\nendstream\nendobj\n" else "\nendobj\n")
    }

    /** The same object with another [body], its texts encrypted as they were. */
    fun replace(stored: PdfStructure.Stored, body: ByteArray) {
        if (stored.packed) return pack(stored.number, body)
        begin(stored.number, stored.generation)
        write(body)
        write("\nendobj\n")
    }

    /** A new object. */
    fun add(number: Int, value: PdfObject) {
        // In a stream its texts are encrypted with all the rest
        if (packs) return pack(number, PdfWriting.bytes(value))
        begin(number, 0)
        write(PdfWriting.bytes(value) { text -> encryption?.encryptString(text, number, 0) ?: text })
        write("\nendobj\n")
    }

    fun addStream(number: Int, entries: Map<String, PdfObject>, content: ByteArray) = addPacked(number, entries + ("Filter" to PdfName("FlateDecode")), deflated(content))

    /** A new stream whose [content] is packed already, as its [entries] say. */
    fun addPacked(number: Int, entries: Map<String, PdfObject>, content: ByteArray) {
        val sealed = encryption?.encryptStream(content, number, 0) ?: content
        begin(number, 0)
        write(PdfWriting.bytes(PdfDictionary(entries + ("Length" to PdfNumber(sealed.size.toDouble())))) { text -> encryption?.encryptString(text, number, 0) ?: text })
        write("\nstream\n")
        write(sealed)
        write("\nendstream\nendobj\n")
    }

    private fun begin(number: Int, generation: Int) {
        places[number] = Place(position, generation)
        write("$number $generation obj\n")
    }

    private fun pack(number: Int, body: ByteArray) {
        check(packs)
        waiting += number to body
        if (waiting.size == MOST_PACKED) endPack()
    }

    private fun endPack() {
        if (waiting.isEmpty()) return
        val number = newNumber()
        val bodies = ByteArrayOutputStream()
        val index = StringBuilder()
        waiting.forEachIndexed { i, (inside, body) ->
            index.append(inside).append(' ').append(bodies.size()).append(' ')
            bodies.write(body)
            bodies.write('\n'.code)
            places[inside] = Place(i.toLong(), 0, number)
        }
        addStream(number, mapOf("Type" to PdfName("ObjStm"), "N" to PdfNumber(waiting.size.toDouble()), "First" to PdfNumber(index.length.toDouble())), index.toString().toByteArray() + bodies.toByteArray())
        waiting.clear()
    }

    /**
     * Writes the table and the end of the file.
     *
     * @param trailer Its entries as text, without the size
     * @param previous The table of the part before; null when this is the whole file
     * @param own How long the file was without this part, counted from its header, for [PdfStructure.ownPartFrom]
     */
    fun finish(trailer: Map<String, ByteArray>, previous: Long? = null, own: Long? = null) {
        endPack()
        val tableNumber = if (packs) newNumber() else 0
        val at = position
        if (packs) places[tableNumber] = Place(at, 0)
        val entries = ByteArrayOutputStream()
        for ((key, value) in trailer) {
            entries.write(PdfWriting.bytes(PdfName(key)))
            entries.write(' '.code)
            entries.write(value)
            entries.write(' '.code)
        }
        if (previous != null) entries.write("/Prev $previous ".toByteArray())
        if (own != null) entries.write("/${PdfStructure.OWN_PART} [$own $at] ".toByteArray())
        if (packs) writeTableStream(tableNumber, entries.toByteArray(), whole = previous == null) else writeTable(entries.toByteArray(), whole = previous == null)
        write("startxref\n$at\n%%EOF\n")
    }

    /** The table's numbers in runs without a gap. */
    private fun runs(): List<IntRange> {
        val runs = ArrayList<IntRange>()
        for (number in places.keys) {
            val last = runs.lastOrNull()
            if (last != null && last.last == number - 1) runs[runs.lastIndex] = last.first..number else runs += number..number
        }
        return runs
    }

    /** Of a whole file only what is there counts, not what it said it had. */
    private fun size(whole: Boolean): Int = if (whole) places.lastKey() + 1 else next

    private fun writeTable(trailer: ByteArray, whole: Boolean) {
        write("xref\n")
        fun line(place: Long, generation: Int, used: Boolean) = "%010d %05d %s \n".format(Locale.ROOT, place, generation, if (used) "n" else "f")
        // A whole file's table has no gaps: a number nobody uses is marked as free
        val runs = if (whole) listOf(0..<size(whole = true)) else runs()
        for (run in runs) {
            write("${run.first} ${run.last - run.first + 1}\n")
            for (number in run) write(places[number]?.let { line(it.place, it.generation, used = true) } ?: line(0, FREE_GENERATION, used = false))
        }
        write("trailer\n<< /Size ${size(whole)} ")
        write(trailer)
        write(">>\n")
    }

    private fun writeTableStream(number: Int, trailer: ByteArray, whole: Boolean) {
        val table = ByteArrayOutputStream()
        fun field(value: Long, bytes: Int) = repeat(bytes) { table.write((value shr 8 * (bytes - 1 - it)).toInt() and 0xFF) }
        if (whole) {
            field(0, 1)
            field(0, 5)
            field(FREE_GENERATION.toLong(), 2)
        }
        for (place in places.values) {
            field(if (place.stream > 0) 2 else 1, 1)
            field(if (place.stream > 0) place.stream.toLong() else place.place, 5)
            field(if (place.stream > 0) place.place else place.generation.toLong(), 2)
        }
        val index = (if (whole) listOf(0..0) else emptyList()) + runs()
        val packed = deflated(table.toByteArray())
        // Never encrypted
        write("$number 0 obj\n<< /Type /XRef /Size ${size(whole)} /W [1 5 2] /Index [${index.joinToString(" ") { "${it.first} ${it.last - it.first + 1}" }}] /Filter /FlateDecode /Length ${packed.size} ")
        write(trailer)
        write(">>\nstream\n")
        write(packed)
        write("\nendstream\nendobj\n")
    }

    private fun deflated(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            return ByteArrayOutputStream().also { packed -> DeflaterOutputStream(packed, deflater).use { it.write(bytes) } }.toByteArray()
        } finally {
            deflater.end()
        }
    }

    companion object {
        /** How many objects stand in one stream at most. */
        const val MOST_PACKED = 100
        private const val PIECE = 1L shl 16
        private const val FREE_GENERATION = 65535
    }
}

/** Objects as a file has them. */
internal object PdfWriting {
    /** [seal] encrypts a text. */
    fun bytes(value: PdfObject, seal: (ByteArray) -> ByteArray = { it }): ByteArray = ByteArrayOutputStream().also { write(value, it, seal) }.toByteArray()

    private fun write(value: PdfObject, out: ByteArrayOutputStream, seal: (ByteArray) -> ByteArray) {
        fun text(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        when (value) {
            PdfNull -> text("null")
            is PdfBoolean -> text(value.value.toString())
            is PdfNumber -> text(number(value.value))
            is PdfName -> text(name(value.value))
            // In hexadecimal nothing has to be escaped
            is PdfString -> text(seal(value.bytes).joinToString("", "<", ">") { "%02X".format(Locale.ROOT, it) })
            is PdfReference -> text("${value.number} ${value.generation} R")
            is PdfArray -> {
                text("[")
                value.items.forEachIndexed { i, item ->
                    if (i > 0) text(" ")
                    write(item, out, seal)
                }
                text("]")
            }
            is PdfDictionary -> {
                text("<<")
                for ((key, item) in value.entries) {
                    text(" ${name(key)} ")
                    write(item, out, seal)
                }
                text(" >>")
            }
            is PdfStream -> throw PdfFormatException("A stream is no value")
        }
    }

    /** To a ten-thousandth of a point; the format knows no exponents. */
    fun number(value: Double): String = "%.4f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }

    private fun name(name: String): String = buildString {
        append('/')
        for (byte in name.toByteArray()) {
            val code = byte.toInt() and 0xFF
            if (code in 33..126 && code != '#'.code && !PdfParser.isDelimiter(code)) append(code.toChar()) else append("#%02X".format(Locale.ROOT, code))
        }
    }
}
