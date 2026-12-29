package sh.hnet.reader.pages

import kotlin.math.hypot
import kotlin.math.max
import kotlinx.serialization.Serializable

/** A part of a page, in fractions of its width and height as it is seen. */
@Serializable
data class PageBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
}

/** Where a link leads. */
sealed interface LinkTarget {
    data class Inside(val spot: Spot) : LinkTarget

    /** Outside the document, as the file has it. */
    data class Address(val text: String) : LinkTarget

    /** Another file, a program, a script: nothing the app opens. */
    data object NotSupported : LinkTarget
}

/** A link on a page; one that runs over several lines has a box for each. */
class PageLink(val boxes: List<PageBox>, val target: LinkTarget)

/**
 * The link under a finger at [x], [y] of the screen, the nearest when there are several (SPEC §6.8.2).
 *
 * @param links Those of the page that lies at [page] on the screen; of two at the same place the later one lies on top
 * @param least The least width and height a link has for a finger, in pixels
 */
fun linkUnder(links: List<PageLink>, page: PageRect, x: Double, y: Double, least: Double): PageLink? {
    var nearest: PageLink? = null
    var distance = Double.MAX_VALUE
    for (link in links) for (box in link.boxes) {
        val left = page.left + box.left * page.width
        val right = page.left + box.right * page.width
        val top = page.top + box.top * page.height
        val bottom = page.top + box.bottom * page.height
        val aside = max(0.0, (least - (right - left)) / 2)
        val above = max(0.0, (least - (bottom - top)) / 2)
        if (x < left - aside || x > right + aside || y < top - above || y > bottom + above) continue
        val away = hypot(max(0.0, max(left - x, x - right)), max(0.0, max(top - y, y - bottom)))
        if (away <= distance) {
            nearest = link
            distance = away
        }
    }
    return nearest
}
