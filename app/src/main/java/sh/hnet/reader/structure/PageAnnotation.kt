package sh.hnet.reader.structure

import sh.hnet.reader.pages.InkPoint
import sh.hnet.reader.pages.PageBox

/** What the file says of a page and its annotations; [width] and [height] in points, as it is seen. */
class AnnotatedPage(val width: Double, val height: Double, val annotations: List<PageAnnotation>)

/** An annotation the file has, of the kinds the app shows or changes. */
sealed interface PageAnnotation {
    /** Its index in the page's list of annotations. */
    val place: Int

    /** Whether it is an object of its own, which can be written anew. */
    val canChange: Boolean
}

/**
 * A highlight.
 *
 * @param lines The text it lies on, as the page is seen
 * @param color 0xRRGGBB, null when the file names none
 * @param hasNote Whether there is a note to it, or an answer
 */
class PageHighlight(override val place: Int, val lines: List<PageBox>, val color: Int?, override val canChange: Boolean, val hasNote: Boolean = false) : PageAnnotation

/**
 * Lines drawn by hand.
 *
 * @param lines As the page is seen; a part of them may lie beside it
 * @param width In points
 * @param isInk An Ink of another program, which the system doesn't show; this app's own are stamps, which it does
 */
class PageDrawing(override val place: Int, val lines: List<List<InkPoint>>, val color: Int, val width: Double, val opacity: Double, val isInk: Boolean, override val canChange: Boolean) : PageAnnotation

/** A text this app has written, in its [box] of the page as it is seen; a part of that may lie beside it. */
class PageText(override val place: Int, val box: PageBox, val text: String, val shape: TextShape, override val canChange: Boolean) : PageAnnotation

/** Another one that is only shown. The system shows a stamp and a text, but not the lines under and through a text: those are [lines]. */
class PageMark(override val place: Int, val kind: Kind, val boxes: List<PageBox>, val lines: List<Line>, val color: Int, val opacity: Double, override val canChange: Boolean) : PageAnnotation {
    enum class Kind { UNDERLINE, STRIKE_OUT, STAMP, TEXT }

    /** One line under a text or through it; [width] in points. */
    class Line(val from: InkPoint, val to: InkPoint, val width: Double)
}
