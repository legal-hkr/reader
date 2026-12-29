package sh.hnet.reader.document

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sh.hnet.reader.annotations.Edits
import sh.hnet.reader.pages.PageBox

class DraftsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var directory: File
    private lateinit var drafts: Drafts
    private val one = Any()
    private val other = Any()
    private val first = Draft(Edits().adding(0, listOf(PageBox(0.1, 0.1, 0.2, 0.2)), 0xFF0000))
    private val second = Draft(Edits().adding(1, listOf(PageBox(0.3, 0.3, 0.4, 0.4)), 0x00FF00))
    private val none = Draft(Edits())

    @Before
    fun begin() {
        directory = File(folder.root, "drafts")
        drafts = Drafts(directory)
    }

    @Test
    fun comesBackAfterTheProcessHasEnded() = runBlocking {
        drafts.keep("a", first, one)
        assertEquals(first, Drafts(directory).open("a", other))
        drafts.forget("a", one)
        assertNull(Drafts(directory).open("a", other))
    }

    @Test
    fun anotherScreenNeitherTakesNorTouchesIt() = runBlocking {
        drafts.keep("a", first, one)
        assertNull(drafts.open("a", other))
        drafts.keep("a", second, other)
        drafts.keep("a", none, other)
        drafts.forget("a", other)
        drafts.release("a", other)
        assertEquals(first, drafts.open("a", one))
    }

    @Test
    fun whatAScreenLeavesWaitsForTheNextOneThatOpensTheDocument() = runBlocking {
        drafts.keep("a", first, one)
        drafts.release("a", one)
        // Open all the time, it has never been given the draft
        drafts.keep("a", second, other)
        drafts.keep("a", none, other)
        drafts.forget("a", other)
        assertEquals(first, drafts.open("a", other))
        // Now it is its own
        drafts.keep("a", second, other)
        assertEquals(second, Drafts(directory).open("a", one))
    }

    @Test
    fun aDraftOfAnEarlierProcessIsNotDroppedByWhoHasNotOpenedIt() = runBlocking {
        drafts.keep("a", first, one)
        val later = Drafts(directory)
        later.keep("a", none, other)
        later.keep("a", second, other)
        assertEquals(first, later.open("a", one))
    }

    @Test
    fun aSaveThatOutlivesItsScreenStillEndsIt() = runBlocking {
        drafts.keep("a", first, one)
        drafts.release("a", one)
        drafts.forget("a", one)
        assertFalse(drafts.has("a"))
        drafts.keep("a", second, other)
        assertTrue(drafts.has("a"))
    }

    @Test
    fun oneThatHasGrownSinceItWasSavedElsewhereStays() = runBlocking {
        drafts.keep("a", first, one)
        val kept = File(directory, "a").lastModified()
        drafts.dropUnlessNewer("a", kept + 1)
        assertTrue("on a screen", drafts.has("a"))
        drafts.release("a", one)
        drafts.dropUnlessNewer("a", kept - 1)
        assertTrue("newer", drafts.has("a"))
        drafts.dropUnlessNewer("a", kept)
        assertFalse(drafts.has("a"))
    }

    @Test
    fun whatWasOnlyBeingWrittenGoes() = runBlocking {
        drafts.keep("a", first, one)
        drafts.keep("old", first, one)
        File(directory, "old").setLastModified(1000)
        File(directory, "a.new").writeText("half")
        Drafts(directory).clean(2000)
        assertEquals(listOf("a"), directory.list()!!.toList())
        File(directory, "a.new").writeText("half")
        drafts.forget("a", one)
        assertEquals(emptyList<String>(), directory.list()!!.toList())
    }
}
