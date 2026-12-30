package sh.hnet.reader.djvu

import kotlin.math.max
import kotlin.math.min
import sh.hnet.reader.structure.ByteSource
import sh.hnet.reader.structure.PdfInput

/** What a page says about itself (specification, 8.3.11). [turns] is how many quarters clockwise it is shown turned; [width] and [height] are from before that. [version] is that of the program that made it. */
class DjvuInfo(val width: Int, val height: Int, val resolution: Int, val gamma: Float, val turns: Int, internal val version: Int) {
    /** The page's size as it is shown, in the pixels it was scanned in. */
    val shownWidth: Int get() = if (turns % 2 == 1) height else width
    val shownHeight: Int get() = if (turns % 2 == 1) width else height

    /** Points to a pixel. Many files have a wrong resolution: no page is taken for a smaller one than an A4, unless it has too few pixels for that. */
    internal val scale: Double get() = min(1.0, max(72.0 / resolution, USUAL_SIDE / max(width, height)))

    private companion object {
        /** An A4's longer side in points. */
        const val USUAL_SIDE = 842.0
    }
}

/**
 * The parts of a DjVu file (specification, 7 and 8): chunks with a name of four letters each, those of a page inside a chunk of its own, and in a document of many pages a directory of them. Reading it decodes nothing but the directory.
 */
class DjvuFile private constructor(private val input: PdfInput, private val parts: List<Part>, private val outlined: Chunk? = null) {
    internal class Chunk(val id: String, val at: Long, val size: Int)

    /** What a page may be called by: the [identifier] the file knows it by, and what people see. */
    internal class Label(val identifier: String, val name: String?, val title: String?)

    /** A page, or what several pages share. */
    private class Part(val label: Label, val kind: Kind, val form: Chunk) {
        val isPage: Boolean get() = kind == Kind.PAGE
    }

    private enum class Kind { PAGE, SHARED, SHARED_ANNOTATIONS }

    /** What a page or a shared part holds, and the shared parts it asks for, in their order. */
    internal class Content(private val own: List<Chunk>, val shared: List<Content>) {
        fun first(id: String): Chunk? = own.firstOrNull { it.id == id }

        /** All it is made of, its own chunks before the shared ones. */
        fun all(): List<Chunk> = (own + shared.flatMap { it.all() }).distinctBy { it.at }
    }

    private val pages = parts.filter { it.isPage }

    /** By what a page may ask for them: the identifier before a name, a name before a title. */
    private val shared = buildMap {
        val all = parts.filterNot { it.isPage }
        for (called in listOf(Label::title, Label::name, Label::identifier)) for (part in all) called(part.label)?.let { put(it, part) }
    }

    val pageCount: Int get() = pages.size

    /** What the pages are called by, in their order. */
    internal val labels: List<Label> get() = pages.map { it.label }

    /** The document's table of contents, packed; null when it has none. */
    internal val outline: ByteArray? get() = outlined?.let(::bytes)

    /** What the whole document says about itself; null when that isn't told apart from its pages. */
    internal val sharedAnnotations: Content? get() = parts.firstOrNull { it.kind == Kind.SHARED_ANNOTATIONS }?.let { content(it.form) }

    internal fun bytes(chunk: Chunk): ByteArray = input.bytes(chunk.at, chunk.size)

    internal fun content(page: Int): Content = content(pages[page].form)

    private fun content(form: Chunk): Content {
        // One part may be asked for under many names, and parts may ask for each other
        var left = MOST_CHUNKS
        fun read(form: Chunk, above: List<Long>): Content {
            val chunks = inside(input, form, left)
            left -= chunks.size
            val (asking, own) = chunks.partition { it.id == "INCL" }
            val asked = asking.mapNotNull { chunk ->
                val name = String(input.bytes(chunk.at, minOf(chunk.size, LONGEST_NAME))).trim()
                shared[name]?.form?.takeIf { left > 0 && above.size < DEEPEST && it.at !in above }?.let { read(it, above + it.at) }
            }
            return Content(own, asked)
        }
        return read(form, listOf(form.at))
    }

