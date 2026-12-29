package sh.hnet.reader.annotations

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlinx.serialization.Serializable
import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.structure.PageMark

/** A color to mark or draw with (SPEC §6.12.3): fixed, as it becomes part of the document. [color] is 0xRRGGBB. */
sealed interface Ink {
    val color: Int
}

enum class HighlighterInk(override val color: Int) : Ink {
    YELLOW(0xFFE04D),
    GREEN(0xA5E88A),
    BLUE(0x94D2FF),
    PINK(0xFFADCF);

    /** The name it is kept under. */
    val id: String get() = name.lowercase(Locale.ROOT)

    companion object {
        /** By the name it is kept under; an unknown one, from a later version, is the first ink. */
        fun named(name: String?): HighlighterInk = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: YELLOW
    }
}

enum class PenInk(override val color: Int) : Ink {
    BLACK(0x000000),
    RED(0xE53935),
    BLUE(0x1E88E5),
    GREEN(0x43A047);

    val id: String get() = name.lowercase(Locale.ROOT)

    companion object {
        /** [other]: for a name nobody knows. */
        fun named(name: String?, other: PenInk = RED): PenInk = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: other
    }
}

/** How thick the pen draws, in points of the page. */
enum class PenWidth(val points: Double) {
    THIN(1.0),
    MEDIUM(2.0),
    THICK(4.0);

    val id: String get() = name.lowercase(Locale.ROOT)

    companion object {
        fun named(name: String?): PenWidth = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MEDIUM
    }
}

/** How large a text is written, in points of a sheet of A4. */
enum class TextSize(private val points: Double) {
    SMALL(10.0),
    MEDIUM(14.0),
    LARGE(20.0);

    val id: String get() = name.lowercase(Locale.ROOT)

    /** On a page of this size: in proportion to it, as a scan may be kept on a sheet of several feet (LOGIKA §5i, T4). */
    fun on(width: Double, height: Double): Double = max(round(points * min(width, height) / A4_WIDTH * 10), 1.0) / 10

    companion object {
        private const val A4_WIDTH = 595.0

        fun named(name: String?): TextSize = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MEDIUM

        /** The one a text of [points] on such a page is nearest to. */
        fun of(points: Double, width: Double, height: Double): TextSize = entries.minBy { abs(it.on(width, height) - points) }
    }
}

/** How texts are written: in [color] (0xRRGGBB), and on white or on nothing. */
data class TextLook(val color: Int = PenInk.BLUE.color, val size: TextSize = TextSize.MEDIUM, val hasBackground: Boolean = true) {
    /** The name its ink is kept under. */
    val ink: String get() = (PenInk.entries.firstOrNull { it.color == color } ?: PenInk.BLUE).id

    companion object {
        /** By what is kept of it; null, or a name from a later version, is as it is at first. */
        fun of(ink: String?, size: String?, hasBackground: Boolean?) = TextLook(PenInk.named(ink, PenInk.BLUE).color, TextSize.named(size), hasBackground ?: true)
    }
}

/** Which annotation of a [page]: the one at [place] in the file's list, or a new one, by its [number]. */
@Serializable
data class AnnotationKey(val page: Int, val place: Int? = null, val number: Int = 0)

/** Something on a page that isn't of the page itself. */
sealed interface Annotation {
    val key: AnnotationKey
}

/** A highlight as it is to be: over [lines] of the page as it is seen, in [color] (0xRRGGBB). [hasNote]: somebody has written something about it in another program. */
@Serializable
data class Highlight(override val key: AnnotationKey, val lines: List<PageBox>, val color: Int, val hasNote: Boolean = false) : Annotation

/** Lines drawn by hand, all in one [color] and [width] (in points of the page). [isStraight]: another program's, not smoothed. */
@Serializable
data class Drawing(override val key: AnnotationKey, val lines: List<List<InkPoint>>, val color: Int, val width: Double, val opacity: Double = 1.0, val isStraight: Boolean = false) : Annotation

