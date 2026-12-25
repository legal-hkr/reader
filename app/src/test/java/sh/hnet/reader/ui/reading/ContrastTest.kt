package sh.hnet.reader.ui.reading

import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContrastTest {
    // About the light theme's primary and the dark theme's
    private val dark = 0.12f
    private val light = 0.55f

    @Test
    fun contrastGoesFromOneToTwentyOne() {
        assertEquals(1f, contrast(0.4f, 0.4f), 1e-4f)
        assertEquals(21f, contrast(0f, 1f), 1e-3f)
        assertEquals(contrast(0.2f, 0.7f), contrast(0.7f, 0.2f), 0f)
    }

    @Test
    fun darkOnPaperAndLightOnTheDark() {
        for (candidates in listOf(listOf(dark, light), listOf(light, dark))) {
            assertEquals(dark, candidates[clearest(candidates, listOf(1f, 1f, 1f))], 0f)
            assertEquals(light, candidates[clearest(candidates, listOf(0f, 0.01f))], 0f)
        }
    }

    @Test
    fun printPassingUnderItDoesNotChangeIt() {
        assertEquals(0, clearest(listOf(dark, light), listOf(1f, 1f, 0f, 1f)))
        assertEquals(0, clearest(listOf(dark, light), listOf(1f, 0f, 0f, 0f)))
    }

    @Test
    fun withNothingBeneathItIsTheFirst() = assertEquals(0, clearest(listOf(dark, light), emptyList()))

    // By the tones of Material's palettes: primaryFixedDim, inversePrimary, primaryContainer, onPrimaryFixedVariant, secondaryFixedDim, secondaryContainer, onSecondaryFixedVariant
    private val purple = listOf(0xFFD0BCFF, 0xFFD0BCFF, 0xFFEADDFF, 0xFF4F378B, 0xFFCCC2DC, 0xFFE8DEF8, 0xFF4A4458)
    private val purpleDark = listOf(0xFFD0BCFF, 0xFF6750A4, 0xFF4F378B, 0xFF4F378B, 0xFFCCC2DC, 0xFF4A4458, 0xFF4A4458)
    private val gray = listOf(0xFF474747, 0xFFC6C6C6, 0xFF3B3B3B, 0xFFE2E2E2, 0xFFABABAB, 0xFFD4D4D4, 0xFF3B3B3B)
    private val grayDark = listOf(0xFF474747, 0xFF5E5E5E, 0xFFD4D4D4, 0xFFE2E2E2, 0xFFABABAB, 0xFF474747, 0xFF3B3B3B)

    @Test
    fun aMarkIsSeenAndLeavesThePrintReadable() {
        // A mark was invisible on white paper in the dark theme, and black under black print in the light one
        for (theme in listOf(purple, purpleDark, gray, grayDark)) for ((paper, print) in listOf(0xFFFFFFFF to 0xFF000000, 0xFFF4ECD8 to 0xFF202020, 0xFFFFFFFF to 0xFF1A4DB3, 0xFF000000 to 0xFFFFFFFF, 0xFF1E1E1E to 0xFFE0E0E0)) {
            val (color, blend) = markOn(Color(paper), theme.map { Color(it) })
            val light = blend == BlendMode.Multiply
            assertEquals(Color(paper).luminance() > 0.5f, light)
            val marked = laidOn(Color(paper), color, light).luminance()
            assertTrue(contrast(marked, Color(paper).luminance()) >= 1.3f)
            assertTrue(contrast(marked, laidOn(Color(print), color, light).luminance()) >= 4.5f)
        }
    }
}
