package sh.hnet.reader.annotations

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.PageBox

class EditsTest {
    private val lines = listOf(PageBox(0.1, 0.2, 0.3, 0.22))
    private val old = AnnotationKey(3, place = 2)

    @Test
    fun aNewOneThatIsRemovedLeavesNothing() {
        val one = Edits().adding(0, lines, 1).adding(0, lines, 2)
        val (first, second) = one.highlights.map { it.key }
        assertFalse(first == second)
        assertEquals(listOf(second), one.removing(first).highlights.map { it.key })
        assertTrue(one.removing(first).removing(second).isEmpty)
    }

    @Test
    fun oneOfTheFileIsRememberedWhenItChangesOrGoes() {
        val changed = Edits().changing(Highlight(old, lines, 5)).changing(Highlight(old, lines, 6))
        assertEquals(listOf(6), changed.highlights.map { it.color })
        assertEquals(setOf(old), changed.touched)
        val gone = changed.removing(old)
        assertEquals(setOf(old), gone.touched)
        assertTrue(gone.highlights.isEmpty())
        assertEquals(setOf(3), gone.pages)
        assertEquals(emptySet<AnnotationKey>(), Edits().adding(1, lines, 1).touched)
    }

    @Test
    fun comesBackFromText() {
        val edits = Edits().adding(1, lines, 0xFFE04D).changing(Highlight(old, lines, 5)).removing(AnnotationKey(4, place = 0))
        assertEquals(edits, Json.decodeFromString(Edits.serializer(), Json.encodeToString(Edits.serializer(), edits)))
    }

    @Test
    fun stepsGoBackAndForth() {
        val steps = Steps(0).on(1).on(2)
        assertEquals(1, steps.undone().now)
        assertEquals(2, steps.undone().redone().now)
        assertEquals(0, steps.undone().undone().undone().now)
        val other = steps.undone().on(5)
        assertFalse(other.canRedo)
        assertEquals(1, other.undone().now)
        // Nothing done is no step
        assertFalse(Steps(0).on(0).canUndo)
    }

    @Test
    fun whatCantBeChangedIsLeftOutOfEveryStep() {
        val steps = Steps(0).on(1).on(3).on(4)
        val kept = steps.changed { it / 2 * 2 }
        assertEquals(4, kept.now)
        assertEquals(2, kept.undone().now)
        assertEquals(0, kept.undone().undone().now)
        assertFalse(kept.undone().undone().canUndo)
        assertEquals(4, kept.undone().redone().now)
        assertFalse(Steps(0).on(1).changed { 0 }.canUndo)
    }

    @Test
    fun oneThatCantBeChangedLeavesTheOthers() {
        val lines = listOf(PageBox(0.1, 0.1, 0.5, 0.2))
        val key = AnnotationKey(0, 2)
        val edits = Edits().adding(0, lines, 1).changing(Highlight(key, lines, 5)).removing(AnnotationKey(1, 0))
        assertEquals(Edits().adding(0, lines, 1).removing(AnnotationKey(1, 0)), edits.without(setOf(key)))
    }

    @Test
    fun anUnknownInkIsTheFirst() {
        assertEquals(HighlighterInk.PINK, HighlighterInk.named("pink"))
        assertEquals(HighlighterInk.YELLOW, HighlighterInk.named("purple"))
        assertEquals(HighlighterInk.YELLOW, HighlighterInk.named(null))
    }
}
