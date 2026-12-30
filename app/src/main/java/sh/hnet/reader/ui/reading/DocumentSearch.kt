package sh.hnet.reader.ui.reading

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import sh.hnet.reader.BuildConfig
import sh.hnet.reader.document.DocumentSource
import sh.hnet.reader.document.PageMatches
import sh.hnet.reader.pages.Findings
import sh.hnet.reader.pages.Match
import sh.hnet.reader.pages.PageBox
import sh.hnet.reader.pages.PageEngine
import sh.hnet.reader.text.Extract
import sh.hnet.reader.text.Found
import sh.hnet.reader.text.SearchQuery

/**
 * The search in an open document (LOGIKA §5g). Kept with the document, never stored. Everything belongs to the main thread, except [next] and what it runs, which are the engine's: a page is searched whenever nothing on the screen or next to it is still to be drawn.
 */
@Stable
class DocumentSearch(private val document: DocumentState, private val opened: () -> DocumentSource, private val engine: PageEngine, private val scope: CoroutineScope, private val pageCount: Int) {
    /** The document's source of now: another one once annotations were saved. */
    private val source: DocumentSource get() = opened()

    /** False on a phone whose component doesn't give text. */
    val isPossible: Boolean get() = source.givesText

    var isOpen by mutableStateOf(false)
        private set

    val input = TextFieldState()

    /** The field was opened to be typed in; false once it has the keyboard. */
    var wantsKeyboard = false

    /** What is searched for; null while too little is typed. */
    var query by mutableStateOf<SearchQuery?>(null)
        private set

    private var findings = Findings(pageCount)

    /** How many matches are found so far. */
    var count by mutableIntStateOf(0)
        private set

    /** How many of them stand before the place the search began at. */
    var before by mutableIntStateOf(0)
        private set

    /** The number of the match the reader is at, counted from where the search began; null while there is none. */
    private var current by mutableStateOf<Int?>(null)

    /** Where the match the reader is at stands among those found so far, from 0 and in the document's order; null while there is none. */
    val place: Int?
        get() {
            // Asked of the state too: the same count may come from another place
            val now = current
            return if (now == null || count == 0 || before > count) null else findings.placeOf(now)
        }

    /** The place is final: the pages before are searched. */
    var isPlaced by mutableStateOf(false)
        private set

    /** Whether the match before is known already: the pages before the reader's come last. */
    val canGoBack: Boolean get() = current != null && !(isRunning && current == 0)

    private var chosen by mutableStateOf<Match?>(null)

    var isRunning by mutableStateOf(false)
        private set

    /** No page has any text. */
    var isScan by mutableStateOf(false)
        private set

    /** The match to be brought to the screen, until the screen has begun to: it has the clock for it. */
    var aim by mutableStateOf<Match?>(null)
        private set

    /** The page is on its way to a match. */
    var isGoing by mutableStateOf(false)

    /** What is typed isn't searched for yet. */
    val isTyping: Boolean get() = SearchQuery.of(input.text)?.text != query?.text

    /** Nothing was found, but so many pages have no text to search: to be said once. */
    var unread by mutableStateOf<Int?>(null)
        private set

    private var saidUnread = false

    // Pages without text, as far as it is known
    private val blanks = HashSet<Int>()

    // Where the numbers begin: the reader's page, or the selected text the search came from
    private var page = 0
    private var letter = 0
    private var moves = 0

    /** The match the reader is at was only found again, not gone to. */
    private var waits = false
    private var goes = false

    /** Grows with everything the engine has told, so that marks are looked for again. */
    private var told by mutableIntStateOf(0)

    /** What is marked on the pages on the screen. While another letter is typed the old marks stay until the page is searched anew. */
    private val marks = mutableStateMapOf<Int, Marked>()

    private class Marked(val query: SearchQuery, val matches: PageMatches)

