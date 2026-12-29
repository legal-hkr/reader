package sh.hnet.reader.annotations

import java.util.Locale
import kotlinx.serialization.Serializable
import sh.hnet.reader.pages.PageBox

/** The inks of the highlighter (SPEC §6.12.3): fixed, as they become part of the document. [color] is 0xRRGGBB. */
enum class HighlighterInk(val color: Int) {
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

/** Which highlight of a [page]: the one at [place] in the file's list, or a new one, by its [number]. */
@Serializable
data class HighlightKey(val page: Int, val place: Int? = null, val number: Int = 0)

/** A highlight as it is to be: over [lines] of the page as it is seen, in [color] (0xRRGGBB). [hasNote]: somebody has written something about it in another program. */
@Serializable
data class Highlight(val key: HighlightKey, val lines: List<PageBox>, val color: Int, val hasNote: Boolean = false)

/**
 * What has been done to a document's annotations since it was last saved.
 *
 * @param highlights The new ones, and those of the file that look different now
 * @param removed Those of the file that are to go
 */
@Serializable
data class Edits(val highlights: List<Highlight> = emptyList(), val removed: Set<HighlightKey> = emptySet()) {
    val isEmpty: Boolean get() = highlights.isEmpty() && removed.isEmpty()

    val pages: Set<Int> get() = (highlights.map { it.key } + removed).mapTo(HashSet()) { it.page }

    /** The highlights of the file that don't look as they do there. */
    val touched: Set<HighlightKey> get() = highlights.mapNotNullTo(HashSet(removed)) { highlight -> highlight.key.takeIf { it.place != null } }

    /** With one more over [lines] of a [page]. */
    fun adding(page: Int, lines: List<PageBox>, color: Int): Edits =
        copy(highlights = highlights + Highlight(HighlightKey(page, number = (highlights.maxOfOrNull { it.key.number } ?: 0) + 1), lines, color))

    /** With [highlight] in place of the one it was. */
    fun changing(highlight: Highlight): Edits =
        if (highlights.any { it.key == highlight.key }) copy(highlights = highlights.map { if (it.key == highlight.key) highlight else it }) else copy(highlights = highlights + highlight)

    fun removing(key: HighlightKey): Edits = Edits(highlights.filter { it.key != key }, if (key.place != null) removed + key else removed)

    /** As if nothing had been done to these. */
    fun without(keys: Set<HighlightKey>): Edits = Edits(highlights.filter { it.key !in keys }, removed - keys)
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
