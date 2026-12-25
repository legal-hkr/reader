package sh.hnet.reader.ui.reading

import org.junit.Assert.assertEquals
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
}
