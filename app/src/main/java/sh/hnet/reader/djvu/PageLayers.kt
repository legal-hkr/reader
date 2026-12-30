package sh.hnet.reader.djvu

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow
import kotlin.math.roundToInt
import sh.hnet.reader.pages.Pixels

/**
 * A page taken apart, as the format keeps it: a picture of the paper and of what is printed on it in halftones, usually smaller than the page, and over it black shapes at the full size, each with a color. Any part of it can be missing.
 *
 * Its pictures are coarse at first; [refine] makes them finer step by step. Used by one thread at a time.
 *
 * @param inks The colors of the shapes as a picture under them, in place of a [palette]
 * @param isShort Whether a part of it is missing only because there was no memory for it
 * @param isUnreadable Whether there is something on it and nothing of that could be read
 */
class PageLayers internal constructor(val info: DjvuInfo, internal val background: LayerPicture?, internal val mask: Mask?, internal val palette: Palette?, internal val inks: LayerPicture?, val isShort: Boolean, val isUnreadable: Boolean) {
    private val maskBytes = mask?.bytes ?: 0

    /** About how much memory the page takes; its pictures are put together only when they are painted. */
    val bytes: Long get() = maskBytes + (background?.bytes ?: 0) + (inks?.bytes ?: 0)

    /** Adds the next piece of the page's pictures; false when they are complete. */
    fun refine(): Boolean = background?.refine() == true || inks?.refine() == true
}

/**
 * Decodes the pages of a document, one at a time.
 *
 * @param helpers Threads for the parts of a page that don't wait for each other
 * @param jpeg Reads a JPEG, which a few files have in place of the waves; null when it can't
 */
class PageDecoder(private val file: DjvuFile, helpers: Executor? = null, private val jpeg: (ByteArray) -> Pixels?) {
    private val together = Together(helpers)

    /** The shapes pages in a row share, by where in the file they are; the last ones used. */
    private val known = object : LinkedHashMap<Long, List<Model>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Long, List<Model>>): Boolean = size > 2
    }

    /** Shared shapes, already [known] or still packed, and those they build on themselves. */
    private class Dictionary(val at: Long, private var shapes: List<Model>?, private val packed: ByteArray?, private val effort: ShapeDecoder.Effort, val below: Dictionary?) {
        fun shapes(): List<Model> = shapes ?: ShapeDecoder(packed!!, effort = effort) { below?.shapes().orEmpty() }.dictionary().also { shapes = it }

        /** The shapes, if they were needed. */
        fun read(): List<Model>? = shapes
    }

    /** What can be read of a page, its pictures from their first pieces; damaged parts are left out. */
    fun decode(page: Int): PageLayers {
        val info = file.info(page)
        val tones = tones(info.gamma)
        val content = file.content(page)
        // The file is read by this thread alone, and no more of it than a page can need
        var left = MOST_PACKED
        fun packed(chunk: DjvuFile.Chunk): ByteArray? = if (chunk.size > left) null else file.bytes(chunk).also { left -= it.size }
        val effort = ShapeDecoder.Effort()
        fun dictionary(of: DjvuFile.Content): Dictionary? {
            val chunk = of.first("Djbz") ?: return of.shared.firstNotNullOfOrNull(::dictionary)
            known[chunk.at]?.let { return Dictionary(chunk.at, it, null, effort, null) }
            return Dictionary(chunk.at, null, packed(chunk) ?: return null, effort, of.shared.firstNotNullOfOrNull(::dictionary))
        }
        val dictionary = dictionary(content)
        val isShort = AtomicBoolean()

        /** A page may be made to take more memory than there is; then it is shown without that part, as without a damaged one. */
        fun <T> attempt(read: () -> T?): T? = try {
            read()
        } catch (_: DjvuFormatException) {
            null
        } catch (_: OutOfMemoryError) {
            isShort.set(true)
            null
        }

        val chunks = content.all().filter { it.id in DRAWN }.mapNotNull { chunk -> packed(chunk)?.let { chunk.id to it } }.groupBy({ it.first }, { it.second })

        fun picture(waves: String, photo: String?): LayerPicture? = chunks[waves]?.let { attempt { LayerPicture(it, tones, together) } }
            ?: chunks[photo]?.let { attempt { jpeg(it.first()) } }?.let { LayerPicture(it, tones, together) }

        val palette = chunks["FGbz"]?.let { attempt { Palette.read(it.first()) } }
        var mask: Mask? = null
        var background: LayerPicture? = null
        var inks: LayerPicture? = null
        together.run(
            listOf(
                { mask = attempt { chunks["Sjbz"]?.let { ShapeDecoder(it.first(), info.version) { dictionary?.shapes().orEmpty() }.mask() } ?: chunks["Smmr"]?.let { FaxDecoder.read(it.first()) } } },
                { background = picture("BG44", "BGjp") ?: picture("PM44", null) ?: picture("BM44", null) },
                { if (palette == null) inks = picture("FG44", "FGjp") },
            ),
        )
        // The page's own at the end, as the last ones are kept
        generateSequence(dictionary) { it.below }.toList().asReversed().forEach { part -> part.read()?.let { known[part.at] = it } }
        if (mask == null) return PageLayers(info, background, null, null, null, isShort.get(), isUnreadable = background == null && chunks.isNotEmpty())
        return PageLayers(info, background, mask, if (tones == null) palette else palette?.map { tuned(it, tones) }, inks, isShort.get(), isUnreadable = false)
    }

    private companion object {
        val DRAWN = setOf("Sjbz", "Smmr", "FGbz", "FG44", "FGjp", "BG44", "BGjp", "PM44", "BM44")

        /** Bytes of the file for one page, all of it packed: a scan at 600 dots per inch has a few million. */
        const val MOST_PACKED = 64 shl 20

        /** How each brightness is shown when the page was meant for another kind of screen; null when it wasn't. */
        fun tones(gamma: Float): IntArray? {
            val change = gamma / DjvuFile.GAMMA
            if (change in 0.95f..1.05f) return null
            return IntArray(256) { ((it / 255f).pow(change) * 255).roundToInt() }
        }
    }
}
