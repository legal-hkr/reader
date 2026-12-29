package sh.hnet.reader.structure

import sh.hnet.reader.pages.PageBox

/**
 * A highlight the file has.
 *
 * @param place Its index in the page's list of annotations
 * @param lines The text it lies on, as the page is seen
 * @param color 0xRRGGBB, null when the file names none
 * @param canChange Whether it is an object of its own, which can be written anew
 * @param hasNote Whether there is a note to it, or an answer
 */
class PageHighlight(val place: Int, val lines: List<PageBox>, val color: Int?, val canChange: Boolean, val hasNote: Boolean = false)
