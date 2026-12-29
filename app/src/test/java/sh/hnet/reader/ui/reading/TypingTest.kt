package sh.hnet.reader.ui.reading

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import sh.hnet.reader.annotations.AnnotationKey
import sh.hnet.reader.annotations.Edits
import sh.hnet.reader.annotations.PenInk
import sh.hnet.reader.annotations.TextBox
import sh.hnet.reader.annotations.TextExtent
import sh.hnet.reader.annotations.TextPage
import sh.hnet.reader.annotations.TextSize
import sh.hnet.reader.annotations.laidOut
import sh.hnet.reader.pages.PageBox

class TypingTest {
    private val page = TextPage(595.0, 842.0)
    private fun measure(text: String, size: Double, width: Int) = TextExtent((text.length * size * 5).toInt().coerceAtMost(width), (size * 12).toInt())
    private val inFile = TextBox(AnnotationKey(0, place = 3), PageBox(0.1, 0.1, 0.1, 0.1), "abc", PenInk.RED.color, 13.0).laidOut(page, ::measure)
    private val edits = Edits().adding(0, listOf(PageBox(0.0, 0.0, 0.1, 0.1)), 1)

    private fun typing(text: TextBox, isNew: Boolean) = Typing(text, isNew, page, ::measure)

    @Test
    fun aNewTextIsThereOnceSomethingIsTyped() {
        val typing = typing(inFile.copy(key = AnnotationKey(0), text = ""), isNew = true)
        assertSame(edits, typing.on(edits))
        typing.field.setTextAndPlaceCursorAtEnd(" \n")
        assertSame(edits, typing.on(edits))
        typing.field.setTextAndPlaceCursorAtEnd("new \n")
        val text = typing.on(edits).texts.single()
        assertEquals("new", text.text)
        // The number after the highlight's
        assertEquals(AnnotationKey(0, number = 2), text.key)
    }

    @Test
    fun anotherOneIsChangedOnlyWhenItIs() {
        val typing = typing(inFile, isNew = false)
        assertSame(edits, typing.on(edits))
        typing.field.setTextAndPlaceCursorAtEnd("abc ")
        assertSame(edits, typing.on(edits))
        // Its own size, which is none of the three, stays until another one is chosen
        typing.look = typing.look.copy(hasBackground = false)
        assertEquals(listOf(inFile.copy(hasBackground = false)), typing.on(edits).texts)
        typing.look = typing.look.copy(size = TextSize.LARGE)
        assertEquals(20.0, typing.on(edits).texts.single().size, 0.0)
        typing.field.setTextAndPlaceCursorAtEnd("")
        assertEquals(setOf(inFile.key), typing.on(edits).removed)
    }
}