    /** What the page says about itself; read again each time, as it is a few bytes. */
    fun info(page: Int): DjvuInfo {
        val chunks = inside(input, pages[page].form, MOST_CHUNKS)
        val info = chunks.firstOrNull { it.id == "INFO" }
        if (info == null) {
            // The oldest files are a picture and nothing else
            val picture = chunks.firstOrNull { it.id == "PM44" || it.id == "BM44" } ?: throw DjvuFormatException("A page that says nothing about itself")
            val head = input.bytes(picture.at, 8)
            if (head.size < 8) throw DjvuFormatException("A picture without its beginning")
            return checked(DjvuInfo(head.unsigned16(4), head.unsigned16(6), 100, GAMMA, 0, NEW))
        }
        val bytes = input.bytes(info.at, minOf(info.size, 10))
        if (bytes.size < 4) throw DjvuFormatException("A page that says nothing about itself")
        // Older files say less; a number that isn't known is 255 there
        fun at(index: Int) = if (index < bytes.size) bytes.unsigned(index) else 0xFF
        val version = if (bytes.size < 5) NEW else at(4) or if (at(5) == 0xFF) 0 else at(5) shl 8
        val resolution = (at(6) or (at(7) shl 8)).takeIf { it in 25..6000 } ?: 300
        val gamma = (at(8) / 10f).takeIf { it in 0.3f..5f } ?: GAMMA
        val turns = if (bytes.size < 10) 0 else when (at(9) and 7) {
            6 -> 3
            2 -> 2
            5 -> 1
            else -> 0
        }
        return checked(DjvuInfo(bytes.unsigned16(0), bytes.unsigned16(2), resolution, gamma, turns, version))
    }

    private fun checked(info: DjvuInfo): DjvuInfo = if (info.width > 0 && info.height > 0) info else throw DjvuFormatException("An empty page")

