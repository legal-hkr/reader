package sh.hnet.reader.ui.reading

/** Which of the [candidates] is seen best over everything that lies [beneath], all given as luminances from 0 to 1: the one whose weakest contrast is the strongest. */
fun clearest(candidates: List<Float>, beneath: List<Float>): Int = candidates.indices.maxBy { index -> beneath.minOfOrNull { contrast(candidates[index], it) } ?: 0f }

/** WCAG's contrast of two luminances, from 1 to 21. */
fun contrast(one: Float, other: Float): Float = (maxOf(one, other) + 0.05f) / (minOf(one, other) + 0.05f)
