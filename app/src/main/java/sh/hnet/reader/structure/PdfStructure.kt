package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.math.abs

/** What a document says about itself; what it doesn't say is null. */
data class DocumentInfo(val title: String? = null, val author: String? = null, val created: Instant? = null, val modified: Instant? = null)

/**
 * The parts of a PDF that the system's component doesn't give (SPEC §7.3): what it says about itself, how it is protected; [PdfGuide] finds the table of contents and the links in it. A damaged file is searched for its objects. Everything that can't be read is simply missing. For one thread at a time.
 */
class PdfStructure private constructor(private val source: ByteSource, private val password: String, private val searches: Boolean) {
    enum class Protection {
        NONE,

        /** Read with the password given, or with none. */
        OPEN,

        /** Another password is needed. */
        CLOSED,

        /** A kind that neither the app nor the system knows. */
        UNKNOWN,
    }

    private val input = PdfInput(source)

    // Where each object is: 0 not known, above 0 its place in the file plus one, below 0 its stream and number in it (see code), FREE nowhere
    private var places = LongArray(1024)
    private var trailer = PdfDictionary(emptyMap())

    // Places in the file count from its header, which some files have after other bytes
    private val header = input.find("%PDF-", 0, HEADER_WITHIN + 5L).coerceAtLeast(0)
    private var encryption: PdfEncryption? = null
    private var rebuilt = false
    private val objects = object : LinkedHashMap<Int, PdfObject>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Int, PdfObject>): Boolean = size > 256
    }
    // Read again when needed: unpacked they can be many times larger than the file
    private val streams = object : LinkedHashMap<Int, ObjectStream?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Int, ObjectStream?>): Boolean = size > MOST_STREAMS
    }

    /** An object stream's bytes, its objects' numbers and their places in it. */
    private class ObjectStream(bytes: ByteArray, val numbers: IntArray, val offsets: IntArray) {
        val input = PdfInput(ByteArraySource(bytes))
    }

    /** An object as it stands in the file, its texts still encrypted: from [start] to [end] of [input]. [packed]: inside an object stream, where no object is encrypted by itself. */
    class Stored(val number: Int, val generation: Int, val value: PdfObject, val input: PdfInput, val start: Long, val end: Long, val packed: Boolean)

    // Where the newest trailer's dictionary stands
    private var trailerAt = -1L

    // A table, or a stream with objects, that ends before it should
    private var isCut = false

    // Whether the stream decoded last did
    private var ranOut = false

    /** Where the newest table of objects begins, as the file itself counts it. */
    var tableAt = -1L
        private set

    /** Whether the newest table is a stream, as in files that may keep their objects in streams too. */
    val hasTableStream: Boolean get() = (trailer["Type"] as? PdfName)?.value == "XRef"

    /** Whether any object may be inside a stream. */
    val hasPacked: Boolean get() = hasTableStream || places.any { it < 0 && it != FREE }

    /** Whether the file's own tables say where everything is. Only such a file is written to: what was found by a search may not be all of it. */
    val isSound: Boolean get() = !rebuilt && !isCut && tableAt >= 0 && (protection == Protection.NONE || protection == Protection.OPEN)

    /** The first number no object has. */
    val nextNumber: Int get() = maxOf((trailer["Size"] as? PdfNumber)?.value?.toInt() ?: 0, places.indexOfLast { it != 0L } + 1, 1)

    /** How the texts and streams of this file are encrypted; null when they aren't. */
    val protectedBy: PdfEncryption? get() = encryption

    /** Where the file's header is; its places count from there. */
    val headerAt: Long get() = header

    val fileSize: Long get() = input.size

    /** The version of the format the file says it is in, as "%PDF-1.7". */
    val version: String get() = buildString {
        var at = header
        while (length < 12 && input[at].let { it > 32 && it < 127 }) append(input[at++].toChar())
    }

    /** Whether the file's last byte ends a line. */
    val endsLine: Boolean get() = input[input.size - 1] == '\n'.code

    /** An entry of the newest trailer as it stands in the file; null when it has none. */
    fun trailerEntry(key: String): ByteArray? {
        if (trailerAt < 0) return null
        val span = PdfParser(input, trailerAt).entries().lastOrNull { it.first == key }?.second ?: return null
        return input.bytes(span.start, (span.end - span.start).toInt())
    }

    /**
     * How long the file was before this app added its part at the end ([PdfEditor.append]); null when it hasn't, or when another program has written after it. The file is cut there, so the mark alone isn't trusted.
     */
    val ownPartFrom: Long? by lazy(LazyThreadSafetyMode.NONE) {
        val mark = (trailer[OWN_PART] as? PdfArray)?.items?.map { (it as? PdfNumber)?.value?.toLong() } ?: return@lazy null
        val from = header + (mark.getOrNull(0) ?: return@lazy null)
        if (!isSound || mark.getOrNull(1) != tableAt || from <= header || from >= header + tableAt) return@lazy null
        // Nothing but our own end
        val end = input.findLast("startxref", input.size - 9, header + tableAt)
        if (end < 0 || !input.startsWith("%%EOF\n", input.size - 6) || input.find("%%EOF", end) != input.size - 6) return@lazy null
        // What stands before has to be a whole file, the very one our part was added to
        val before = read(BeginningSource(source, from), password, searches = false)
        from.takeIf { before != null && before.isSound && before.headerAt == header && before.tableAt == (trailer["Prev"] as? PdfNumber)?.value?.toLong() }
    }

    /** The file without the app's own part; itself when there is none. */
    fun withoutOwnPart(): PdfStructure = ownPartFrom?.let { read(BeginningSource(source, it), password, searches = false) } ?: this

    var protection = Protection.NONE
        private set

    val mayPrint: Boolean get() = encryption?.mayPrint ?: true

    /** The entry to everything in the document; null when it can't be read, or only with another password. */
    val root: PdfDictionary? get() = if (protection == Protection.CLOSED || protection == Protection.UNKNOWN) null else attempt { resolve(trailer["Root"]) as? PdfDictionary }

    /** The document's title, author and dates. A date without a zone is taken as [zone]'s. */
    fun info(zone: ZoneId = ZoneId.systemDefault()): DocumentInfo {
        // Encrypted texts would be gibberish
        if (protection == Protection.CLOSED || protection == Protection.UNKNOWN) return DocumentInfo()
        val info = attempt { resolve(trailer["Info"]) as? PdfDictionary } ?: return DocumentInfo()
        fun text(key: String) = attempt { (resolve(info[key]) as? PdfString)?.let { PdfTexts.text(it.bytes) } }
        fun date(key: String) = text(key)?.let { PdfTexts.date(it, zone) }
        return DocumentInfo(text("Title"), text("Author"), date("CreationDate"), date("ModDate"))
    }

    /** The object behind a reference, or the object itself. */
    fun resolve(value: PdfObject?): PdfObject? {
        var now = value
        repeat(MOST_STEPS) {
            now = load((now as? PdfReference ?: return now).number)
        }
        return null
    }

    /** What the stream behind a reference holds; null when it is compressed in a way only pictures are, or unpacks to more than [most] bytes. */
    fun content(value: PdfObject?, most: Long): ByteArray? = attempt {
        var now = value
        var number = 0
        var steps = 0
        while (now is PdfReference && steps++ < MOST_STEPS) {
            number = now.number
            now = load(number)
        }
        (now as? PdfStream)?.let { decode(it, number, most = most) }
    }

    /** The bytes of a [stream], the object [number], no longer encrypted but packed as they were. */
    fun packedContent(stream: PdfStream, number: Int): ByteArray {
        val length = statedLength(stream, MOST_BYTES) ?: throw PdfFormatException("Stream $number has no certain end")
        val bytes = input.bytes(stream.start, length.toInt())
        return encryption?.decryptStream(bytes, number, stream.generation) ?: bytes
    }

    /** The number of the object stream an object is in, 0 when it stands in the file by itself or nowhere. */
    fun streamOf(number: Int): Int = places.getOrElse(number) { 0 }.let { if (it < 0 && it != FREE) (-(it + 1) shr 24).toInt() else 0 }

    /** An object as it stands in the file; null when there is none of this number. Throws when it can't be read: then the file can't be written anew without a loss. */
    fun stored(number: Int): Stored? {
        val place = places.getOrElse(number) { 0 }
        if (place == 0L || place == FREE) return null
        if (place < 0) {
            val (stream, index) = packed(place, number) ?: throw PdfFormatException("Object $number isn't in its stream")
            val parser = PdfParser(stream.input, stream.offsets[index].toLong())
            parser.skipSpace()
            val start = parser.position
            val value = parser.value()
            return Stored(number, 0, value, stream.input, start, parser.position, packed = true)
        }
        val parser = PdfParser(input, place - 1)
        val found = parser.indirect()
        if (found.number != number) throw PdfFormatException("Object $number isn't in its place")
        val end = (found.value as? PdfStream)?.let { it.start + (statedLength(it, input.size) ?: throw PdfFormatException("Stream $number has no certain end")) } ?: parser.position
        return Stored(number, found.generation, found.value, input, found.start, end, packed = false)
    }

    private fun load(number: Int): PdfObject? {
        objects[number]?.let { return it }
        var place = places.getOrElse(number) { 0 }
        var value = if (place > 0) read(place - 1, number) else null
        // Another object stands there: the table is wrong, and then not only here
        if (place > 0 && value == null && rebuild()) {
            place = places.getOrElse(number) { 0 }
            if (place > 0) value = read(place - 1, number)
        }
        if (place < 0 && place != FREE) value = inStream(place, number)
        return value?.also { objects[number] = it }
    }

    /** Null when another object, or none, stands at this place. */
    private fun read(at: Long, number: Int): PdfObject? = try {
        PdfParser(input, at).indirect().takeIf { it.number == number }?.let { found -> encryption?.takeIf { number != (trailer["Encrypt"] as? PdfReference)?.number }?.let { decrypted(found.value, it, found.number, found.generation) } ?: found.value }
    } catch (_: PdfFormatException) {
        null
    }

    private fun decrypted(value: PdfObject, encryption: PdfEncryption, number: Int, generation: Int): PdfObject = when (value) {
        is PdfString -> PdfString(encryption.decryptString(value.bytes, number, generation))
        is PdfArray -> PdfArray(value.items.map { decrypted(it, encryption, number, generation) })
        is PdfDictionary -> PdfDictionary(value.entries.mapValues { decrypted(it.value, encryption, number, generation) })
        is PdfStream -> PdfStream(decrypted(value.dictionary, encryption, number, generation) as PdfDictionary, value.start, value.generation)
        else -> value
    }

    /** The place of an object inside an object stream. */
    private fun code(stream: Long, index: Long): Long = -((stream shl 24) or (index and 0xFFFFFF)) - 1

    private fun inStream(place: Long, number: Int): PdfObject? {
        val (stream, index) = packed(place, number) ?: return null
        return attempt { PdfParser(stream.input, stream.offsets[index].toLong()).value() }
    }

    private fun packed(place: Long, number: Int): Pair<ObjectStream, Int>? {
        val code = -(place + 1)
        val streamNumber = (code shr 24).toInt()
        if (streamNumber !in streams) {
            // Nothing while it is being read: what describes it can't be inside it
            streams[streamNumber] = null
            streams[streamNumber] = attempt { objectStream(streamNumber) }
        }
        val stream = streams[streamNumber] ?: return null
        val index = (code and 0xFFFFFF).toInt().takeIf { stream.numbers.getOrNull(it) == number } ?: stream.numbers.indexOf(number)
        return if (index < 0) null else stream to index
    }

    private fun objectStream(number: Int): ObjectStream? {
        // Never inside another one: that could go round in circles
        val place = places.getOrElse(number) { 0 }.takeIf { it > 0 } ?: return null
        val stream = read(place - 1, number) as? PdfStream ?: return null
        val bytes = decode(stream, number) ?: return null
        if (ranOut) isCut = true
        val count = (resolve(stream.dictionary["N"]) as? PdfNumber)?.value?.toInt()?.coerceIn(0, bytes.size) ?: return null
        val first = (resolve(stream.dictionary["First"]) as? PdfNumber)?.value?.toInt() ?: return null
        val parser = PdfParser(PdfInput(ByteArraySource(bytes)), 0)
        val numbers = IntArray(count)
        val offsets = IntArray(count)
        for (i in 0 until count) {
            numbers[i] = parser.integer()?.toInt() ?: return null
            offsets[i] = first + (parser.integer()?.toInt() ?: return null)
        }
        return ObjectStream(bytes, numbers, offsets)
    }

    /** How many bytes a stream says it has; null when that isn't so, or is more than [most]. */
    private fun statedLength(stream: PdfStream, most: Long): Long? = (resolve(stream.dictionary["Length"]) as? PdfNumber)?.value?.toLong()?.takeIf {
        var end = stream.start + it
        while (it in 0..most && input[end].let { byte -> byte != -1 && PdfParser.isSpace(byte) }) end++
        it in 0..most && input.startsWith("endstream", end)
    }

    /** How many bytes a stream has, up to [most]: as it says, or when that is wrong, up to where it is said to end. A guess then: the word may be a part of what the stream holds. */
    private fun lengthOf(stream: PdfStream, most: Long): Long? = statedLength(stream, most) ?: input.find("endstream", stream.start, stream.start + most).takeIf { it >= 0 }?.minus(stream.start)

    /** A stream's content; null for a compression the structure of a file has no use for. */
    private fun decode(stream: PdfStream, number: Int, encrypted: Boolean = true, most: Long = MOST_BYTES): ByteArray? {
        val length = lengthOf(stream, MOST_BYTES) ?: return null
        var bytes = input.bytes(stream.start, length.toInt())
        if (encrypted) encryption?.let { bytes = it.decryptStream(bytes, number, stream.generation) }
        val filters = list(stream.dictionary["Filter"])
        val parameters = list(stream.dictionary["DecodeParms"])
        ranOut = false
        for ((i, filter) in filters.withIndex()) {
            val options = parameters.getOrNull(i) as? PdfDictionary
            bytes = when ((filter as? PdfName)?.value) {
                "FlateDecode" -> predicted(inflate(bytes, most), options)
                "LZWDecode" -> predicted(PdfFilters.lzw(bytes, early = (resolve(options?.get("EarlyChange")) as? PdfNumber)?.value != 0.0, most), options)
                "ASCII85Decode" -> PdfFilters.ascii85(bytes)
                "ASCIIHexDecode" -> PdfFilters.hexadecimal(bytes)
                else -> null
            } ?: return null
        }
        return bytes
    }

    private fun list(value: PdfObject?): List<PdfObject?> = when (val resolved = resolve(value)) {
        null, PdfNull -> emptyList()
        is PdfArray -> resolved.items.map { resolve(it) }
        else -> listOf(resolved)
    }

    private fun inflate(bytes: ByteArray, most: Long): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream(bytes.size)
            val buffer = ByteArray(1 shl 14)
            while (!inflater.finished()) {
                // What came out before the damage may be enough
                val count = try {
                    inflater.inflate(buffer)
                } catch (_: DataFormatException) {
                    0
                }
                if (count == 0) {
                    ranOut = true
                    break
                }
                out.write(buffer, 0, count)
                if (out.size() > most) throw PdfFormatException("A stream too long")
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /** Undoes PNG's row filters, which the tables of objects are written with. */
    private fun predicted(bytes: ByteArray, parameters: PdfDictionary?): ByteArray? {
        fun parameter(key: String, missing: Int) = (resolve(parameters?.get(key)) as? PdfNumber)?.value?.toInt() ?: missing
        val predictor = parameter("Predictor", 1)
        if (predictor == 1) return bytes
        if (predictor < 10) return null
        val pixel = (parameter("Colors", 1) * parameter("BitsPerComponent", 8) / 8).coerceIn(1, 64)
        val row = ((parameter("Columns", 1).toLong() * parameter("Colors", 1) * parameter("BitsPerComponent", 8) + 7) / 8).takeIf { it in 1..1_000_000 }?.toInt() ?: return null
        val rows = (bytes.size + row) / (row + 1)
        val out = ByteArray(rows * row)
        for (y in 0 until rows) {
            val source = y * (row + 1)
            val filter = bytes[source].toInt()
            for (x in 0 until minOf(row, bytes.size - source - 1)) {
                val at = y * row + x
                val left = if (x >= pixel) out[at - pixel].toInt() and 0xFF else 0
                val up = if (y > 0) out[at - row].toInt() and 0xFF else 0
                val corner = if (x >= pixel && y > 0) out[at - row - pixel].toInt() and 0xFF else 0
                val guess = when (filter) {
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, corner)
                    else -> 0
                }
                out[at] = (bytes[source + 1 + x] + guess).toByte()
            }
        }
        return out
    }

    private fun paeth(left: Int, up: Int, corner: Int): Int {
        val guess = left + up - corner
        val toLeft = abs(guess - left)
        val toUp = abs(guess - up)
        val toCorner = abs(guess - corner)
        return if (toLeft <= toUp && toLeft <= toCorner) left else if (toUp <= toCorner) up else corner
    }

    private fun place(number: Int, value: Long, replace: Boolean = false) {
        if (number !in 0..MOST_OBJECTS) return
        if (number >= places.size) places = places.copyOf(maxOf(number + 1, minOf(places.size * 2, MOST_OBJECTS + 1)))
        // Read from the newest table to the oldest: the first one to know an object is right
        if (replace || places[number] == 0L) places[number] = value
    }

    private fun readTables(): Boolean {
        val end = input.findLast("startxref", input.size - 9, input.size - 2048)
        if (end < 0) return false
        var next: Long? = PdfParser(input, end + 9).integer() ?: return false
        val seen = HashSet<Long>()
        var newest: PdfDictionary? = null
        while (next != null && seen.add(next)) {
            val table = readTable(header + next)
            if (newest == null) {
                newest = table
                tableAt = next
                trailerAt = lastTrailer
            }
            // A file for old and new programs: the new ones' table stands beside the old one
            (table["XRefStm"] as? PdfNumber)?.value?.toLong()?.let { if (seen.add(it)) readTable(header + it) }
            next = (table["Prev"] as? PdfNumber)?.value?.toLong()
        }
        trailer = newest ?: return false
        return trailer["Root"] is PdfReference
    }

    // Where the dictionary returned by readTable stands
    private var lastTrailer = -1L

    /** Reads one table of objects, of either kind, and returns its trailer. */
    private fun readTable(at: Long): PdfDictionary {
        val parser = PdfParser(input, at)
        if (!parser.take("xref")) return readTableStream(parser)
        while (!parser.take("trailer")) {
            val first = parser.integer() ?: throw PdfFormatException("No table at $at")
            val count = parser.integer() ?: throw PdfFormatException("No table at $at")
            for (i in 0 until count) {
                val offset = parser.integer() ?: throw PdfFormatException("A table cut short")
                parser.integer()
                val used = parser.take("n")
                if (!used && !parser.take("f")) throw PdfFormatException("A table cut short")
                if (first + i <= MOST_OBJECTS) place((first + i).toInt(), if (used && offset > 0) header + offset + 1 else FREE)
            }
        }
        parser.skipSpace()
        lastTrailer = parser.position
        return parser.value() as? PdfDictionary ?: throw PdfFormatException("No trailer")
    }

    private fun readTableStream(parser: PdfParser): PdfDictionary {
        val found = parser.indirect()
        val stream = found.value as? PdfStream ?: throw PdfFormatException("No table")
        lastTrailer = found.start
        val dictionary = stream.dictionary
        // Never encrypted itself
        val bytes = decode(stream, found.number, encrypted = false) ?: throw PdfFormatException("No table")
        if (ranOut) isCut = true
        fun numbers(key: String) = (dictionary[key] as? PdfArray)?.items?.map { (it as? PdfNumber)?.value?.toInt() ?: 0 }
        val widths = numbers("W")?.takeIf { it.size >= 3 && it.all { width -> width in 0..8 } && it.sum() > 0 } ?: throw PdfFormatException("No table")
        val index = numbers("Index") ?: listOf(0, (dictionary["Size"] as? PdfNumber)?.value?.toInt() ?: 0)
        var at = 0
        fun field(width: Int, missing: Long): Long {
            if (width == 0) return missing
            var value = 0L
            repeat(width) { value = value shl 8 or (bytes[at++].toLong() and 0xFF) }
            return value
        }
        for ((first, count) in index.chunked(2).filter { it.size == 2 }) {
            for (number in first until first + count) {
                if (at + widths.sum() > bytes.size) {
                    isCut = true
                    return dictionary
                }
                val kind = field(widths[0], 1)
                val second = field(widths[1], 0)
                val third = field(widths[2], 0)
                at += widths.drop(3).sum()
                place(number, when (kind) {
                    1L -> header + second + 1
                    2L -> code(second, third)
                    else -> FREE
                })
            }
        }
        return dictionary
    }

    /** Searches the whole file for its objects, once: its tables are missing or wrong. */
    private fun rebuild(): Boolean {
        if (!searches || rebuilt || input.size > MOST_SEARCHED) return false
        rebuilt = true
        places = LongArray(1024)
        objects.clear()
        streams.clear()
        var found: PdfDictionary? = null
        var root: Int? = null
        var current = 0
        val objectStreams = LinkedHashSet<Int>()
        // What only looks like a trailer may be read far on before that is seen
        var left = MOST_TRIED
        fun tried(from: Long, read: PdfParser.() -> PdfDictionary?) {
            if (left <= 0) return
            val parser = PdfParser(input, from)
            attempt { parser.read() }?.let { if (it["Root"] != null) found = it }
            left -= parser.position - from
        }
        var at = 0L
        while (at < input.size) {
            when (input[at]) {
                'o'.code -> if (input.startsWith("obj", at)) startOf(at)?.let { (number, start) ->
                    // The last one of a number is the newest
                    place(number, start + 1, replace = true)
                    current = number
                }
                't'.code -> if (input.startsWith("trailer", at)) tried(at + 7) { value() as? PdfDictionary }
                '/'.code -> when {
                    input.startsWith("/ObjStm", at) -> objectStreams += current
                    input.startsWith("/Catalog", at) -> root = current
                    // A table that is a stream has the trailer's entries in its dictionary
                    input.startsWith("/XRef", at) && input[at + 5] != 'S'.code -> tried(places[current] - 1) { (indirect().value as? PdfStream)?.dictionary }
                }
            }
            at++
        }
        trailer = found ?: trailer.takeIf { it["Root"] != null } ?: root?.let { PdfDictionary(mapOf("Root" to PdfReference(it, 0))) } ?: return false
        if (protection == Protection.NONE) unlock()
        for (number in objectStreams) {
            val stream = attempt { objectStream(number) } ?: continue
            streams[number] = stream
            val at = standsAt(number)
            // Of an object's versions the one furthest in the file is the newest, wherever each of them is
            stream.numbers.forEachIndexed { i, inside -> if (inside !in objectStreams && standsAt(inside) < at) place(inside, code(number.toLong(), i.toLong()), replace = true) }
        }
        return true
    }

    /** Where in the file an object is, or the stream that holds it; -1 when it isn't known. */
    private fun standsAt(number: Int): Long {
        val place = places.getOrElse(number) { 0 }
        return when {
            place > 0 -> place - 1
            place == 0L || place == FREE -> -1
            else -> places.getOrElse((-(place + 1) shr 24).toInt()) { 0 } - 1
        }
    }

    /** For "obj" at [at]: the object's number and where "12 0 obj" begins. */
    private fun startOf(at: Long): Pair<Int, Long>? {
        var back = at - 1
        fun skip(most: Int, which: (Int) -> Boolean): Boolean {
            val start = back
            while (back >= 0 && start - back < most && input[back].let { it != -1 && which(it) }) back--
            return back < start
        }
        val space = { byte: Int -> PdfParser.isSpace(byte) }
        val digit = { byte: Int -> byte in '0'.code..'9'.code }
        skip(8, space)
        if (!skip(5, digit) || !skip(8, space) || !skip(10, digit)) return null
        val number = PdfParser(input, back + 1).integer() ?: return null
        return if (number <= MOST_OBJECTS) number.toInt() to back + 1 else null
    }

    private fun unlock() {
        val entry = trailer["Encrypt"] ?: return
        val dictionary = attempt { resolve(entry) as? PdfDictionary }
        val id = attempt { ((resolve(trailer["ID"]) as? PdfArray)?.items?.firstOrNull()?.let { resolve(it) } as? PdfString)?.bytes } ?: ByteArray(0)
        // The tables turned out wrong on the way, and with the right ones the file has been unlocked already
        if (protection != Protection.NONE) return
        if (dictionary == null || !PdfEncryption.isKnown(dictionary)) {
            protection = Protection.UNKNOWN
        } else {
            encryption = attempt { PdfEncryption.open(dictionary, id, password) }
            protection = if (encryption != null) Protection.OPEN else Protection.CLOSED
        }
        // What was read before there was a key is still encrypted
        objects.clear()
        streams.clear()
    }

    companion object {
        /**
         * Reads what holds the file together; null when that can't be found. Never throws for what the file contains.
         *
         * @param searches Whether all of a damaged file may be searched for its objects, which can take seconds
         */
        fun read(source: ByteSource, password: String? = null, searches: Boolean = true): PdfStructure? = attempt {
            val structure = PdfStructure(source, password.orEmpty(), searches)
            if (attempt { structure.readTables() } == true) structure.unlock() else if (!structure.rebuild()) return null
            // The root of a protected file may be readable only with its password; of any other it has to be there
            if (structure.protection == Protection.CLOSED || structure.protection == Protection.UNKNOWN) return structure
            if (structure.resolve(structure.trailer["Root"]) !is PdfDictionary) structure.rebuild()
            structure
        }

        /** Whether the file begins as a PDF does; readers look for it in its first kilobyte. */
        fun isPdf(source: ByteSource): Boolean = attempt { PdfInput(source).find("%PDF-", 0, HEADER_WITHIN + 5L) >= 0 } == true

        /** A file can hold anything: whatever goes wrong in reading it means only that this isn't there. */
        internal inline fun <T> attempt(block: () -> T): T? = try {
            block()
        } catch (_: PdfFormatException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: StackOverflowError) {
            null
        } catch (_: OutOfMemoryError) {
            // A small file can unpack to more than there is room for
            null
        }

        /** The trailer's entry of a file this app has added to: how long it was before, and where the table of the added part is. */
        const val OWN_PART = "HNet_Reader"

        private const val FREE = Long.MIN_VALUE
        private const val HEADER_WITHIN = 1024
        private const val MOST_STEPS = 32
        private const val MOST_STREAMS = 32
        private const val MOST_OBJECTS = 8_388_607
        private const val MOST_BYTES = 32L shl 20
        private const val MOST_SEARCHED = 256L shl 20

        /** Of all that looks like a trailer, in a damaged file; real ones are a few hundred bytes each. */
        private const val MOST_TRIED = 32L shl 20
    }
}
