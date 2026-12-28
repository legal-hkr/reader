package sh.hnet.reader.text

/** Where the letters of a word begin, and where the last one ends, from their [boxes]: between two letters half way from one to the other. They go to the left in a word that is read from the right. Null when nothing is known of the first or of the last one. */
fun letterEdges(boxes: List<Box?>): IntArray? {
    val first = boxes.firstOrNull() ?: return null
    val last = boxes.last() ?: return null
    if (last.left < first.left && last.right < first.right) return letterEdges(boxes.map { box -> box?.run { Box(-right, top, -left, bottom) } })?.also { edges -> edges.indices.forEach { edges[it] = -edges[it] } }
    val edges = IntArray(boxes.size + 1)
    edges[0] = first.left
    for (at in 1 until boxes.size) {
        val before = boxes[at - 1]?.right
        val after = boxes[at]?.left
        val edge = if (before != null && after != null) (before + after) / 2 else before ?: after ?: edges[at - 1]
        // Never back: the letters of a slanted word lie over each other
        edges[at] = edge.coerceAtLeast(edges[at - 1])
    }
    edges[boxes.size] = last.right.coerceAtLeast(edges[boxes.size - 1])
    return edges
}
