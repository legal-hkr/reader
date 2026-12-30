package sh.hnet.reader.document

import org.junit.Assert.assertEquals
import org.junit.Test
import sh.hnet.reader.structure.ByteArraySource

class OpenProblemTest {
    private fun problem(bytes: ByteArray) = OpenProblem.ofContent(ByteArraySource(bytes))

    private fun djvu(name: String) = checkNotNull(javaClass.getResourceAsStream("/djvu/$name.djvu")).use { it.readBytes() }

    @Test
    fun theFileSaysWhatIsWrong() {
        assertEquals(OpenProblem.EMPTY, problem(ByteArray(0)))
        assertEquals(OpenProblem.NOT_SUPPORTED, problem("A shopping list".toByteArray()))
        assertEquals(OpenProblem.DAMAGED, problem("%PDF-1.7 and nothing more".toByteArray()))
        assertEquals(OpenProblem.IN_PARTS, problem(djvu("in-parts")))
        assertEquals(OpenProblem.PROTECTED_DJVU, problem(djvu("protected")))
        // The directory, and no page any more
        assertEquals(OpenProblem.DAMAGED, problem(djvu("shared").copyOf(60)))
    }
}
