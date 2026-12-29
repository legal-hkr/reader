package sh.hnet.reader.data

import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.hnet.reader.pages.Place

/** The table as the queries in [DocumentDao] treat it. */
private class FakeDao : DocumentDao {
    val rows = MutableStateFlow<Map<String, DocumentRecord>>(emptyMap())

    override suspend fun get(fingerprint: String) = rows.value[fingerprint]
    override suspend fun at(address: String) = rows.value.values.firstOrNull { it.address == address }
    override fun listed(): Flow<List<DocumentRecord>> = rows.map { all -> all.values.filter { it.address != null }.sortedByDescending { it.openedAt } }
    override fun bookmarks(fingerprint: String): Flow<List<String>> = rows.map { all -> listOfNotNull(all[fingerprint]?.bookmarks) }
    override suspend fun addresses() = rows.value.values.mapNotNull { it.address }
    override suspend fun all() = rows.value.values.toList()
    override suspend fun put(record: DocumentRecord) {
        rows.value += record.fingerprint to record
    }

    override suspend fun remove(fingerprint: String) {
        rows.value -= fingerprint
    }

    override suspend fun clear() {
        rows.value = emptyMap()
    }

    override suspend fun keepNewest(count: Int) {
        val newest = rows.value.values.sortedByDescending { it.usedAt }.take(count).toSet()
        rows.value = rows.value.filterValues { it in newest || it.bookmarks.isNotEmpty() }
    }

    override suspend fun keepListed(count: Int) {
        val kept = rows.value.values.filter { it.address != null }.sortedByDescending { it.openedAt }.take(count).map { it.fingerprint }.toSet()
        rows.value = rows.value.mapValues { (key, row) -> if (key in kept) row else row.copy(address = null, name = null) }
    }
}

private class FakeGrants(val lent: Set<String> = emptySet()) : FileGrants {
    val held = LinkedHashSet<String>()
    override fun keep(address: String) = address !in lent && (held.add(address) || true)
    override fun kept() = held.toList()
    override fun release(address: String) {
        held -= address
    }
}

class HistoryTest {
    private val dao = FakeDao()
    private val grants = FakeGrants(lent = setOf("mail"))
    private var on = true
    private var time = 0L
    private val history = History({ dao }, grants, { on }, { on = it }, { ++time })

    private suspend fun open(fingerprint: String, address: String, page: Int = 0) = history.opened(OpenedDocument(fingerprint, address, "$address.pdf", 10), Place(page, 0.0, 0.0, 1.0), page)
    private suspend fun place(fingerprint: String, address: String) = history.remembered(fingerprint, address)?.place
    private suspend fun listed() = history.entries.first().map { it.address }

    @Test
    fun theLastOpenedComesFirst() = runBlocking {
        open("a", "1")
        open("b", "2")
        open("a", "1")
        assertEquals(listOf("1", "2"), listed())
    }

    @Test
    fun readingKeepsTheOrderAndTheName() = runBlocking {
        open("a", "1")
        open("b", "2")
        history.save("a", Place(4, 0.5, 0.0, 2.0), 5)
        assertEquals(listOf("2", "1"), listed())
        val a = dao.get("a")!!
        assertEquals("1.pdf", a.name)
        assertEquals(5, a.current)
        assertEquals(Place(4, 0.5, 0.0, 2.0), place("a", "1"))
    }

    @Test
    fun aLentFileIsRememberedButNotListed() = runBlocking {
        open("a", "mail", page = 3)
        assertEquals(emptyList<String>(), listed())
        assertNull(dao.get("a")!!.name)
        assertEquals(3, place("a", "mail")!!.page)
    }

    @Test
    fun atTheBeginningThePlaceIsTakenOut() = runBlocking {
        open("a", "1", page = 3)
        history.save("a", Place.START, 0)
        assertEquals(listOf("1"), listed())
        assertEquals(Place.START, place("a", "1"))
        assertEquals(0, dao.get("a")!!.current)
        // Not listed: nothing is left of it, and nothing comes of opening it
        open("b", "mail", page = 3)
        history.save("b", Place.START, 0)
        assertNull(dao.get("b"))
        open("b", "mail")
        assertNull(dao.get("b"))
        // Read on from there
        history.save("b", Place(2, 0.0, 0.0, 1.0), 2)
        assertEquals(2, place("b", "mail")!!.page)
    }

