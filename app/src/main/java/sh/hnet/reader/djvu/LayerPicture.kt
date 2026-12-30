package sh.hnet.reader.djvu

import sh.hnet.reader.pages.Pixels

/** A picture of a page, put together from its waves at the size it is asked for: a small page needs only a part of them. It is there from its first chunk on, and [refine] adds the others. Used by one thread at a time. */
internal class LayerPicture private constructor(val width: Int, val height: Int, private var waves: Wavelet?, chunks: List<ByteArray>, private var made: Pixels?, private val tones: IntArray?, private val together: Together) {
    private constructor(waves: Wavelet, chunks: List<ByteArray>, tones: IntArray?, together: Together) : this(waves.width, waves.height, waves, chunks, null, tones, together)

    /** A picture in waves, from its [chunks], of which there is at least one. */
    constructor(chunks: List<ByteArray>, tones: IntArray?, together: Together) : this(Wavelet(chunks.first()), chunks.drop(1), tones, together)

    /** A photograph. */
    constructor(photo: Pixels, tones: IntArray?, together: Together) : this(photo.width, photo.height, null, emptyList(), photo.tuned(tones), tones, together)

    private val chunks = ArrayDeque(chunks)

    /** How many times smaller each way [made] is than the picture. */
    private var reduction = 1

    /** About how much memory it takes. */
    val bytes: Long get() = (waves?.bytes ?: 0) + chunks.sumOf { it.size.toLong() } + (made?.let { 4L * it.colors.size } ?: 0)

    /** How many of the page's pixels one of the picture's stands for: the same whole number both ways, when there is one that fits. */
    fun step(info: DjvuInfo): Pair<Double, Double> {
        for (step in 1..MOST_STEP) if ((info.width + step - 1) / step == width && (info.height + step - 1) / step == height) return step.toDouble() to step.toDouble()
        return info.width.toDouble() / width to info.height.toDouble() / height
    }

    /** Makes the picture finer with its next chunk; false when there is none. */
    fun refine(): Boolean {
        waves?.add(chunks.removeFirstOrNull() ?: return false) ?: return false
        made = null
        return true
    }

    /** The picture, at least 1 / [step] of its size, and how many times smaller it is. */
    fun at(step: Double): Pair<Pixels, Int> {
        var wanted = if (width.toLong() * height > MOST_PIXELS) 2 else 1
        while (wanted < 32 && wanted * 2 <= step) wanted *= 2
        made?.takeIf { reduction <= wanted }?.let { return it to reduction }
        val waves = waves ?: return made!! to reduction
        // Not two of them at a time
        made = null
        val pixels = waves.pixels(wanted, together).tuned(tones)
        made = pixels
        reduction = wanted
        // Nothing finer will be asked for
        if (wanted == 1 && chunks.isEmpty()) this.waves = null
        return pixels to wanted
    }

    private companion object {
        /** An A4 page at 300 dots per inch, all of it a photograph, is the largest one shown with all its pixels; those above it at half their size, or the memory of a phone wouldn't do. */
        const val MOST_PIXELS = 10_000_000L
        const val MOST_STEP = 12

        fun Pixels.tuned(tones: IntArray?): Pixels {
            if (tones != null) for (i in colors.indices) colors[i] = tuned(colors[i], tones)
            return this
        }
    }
}

/** [color] as each of its three parts is shown by [tones]. */
internal fun tuned(color: Int, tones: IntArray): Int = BLACK or (tones[color shr 16 and 0xFF] shl 16) or (tones[color shr 8 and 0xFF] shl 8) or tones[color and 0xFF]