/** A [text] in its [box] of the page as it is seen. [size]: of its letters, in points of the page. [isFixed]: its width was set by hand. */
@Serializable
data class TextBox(override val key: AnnotationKey, val box: PageBox, val text: String, val color: Int, val size: Double, val hasBackground: Boolean = true, val isFixed: Boolean = false) : Annotation

/** One of another program that can only be shown and removed; it always is in the file. [boxes]: where it lies. [lines]: what is drawn of it, by the app itself. */
class ForeignMark(override val key: AnnotationKey, val kind: PageMark.Kind, val boxes: List<PageBox>, val lines: List<PageMark.Line> = emptyList(), val color: Int = 0, val opacity: Double = 1.0) : Annotation

/**
 * What has been done to a document's annotations since it was last saved.
 *
 * @param highlights The new ones, and those of the file that look different now
 * @param removed Those of the file that are to go, of every kind
 * @param drawings As [highlights]
 * @param texts As [highlights]
 */
@Serializable
data class Edits(val highlights: List<Highlight> = emptyList(), val removed: Set<AnnotationKey> = emptySet(), val drawings: List<Drawing> = emptyList(), val texts: List<TextBox> = emptyList()) {
    val isEmpty: Boolean get() = highlights.isEmpty() && removed.isEmpty() && drawings.isEmpty() && texts.isEmpty()

    /** All that are new or look different, the topmost last. */
    val changed: List<Annotation> get() = highlights + drawings + texts

    val pages: Set<Int> get() = (changed.map { it.key } + removed).mapTo(HashSet()) { it.page }

    /** Those of the file that don't look as they do there. */
    val touched: Set<AnnotationKey> get() = changed.mapNotNullTo(HashSet(removed)) { one -> one.key.takeIf { it.place != null } }

    fun newKey(page: Int) = AnnotationKey(page, number = (changed.maxOfOrNull { it.key.number } ?: 0) + 1)

    /** With one more highlight over [lines] of a [page]. */
    fun adding(page: Int, lines: List<PageBox>, color: Int): Edits = copy(highlights = highlights + Highlight(newKey(page), lines, color))

    /** With [annotation] in place of the one it was, or as a new one. */
    fun changing(annotation: Annotation): Edits = when (annotation) {
        is Highlight -> copy(highlights = highlights.with(annotation))
        is Drawing -> copy(drawings = drawings.with(annotation))
        is TextBox -> copy(texts = texts.with(annotation))
        is ForeignMark -> this
    }

    private fun <T : Annotation> List<T>.with(one: T): List<T> = if (any { it.key == one.key }) map { if (it.key == one.key) one else it } else this + one

    fun removing(key: AnnotationKey): Edits = Edits(highlights.filter { it.key != key }, if (key.place != null) removed + key else removed, drawings.filter { it.key != key }, texts.filter { it.key != key })

    /** With nothing left of what this app has added: [own] are those of the file it has put there. Those of other programs are again as the file has them, but what was removed stays so. */
    fun clearing(own: Set<AnnotationKey>): Edits = Edits(removed = removed + own)

    /** As if nothing had been done to these. */
    fun without(keys: Set<AnnotationKey>): Edits = Edits(highlights.filter { it.key !in keys }, removed - keys, drawings.filter { it.key !in keys }, texts.filter { it.key !in keys })
}

/** What was done step by step, for Undo and Redo. */
data class Steps<T>(val now: T, private val before: List<T> = emptyList(), private val after: List<T> = emptyList()) {
    val canUndo: Boolean get() = before.isNotEmpty()
    val canRedo: Boolean get() = after.isNotEmpty()

    fun on(next: T): Steps<T> = if (next == now) this else Steps(next, before + now)

    fun undone(): Steps<T> = if (canUndo) Steps(before.last(), before.dropLast(1), after + now) else this

    fun redone(): Steps<T> = if (canRedo) Steps(after.last(), before + now, after.dropLast(1)) else this

    /** With [change] made to every step; one that then does nothing is left out. */
    fun changed(change: (T) -> T): Steps<T> {
        val now = change(now)
        fun toward(steps: List<T>) = steps.map(change).filterIndexed { at, one -> one != (steps.getOrNull(at + 1)?.let(change) ?: now) }
        return Steps(now, toward(before), toward(after))
    }
}