    @Test
    fun aLentFileKnownFromElsewhereMovesItsEntryUp() = runBlocking {
        open("a", "1")
        open("b", "2")
        open("a", "mail")
        assertEquals(listOf("1", "2"), listed())
        assertEquals(setOf("1", "2"), grants.held)
    }

    @Test
    fun theSameDocumentElsewhereTakesItsEntryOver() = runBlocking {
        open("a", "old", page = 7)
        assertEquals(7, place("a", "new")!!.page)
        open("a", "new", page = 7)
        assertEquals(listOf("new"), listed())
        assertEquals(setOf("new"), grants.held)
    }

    @Test
    fun aChangedFileKeepsItsEntryAndPlace() = runBlocking {
        open("a", "1", page = 6)
        assertEquals(6, place("changed", "1")!!.page)
        open("changed", "1", page = 6)
        assertEquals(listOf("1"), listed())
        assertNull(dao.get("a"))
        assertEquals(setOf("1"), grants.held)
    }

    @Test
    fun undoPutsBackWhatWasRemoved() = runBlocking {
        open("a", "1", page = 2)
        val before = dao.get("a")
        val removed = history.remove("a")
        assertEquals(emptyList<String>(), listed())
        // The access waits for the snackbar, also while another change tidies up
        open("b", "2")
        assertTrue("1" in grants.held)
        history.undo(removed)
        assertEquals(before, dao.get("a"))
        assertTrue("1" in grants.held)
    }

    @Test
    fun withoutUndoTheAccessGoes() = runBlocking {
        open("a", "1")
        open("b", "2")
        val first = history.remove("a")
        val second = history.remove("b")
        history.forget(first)
        assertEquals(setOf("2"), grants.held)
        history.forget(second)
        assertEquals(emptySet<String>(), grants.held)
    }

    @Test
    fun aDocumentOpenedAgainBeforeTheSnackbarHasGoneStays() = runBlocking {
        open("a", "1", page = 2)
        val removed = history.remove("a")
        open("a", "1", page = 8)
        history.forget(removed)
        assertEquals(listOf("1"), listed())
        assertEquals(setOf("1"), grants.held)
    }

    @Test
    fun undoDoesNotUndoReading() = runBlocking {
        open("a", "1", page = 2)
        val removed = history.remove("a")
        // Still open in an entry of its own
        history.save("a", Place(9, 0.0, 0.0, 1.0), 9)
        history.undo(removed)
        assertEquals(listOf("1"), listed())
        assertEquals(9, place("a", "1")!!.page)
    }

    @Test
    fun undoKnowsOfReadingBackToTheBeginning() = runBlocking {
        open("a", "1", page = 5)
        val removed = history.remove("a")
        history.save("a", Place.START, 0)
        history.undo(removed)
        assertEquals(listOf("1"), listed())
        assertEquals(Place.START, place("a", "1"))
        // Without Undo nothing is left of it
        val again = history.remove("a")
        history.save("a", Place.START, 0)
        history.forget(again)
        assertEquals(emptyList<DocumentRecord>(), dao.all())
    }

    @Test
    fun theLookOfADocumentGoesWithIt() = runBlocking {
        open("a", "1", page = 4)
        history.choose("a", dark = true, single = false, margins = "m")
        history.save("a", Place.START, 0)
        assertEquals("m", history.remembered("a", "1")!!.margins)
        assertEquals(true, history.remembered("a", "1")!!.dark)
        assertEquals(false, history.remembered("a", "1")!!.single)
        // The file was changed; the screen asks first and opens it with what it learned
        assertEquals(true, history.remembered("changed", "1")!!.dark)
        history.opened(OpenedDocument("changed", "1", "1.pdf", 10, dark = true, single = false, margins = "m"), Place.START, 0)
        assertEquals(listOf(true to false), dao.all().map { it.dark to it.single })
        val removed = history.remove("changed")
        history.save("changed", Place(3, 0.0, 0.0, 1.0), 3)
        history.undo(removed)
        assertEquals(true, dao.get("changed")!!.dark)
        assertEquals(false, dao.get("changed")!!.single)
        assertEquals("m", dao.get("changed")!!.margins)
        history.choose("changed", dark = null, single = null, margins = null)
        assertNull(dao.get("changed")!!.dark)
        assertNull(dao.get("changed")!!.single)
    }