    companion object {
        /** What screens show, and what a page is meant for when it doesn't say. */
        const val GAMMA = 2.2f

        /** The version of a page that doesn't say it, as good as the newest. */
        private const val NEW = 24

        private const val HEAD = 8

        /** Chunks in a file at the most, and in a page with everything it shares. */
        private const val MOST_IN_FILE = 131_072
        private const val MOST_CHUNKS = 4_096
        private const val MOST_IN_DIRECTORY = 16 shl 20

        private const val DEEPEST = 16
        private const val LONGEST_NAME = 1_024

        /** Of a part no directory names. */
        private val NAMELESS = Label("", null, null)

        fun isDjvu(source: ByteSource): Boolean = begin(PdfInput(source).bytes(0, 16)) != null

        /** Where the outermost chunk begins; a few files lack the four letters before it. */
        private fun begin(head: ByteArray): Long? {
            if (head.size < 16) return null
            val text = String(head, Charsets.ISO_8859_1)
            val at = if (text.startsWith("AT&T")) 4 else 0
            return at.toLong().takeIf { text.startsWith("FORM", at) && text.substring(at + 8, at + 12) in setOf("DJVM", "DJVU", "PM44", "BM44") }
        }

        /** Throws a [DjvuFormatException] when it isn't a DjVu file the app can read. */
        fun read(source: ByteSource): DjvuFile {
            val input = PdfInput(source)
            val begin = begin(input.bytes(0, 16)) ?: throw DjvuFormatException("Not a DjVu file")
            val form = chunk(input, begin, input.size) ?: throw DjvuFormatException("Nothing in the file")
            val chunks = inside(input, form, MOST_IN_FILE)
            if (chunks.any { it.id == "SINF" || it.id == "CELX" }) throw DjvuFormatException("A protected file", DjvuProblem.PROTECTED)
            if (kind(input, form) != "DJVM") return DjvuFile(input, listOf(Part(NAMELESS, Kind.PAGE, form)))
            val directory = chunks.firstOrNull { it.id == "DIRM" && it.size <= MOST_IN_DIRECTORY }?.let { input.bytes(it.at, it.size) }
            if (directory != null && directory.isNotEmpty() && directory.unsigned(0) and 0x80 == 0) throw DjvuFormatException("The pages are in other files", DjvuProblem.IN_PARTS)
            val listed = try {
                directory?.let { readDirectory(input, it) }
            } catch (_: DjvuFormatException) {
                null
            }
            // Without a directory that can be read the pages are at least there one after another
            val parts = listed ?: chunks.filter { it.id == "FORM" }.map { Part(NAMELESS, if (kind(input, it) == "DJVU") Kind.PAGE else Kind.SHARED, it) }
            if (parts.none { it.isPage }) throw DjvuFormatException("A document without pages")
            return DjvuFile(input, parts, chunks.firstOrNull { it.id == "NAVM" })
        }

        private fun readDirectory(input: PdfInput, directory: ByteArray): List<Part> {
            if (directory.size < 3) throw DjvuFormatException("The directory ended too early")
            // The first version has the sizes beside the places, and other flags
            val isOldest = directory.unsigned(0) and 0x7F == 0
            val step = if (isOldest) 7 else 4
            val count = directory.unsigned16(1)
            val after = 3 + step * count
            if (count == 0 || directory.size < after) throw DjvuFormatException("The directory ended too early")
            val names = Bzz.unpack(directory, after)
            // The sizes come first, three bytes each, but each part says its own too
            val flags = if (isOldest) 0 else 3 * count
            var at = flags + count
            fun text(): String {
                val from = at
                while (at < names.size && names[at].toInt() != 0) at++
                if (from >= names.size) throw DjvuFormatException("The directory ended too early")
                return String(names, from, at++ - from)
            }
            return (0 until count).mapNotNull { index ->
                val identifier = text()
                val flag = names.unsigned(flags + index)
                val kind = when {
                    if (isOldest) flag and 1 != 0 else flag and 0x3F == 1 -> Kind.PAGE
                    !isOldest && flag and 0x3F == 3 -> Kind.SHARED_ANNOTATIONS
                    else -> Kind.SHARED
                }
                val name = if (flag and (if (isOldest) 2 else 0x80) != 0) text() else null
                val title = if (flag and (if (isOldest) 4 else 0x40) != 0) text() else null
                chunk(input, directory.unsigned32(3 + step * index), input.size)?.takeIf { it.id == "FORM" }?.let { Part(Label(identifier, name, title), kind, it) }
            }.ifEmpty { throw DjvuFormatException("The directory leads nowhere") }
        }

        private fun chunk(input: PdfInput, at: Long, end: Long): Chunk? {
            if (at + HEAD > end) return null
            val head = input.bytes(at, HEAD)
            if (head.size < HEAD) return null
            // The last one of a cut file is what there is of it
            return Chunk(String(head, 0, 4, Charsets.ISO_8859_1), at + HEAD, minOf(head.unsigned32(4), end - at - HEAD, Int.MAX_VALUE.toLong()).toInt())
        }

        private fun kind(input: PdfInput, form: Chunk): String = String(input.bytes(form.at, 4), Charsets.ISO_8859_1)

        /** The first [most] chunks inside a FORM, whose first four bytes say what it holds. */
        private fun inside(input: PdfInput, form: Chunk, most: Int): List<Chunk> {
            val end = form.at + form.size
            val chunks = ArrayList<Chunk>()
            var at = form.at + 4
            while (chunks.size < most) {
                // Each begins at an even place
                val chunk = chunk(input, at + (at and 1), end) ?: break
                chunks += chunk
                at = chunk.at + chunk.size
            }
            return chunks
        }
    }
}