    // By pages, for the query of now
    private val answers = object : LinkedHashMap<Int, Deferred<PageMatches?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Int, Deferred<PageMatches?>>): Boolean = size > MOST_ANSWERS
    }
    private val extracts = object : LinkedHashMap<Match, Extract>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Match, Extract>): Boolean = size > MOST_EXTRACTS
    }

    private var watching: Job? = null

    /**
     * Opens the search field, with what was searched for last ready to be typed over, or with a [text] selected on a page.
     *
     * @param letter The index of its first character on [page]
     */
    fun open(text: String? = null, page: Int = document.currentPage, letter: Int = 0) {
        if (!isPossible) return
        document.closeBeside()
        this.page = page
        this.letter = letter
        moves = document.moves
        saidUnread = false
        wantsKeyboard = text == null
        if (text == null) input.edit { selectAll() } else input.setTextAndPlaceCursorAtEnd(text)
        isOpen = true
        begin(SearchQuery.of(input.text), goes = text != null)
        watching?.cancel()
        watching = scope.launch {
            launch { snapshotFlow { input.text.toString() }.collectLatest(::typed) }
            launch { snapshotFlow { told to document.viewport?.visiblePages() }.collect { (_, pages) -> if (pages != null) mark(pages) } }
        }
    }

    /** The page stays where it is, and all the matches gone to are one jump to go back from. */
    fun close() {
        if (!isOpen) return
        isOpen = false
        watching?.cancel()
        hunt = null
        isRunning = false
        aim = null
        unread = null
        marks.clear()
        answers.clear()
        document.endTries()
    }

    private suspend fun typed(text: String) {
        val next = SearchQuery.of(text)
        if (next?.text == query?.text) return
        if (next != null) delay(TYPING_MILLIS)
        // From where the reader is now, unless only the search has moved the page
        if (document.moves != moves) {
            moves = document.moves
            page = document.currentPage
            letter = 0
        }
        begin(next, goes = true)
    }

    /** @param goes Whether the page goes to the first match by itself */
    private fun begin(next: SearchQuery?, goes: Boolean) {
        val last = query
        findings = when {
            last == null || next == null -> Findings(pageCount, page, letter)
            next.text == last.text -> findings.from(page, letter)
            next.narrows(last) -> findings.narrowed(page, letter)
            else -> Findings(pageCount, page, letter)
        }
        if (next?.text != last?.text) {
            answers.clear()
            extracts.clear()
        }
        query = next
        current = null
        chosen = null
        aim = null
        this.goes = goes
        // Without a query only the first page with text is looked for: without one the document is a scan
        val now = Hunt(next, findings.missing())
        hunt = now
        settle(isOver = now.pages.isEmpty())
        engine.wake()
    }

    private fun settle(isOver: Boolean) {
        count = findings.size
        before = findings.before
        isRunning = query != null && !isOver
        if (current == null && count > 0) {
            current = 0
            chosen = findings[0]
            waits = !goes
            if (goes) aim = chosen
        }
        isPlaced = current?.let(findings::isPlaced) == true
        if (isOver && query != null && count == 0 && blanks.isNotEmpty() && !isScan && !saidUnread) {
            saidUnread = true
            unread = blanks.size
        }
        told++
    }

    /** To the next match, or by [by] of them, round the document. */
    fun step(by: Int) {
        val now = current ?: return
        val next = if (waits && by > 0) now else now + by
        // Not round the document while the rest of it isn't searched
        if (isRunning && next !in 0 until count) return
        go(next.mod(count))
    }

    /** The number of the match at a [place] of the list: the place moves on while pages before are searched, the number stays. */
    fun numberAt(place: Int): Int = findings.numberAt(place)

    fun go(number: Int) {
        waits = false
        current = number
        chosen = findings[number]
        aim = chosen
        isPlaced = findings.isPlaced(number)
    }

    /** The screen is on its way to [aim]. */
    fun aimed() {
        aim = null
    }

    fun said() {
        unread = null
    }

    /** The match at a [place] of the list, which is in the document's order. */
    operator fun get(place: Int): Match = findings[findings.numberAt(place)]

    /** Where a match is on its page; the page's beginning when that can't be told. */
    suspend fun placeOf(match: Match): PageBox {
        val matches = matchesOn(match.page).await()
        val box = matches?.at(match)?.boxes?.firstOrNull() ?: return PageBox(0.0, 0.0, 0.0, 0.0)
        return box.partOf(matches.size)
    }

    private fun PageMatches.at(match: Match): Found? = all.binarySearchBy(match.start) { it.start }.let { all.getOrNull(it) }

    /** What is found on a page, as far as it is marked. */
    fun on(page: Int): PageMatches? = marks[page]?.matches

    /** Of those the one the reader is at. */
    fun currentOn(page: Int): Found? = chosen?.takeIf { it.page == page }?.let { marks[page]?.matches?.at(it) }

    private fun mark(pages: IntRange) {
        marks.keys.filter { it !in pages.first - 1..pages.last + 1 }.forEach(marks::remove)
        val query = query ?: return marks.clear()
        for (page in pages) {
            val starts = findings.on(page) ?: continue
            if (starts.isEmpty()) marks.remove(page)
            else if (marks[page]?.query !== query) scope.launch {
                val matches = matchesOn(page).await()
                if (this@DocumentSearch.query !== query || !isOpen) return@launch
                if (matches == null) marks.remove(page) else marks[page] = Marked(query, matches)
            }
        }
    }

    /** The matches of the query of now with their places, asked for once more: of all the pages searched only their indexes are kept. */
    private fun matchesOn(page: Int): Deferred<PageMatches?> = answers.getOrPut(page) {
        val query = query
        scope.async { if (query == null) null else ask { source.find(page, query).takeIf { it.size.width > 0 && it.size.height > 0 } } }
    }

    /** A row of the list of results; null when it can't be read. */
    suspend fun extract(match: Match): Extract? {
        extracts[match]?.let { return it }
        val query = query ?: return null
        val job = currentCoroutineContext().job
        // The row may have been scrolled away before its turn comes
        val extract = ask { if (job.isActive) source.extract(match.page, match.start, query) else null } ?: return null
        if (this.query === query) extracts[match] = extract
        return extract
    }

    /** What has been read already of a row. */
    fun extractRead(match: Match): Extract? = extracts[match]

    private suspend fun <T : Any> ask(block: () -> T?): T? = try {
        engine.run(block)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A damaged page, or the document was closed in the meantime
        null
    } catch (_: OutOfMemoryError) {
        engine.post(engine::makeRoom)
        null
    }

    // On the engine's thread

    /** One way through the document. [query]: null when only text is looked for, whatever it says. */
    private class Hunt(val query: SearchQuery?, val pages: IntArray) {
        var next = 0
        val news = ArrayList<News>()
        val began = SystemClock.elapsedRealtime()
        var toldAt = began
        val isOver: Boolean get() = next >= pages.size
    }

    private class News(val page: Int, val starts: IntArray, val isBlank: Boolean)

    @Volatile
    private var hunt: Hunt? = null

    // Of each page: whether it has text, null until it was asked
    private val hasText = arrayOfNulls<Boolean>(pageCount)

    /** The next page to search, null when there is none. */
    fun next(): Runnable? = hunt?.takeIf { !it.isOver }?.let { Runnable { search(it) } }

    private fun search(hunt: Hunt) {
        val page = hunt.pages[hunt.next++]
        // A page that can't be read has nothing to find
        val starts = runCatching { if (hasText[page] == false || hunt.query == null) NOTHING else source.find(page, hunt.query).all.map { it.start }.toIntArray() }.getOrDefault(NOTHING)
        val text = if (starts.isNotEmpty()) true else hasText[page] ?: runCatching { source.hasText(page) }.getOrDefault(false)
        hasText[page] = text
        hunt.news += News(page, starts, isBlank = !text)
        if (hunt.query == null && text) hunt.next = hunt.pages.size
        val now = SystemClock.elapsedRealtime()
        // Not page by page: each time the count is composed anew
        if (!hunt.isOver && now - hunt.toldAt < TELL_MILLIS) return
        hunt.toldAt = now
        val news = hunt.news.toList()
        val isOver = hunt.isOver
        hunt.news.clear()
        if (BuildConfig.DEBUG && isOver) Log.d(DocumentState.TIMES, "${hunt.pages.size} pages searched in ${now - hunt.began} ms")
        scope.launch { take(hunt, news, isOver) }
    }

    /** What the engine has found, on the main thread again. */
    private fun take(from: Hunt, news: List<News>, isOver: Boolean) {
        for (one in news) if (one.isBlank) blanks += one.page
        isScan = blanks.size == pageCount
        if (hunt !== from) return
        if (from.query != null) for (one in news) findings.put(one.page, one.starts)
        settle(isOver)
    }

    private companion object {
        const val TYPING_MILLIS = 300L
        const val TELL_MILLIS = 60L
        const val MOST_ANSWERS = 16
        const val MOST_EXTRACTS = 300
        val NOTHING = IntArray(0)
    }
}