    @Test
    fun aLentFileKeepsOnlyWhatWasChosen() = runBlocking {
        open("a", "mail")
        history.choose("a", dark = false, single = null, margins = null)
        history.save("a", Place(2, 0.0, 0.0, 1.0), 2)
        history.save("a", Place.START, 0)
        assertEquals(false, dao.get("a")!!.dark)
        history.choose("a", dark = null, single = true, margins = null)
        assertEquals(true, dao.get("a")!!.single)
        history.choose("a", dark = null, single = null, margins = "m")
        assertEquals("m", dao.get("a")!!.margins)
        history.choose("a", dark = null, single = null, margins = null)
        assertNull(dao.get("a"))
        on = false
        history.choose("a", dark = true, single = true, margins = null)
        assertNull(dao.get("a"))
    }

    private suspend fun bookmarks(fingerprint: String) = history.bookmarks(fingerprint).first().toList()

    @Test
    fun bookmarksAreKeptInTheOrderOfThePages() = runBlocking {
        open("a", "1")
        for (page in listOf(9, 2, 10, 2)) history.mark("a", page, true)
        assertEquals(listOf(2, 9, 10), bookmarks("a"))
        history.mark("a", 9, false)
        history.mark("a", 5, false)
        assertEquals(listOf(2, 10), bookmarks("a"))
        // Reading on and opening it from elsewhere leave them alone
        history.save("a", Place(4, 0.0, 0.0, 1.0), 4)
        open("a", "moved")
        assertEquals(listOf(2, 10), bookmarks("a"))
        assertEquals(emptyList<Int>(), bookmarks("other"))
    }

    @Test
    fun aLentFileIsRememberedForItsBookmarks() = runBlocking {
        open("a", "mail")
        history.mark("a", 0, true)
        history.save("a", Place.START, 0)
        assertEquals(listOf(0), bookmarks("a"))
        assertEquals(emptyList<String>(), listed())
        history.mark("a", 0, false)
        assertNull(dao.get("a"))
    }

    @Test
    fun aChangedFileKeepsTheBookmarksItStillHasPagesFor() = runBlocking {
        open("a", "1")
        for (page in listOf(3, 9)) history.mark("a", page, true)
        history.opened(OpenedDocument("changed", "1", "1.pdf", 5), Place.START, 0)
        assertEquals(listOf(3), bookmarks("changed"))
        // Its next version was read from a mail before it was saved over this one
        open("next", "mail", page = 2)
        open("next", "1", page = 2)
        assertEquals(listOf(3), bookmarks("next"))
        assertNull(dao.get("changed"))
        // One with bookmarks keeps its own
        open("b", "2")
        history.mark("b", 1, true)
        open("b", "1")
        assertEquals(listOf(1), bookmarks("b"))
    }

    @Test
    fun bookmarksGoWithTheEntryAndComeBackWithIt() = runBlocking {
        open("a", "1")
        history.mark("a", 3, true)
        val removed = history.remove("a")
        assertEquals(emptyList<Int>(), bookmarks("a"))
        // Still open in an entry of its own, marked there and even listed again
        history.mark("a", 7, true)
        open("a", "1")
        history.undo(removed)
        assertEquals(listOf(3, 7), bookmarks("a"))
        val off = history.turnOff()
        history.mark("a", 1, true)
        assertEquals(emptyList<DocumentRecord>(), dao.all())
        history.turnOn()
        history.undo(off)
        assertEquals(listOf(3, 7), bookmarks("a"))
    }

    @Test
    fun documentsWithBookmarksDoNotGoWithTheOldest() = runBlocking {
        open("old", "mail", page = 1)
        history.mark("old", 1, true)
        repeat(1001) { open("f$it", "mail", page = 1) }
        assertNull(dao.get("f0"))
        assertEquals(listOf(1), bookmarks("old"))
    }

    @Test
    fun offMeansNothingIsKept() = runBlocking {
        open("a", "1")
        open("b", "mail", page = 1)
        val removed = history.turnOff()
        assertEquals(false, on)
        open("c", "3")
        history.save("a", Place(1, 0.0, 0.0, 1.0), 1)
        assertEquals(emptyList<DocumentRecord>(), dao.all())
        history.turnOn()
        history.undo(removed)
        assertEquals(setOf("a", "b"), dao.all().map { it.fingerprint }.toSet())
        assertEquals(setOf("1"), grants.held)
    }

    @Test
    fun clearingTakesEverything() = runBlocking {
        open("a", "1")
        open("b", "mail")
        history.clear()
        assertEquals(emptyList<DocumentRecord>(), dao.all())
        assertEquals(emptySet<String>(), grants.held)
    }

    @Test
    fun anEarlierProcessLeftAnAccess() = runBlocking {
        open("a", "1")
        grants.held += "left"
        history.prepare()
        assertEquals(setOf("1"), grants.held)
    }

    @Test
    fun theOldestGoSilently() = runBlocking {
        repeat(203) { open("f$it", "a$it") }
        assertEquals(200, listed().size)
        assertEquals(200, grants.held.size)
        // Its place is still known
        assertEquals(203, dao.all().size)
        assertNull(dao.get("f0")!!.address)
    }

    @Test
    fun aBrokenDatabaseDoesNotGetInTheWay() = runBlocking {
        val broken = History({ error("damaged") }, grants, { on }, { on = it })
        broken.prepare()
        assertNull(broken.remembered("a", "1"))
        broken.save("a", Place.START, 0)
        assertEquals(emptyList<DocumentRecord>(), broken.entries.first())
        // What the user asked for is told when it fails, and nothing new is written then
        assertTrue(runCatching { broken.turnOff() }.isFailure)
        assertEquals(false, on)
        assertTrue(runCatching { broken.clear() }.isFailure)
        on = true
        assertTrue(runCatching { broken.mark("a", 1, true) }.isFailure)
    }

    @Test
    fun nothingIsWrittenWhenTheSettingsCannotBeRead() = runBlocking {
        val unsure = History({ dao }, grants, { throw IOException() }, { on = it })
        unsure.opened(OpenedDocument("a", "1", "1.pdf", 10), Place.START, 0)
        unsure.save("a", Place.START, 0)
        assertEquals(emptyList<DocumentRecord>(), dao.all())
        assertEquals(emptySet<String>(), grants.held)
    }

    @Test
    fun theDocumentWrittenAnewGoesOnWithItsEntry() = runBlocking {
        open("a", "1", page = 3)
        history.mark("a", 5, true)
        history.rewritten("a", "b", isCopy = false)
        assertNull(dao.get("a"))
        val b = dao.get("b")!!
        assertEquals("1", b.address)
        assertTrue(b.bookmarks.isNotEmpty())
        assertEquals(3, place("b", "1")!!.page)
    }

    @Test
    fun aCopyTakesThePlaceAlongAndLeavesTheOriginalItsOwn() = runBlocking {
        open("a", "1", page = 3)
        history.rewritten("a", "b", isCopy = true)
        assertEquals("1", dao.get("a")!!.address)
        assertNull(dao.get("b")!!.address)
        assertEquals(3, place("b", "2")!!.page)
        on = false
        history.rewritten("a", "c", isCopy = true)
        assertNull(dao.get("c"))
    }

    @Test
    fun aDocumentThatIsAgainWhatItWasKeepsTheBookmarksOfBoth() = runBlocking {
        // A copy with annotations; then the original gets another bookmark, and the copy loses its annotations
        open("a", "1", page = 3)
        history.mark("a", 5, true)
        history.rewritten("a", "b", isCopy = true)
        open("b", "2", page = 3)
        history.mark("a", 7, true)
        history.rewritten("b", "a", isCopy = false)
        assertEquals(listOf(5, 7), bookmarks("a"))
        assertNull(dao.get("b"))
        assertEquals(listOf("2"), listed())
    }

    @Test
    fun aCopyKnownFromBeforeStaysInTheList() = runBlocking {
        open("b", "2")
        history.mark("b", 1, true)
        open("a", "1")
        history.mark("a", 5, true)
        history.rewritten("a", "b", isCopy = true)
        assertEquals(listOf("1", "2"), listed())
        assertEquals(listOf(1, 5), bookmarks("b"))
        assertEquals(listOf(5), bookmarks("a"))
    }
}
