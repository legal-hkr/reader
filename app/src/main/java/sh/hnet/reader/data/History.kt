package sh.hnet.reader.data

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import sh.hnet.reader.Preferences
import sh.hnet.reader.pages.Place

/** A document that has just been opened; [dark], [single] and [margins] as in [DocumentRecord]. */
class OpenedDocument(val fingerprint: String, val address: String, val name: String, val pageCount: Int, val dark: Boolean? = null, val single: Boolean? = null, val margins: String? = null)

/** What was taken out of the history, for Undo. The access to the files waits with it until [History.forget]. */
class Removed internal constructor(internal val records: List<DocumentRecord>)

/**
 * The documents opened before and the places they were left at (SPEC §4, LOGIKA §5a). One content is one entry, whatever address it is opened from. With the history off nothing is written. A database that can't be read or written never gets in the way of reading: the document then opens at its beginning. What the user asks for ([mark], [remove], [turnOff], [turnOn], [clear]) throws when it can't be done.
 */
class History(private val database: () -> DocumentDao, private val grants: FileGrants, private val isOn: suspend () -> Boolean, private val setOn: suspend (Boolean) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    constructor(context: Context, preferences: Preferences) : this(
        { Room.databaseBuilder<ReaderDatabase>(context, "reader.db").setDriver(AndroidSQLiteDriver()).build().documents() },
        SystemFileGrants(context),
        preferences::isHistoryOn,
        preferences::setHistory,
    )

    private val documents by lazy(database)

    // One change after another: an older place would be written over a newer one, and an access just taken could be given back before its entry is there
    private val changing = Mutex()
    private var prepared = false

    // What was taken out and whose Undo is still offered
    private val waiting = ArrayList<DocumentRecord>()

    /** The history, the document opened last first. */
    val entries: Flow<List<DocumentRecord>> = followed(emptyList()) { documents.listed() }

    /** The pages of a document with a bookmark, in order. */
    fun bookmarks(fingerprint: String): Flow<Set<Int>> = followed(emptySet()) { documents.bookmarks(fingerprint).map { DocumentRecord.pagesOf(it.firstOrNull().orEmpty()) } }

    /** Followed for as long as the process or the document lives: one failed read mustn't end it, it counts as [missing]. */
    private fun <T> followed(missing: T, query: () -> Flow<T>): Flow<T> = flow { emitAll(query()) }.retryWhen { _, attempt ->
        emit(missing)
        delay(RETRY_MILLIS * (attempt + 1).coerceAtMost(30))
        true
    }.distinctUntilChanged()

    /** Opens the database while a file is being read, so that the first page doesn't wait for it. The first time also gives back what an earlier process couldn't. */
    suspend fun prepare() = change {
        if (!prepared) releaseUnlisted()
        prepared = true
    }

    /** What is known of the document from before; for one that has changed since, what was known at the same address. */
    suspend fun remembered(fingerprint: String, address: String): DocumentRecord? = attempt { documents.get(fingerprint) ?: documents.at(address) }

    /** Writes down that [document] was opened. It is listed when the system lets the app open it again. */
    suspend fun opened(document: OpenedDocument, place: Place, current: Int) = change {
        if (!isOn()) return@change
        val listed = grants.keep(document.address)
        val time = now()
        val known = documents.get(document.fingerprint)
        // Another content at the same address: the file was changed, and its entry goes on with it
        val former = documents.at(document.address)?.takeIf { it.fingerprint != document.fingerprint }
        val own = (known ?: DocumentRecord.of(document.fingerprint, place, current, time)).at(place, current, time)
        // The former entry goes: its bookmarks come over, also to a version read before from elsewhere, unless that one has its own
        val record = if (own.bookmarks.isEmpty() && former != null) own.withBookmarks(former.bookmarked.filterTo(HashSet()) { it < document.pageCount }) else own
        val entry = when {
            listed -> record.copy(address = document.address, name = document.name, pageCount = document.pageCount, openedAt = time)
            // Lent this time, but the same document has an entry from before
            record.address != null -> record.copy(openedAt = time)
            else -> record
        }
        write(entry.copy(dark = document.dark, single = document.single, margins = document.margins), former)
        releaseUnlisted()
    }

    /** Writes down where a document is read; [Place.START] takes the place out, as if it had never been read (the owner). */
    suspend fun save(fingerprint: String, place: Place, current: Int) = change {
        if (!isOn()) return@change
        val time = now()
        write(documents.get(fingerprint)?.at(place, current, time) ?: DocumentRecord.of(fingerprint, place, current, time), null)
    }

    /** The app has written the document anew ([from] is what it was, [to] what it is): what is remembered goes on with it. Into a copy it goes along, and the document it was made from keeps its own. What it is now may be known from before, when the annotations were taken off again: then the bookmarks of both stay. */
    suspend fun rewritten(from: String, to: String, isCopy: Boolean) = change {
        val record = documents.get(from) ?: return@change
        if (from == to || !isOn()) return@change
        val known = documents.get(to)
        val joined = record.copy(fingerprint = to).withBookmarks(record.bookmarked + known?.bookmarked.orEmpty())
        // The copy is written down as opened after this, and takes its entry then
        if (isCopy) write(joined.copy(address = known?.address, name = known?.name, openedAt = known?.openedAt ?: 0), null) else write(joined, record)
    }

    /** Writes down whether the pages of a document are dark and shown one at a time, whatever Settings say, null where they decide again; and how they are cropped. */
    suspend fun choose(fingerprint: String, dark: Boolean?, single: Boolean?, margins: String?) = change {
        if (!isOn()) return@change
        write((documents.get(fingerprint) ?: DocumentRecord.of(fingerprint, Place.START, 0, now())).copy(dark = dark, single = single, margins = margins), null)
    }

    /** Puts a bookmark on a [page] of a document or takes it off. */
    suspend fun mark(fingerprint: String, page: Int, on: Boolean) = changing.withLock {
        if (!isOn()) return@withLock
        val record = documents.get(fingerprint) ?: DocumentRecord.of(fingerprint, Place.START, 0, now())
        write(record.withBookmarks(if (on) record.bookmarked + page else record.bookmarked - page), null)
    }

    /** A document that isn't listed is remembered for its place, its look and its bookmarks alone: at the beginning, with nothing chosen for it, nothing is left. */
    private suspend fun write(record: DocumentRecord, former: DocumentRecord?) {
        // While Undo is offered it has to know that the document was read back to its beginning
        val isNothing = record.isNothing && waiting.none { it.fingerprint == record.fingerprint }
        if (isNothing) documents.remove(record.fingerprint)
        documents.put(if (isNothing) emptyList() else listOf(record), former, MOST_LISTED, MOST)
    }

    /** Takes one document out, with its place. Each [Removed] ends with [undo] or [forget]. */
    suspend fun remove(fingerprint: String): Removed = changing.withLock {
        val record = documents.get(fingerprint) ?: return@withLock Removed(emptyList())
        documents.remove(fingerprint)
        takenOut(listOf(record))
    }

    /** Off means nothing is kept (SPEC §4.5). */
    suspend fun turnOff(): Removed = changing.withLock {
        // First, so that nothing new is written even if the rest fails
        setOn(false)
        val records = documents.all()
        documents.clear()
        takenOut(records)
    }

    suspend fun turnOn() = changing.withLock { setOn(true) }

    /** Everything, for good. */
    suspend fun clear() = changing.withLock {
        documents.clear()
        releaseUnlisted()
    }

    private fun takenOut(records: List<DocumentRecord>): Removed {
        waiting += records
        return Removed(records)
    }

    /** Puts back what was taken out; a document read again meanwhile keeps its newer place, and its bookmarks come back beside the new ones. */
    suspend fun undo(removed: Removed) = change {
        val back = removed.records.mapNotNull { record ->
            val newer = documents.get(record.fingerprint) ?: return@mapNotNull record
            val marked = newer.withBookmarks(newer.bookmarked + record.bookmarked)
            when {
                newer.address == null -> marked.copy(address = record.address, name = record.name, pageCount = record.pageCount, openedAt = record.openedAt, dark = newer.dark ?: record.dark, single = newer.single ?: record.single, margins = newer.margins ?: record.margins)
                marked != newer -> marked
                else -> null
            }
        }
        documents.put(back, null, MOST_LISTED, MOST)
        settle(removed)
    }

    /** Undo isn't offered any more: the access to the files goes too. */
    suspend fun forget(removed: Removed) = change { settle(removed) }

    private suspend fun settle(removed: Removed) {
        removed.records.forEach { waiting.remove(it) }
        removed.records.forEach { if (documents.get(it.fingerprint)?.isNothing == true) documents.remove(it.fingerprint) }
        releaseUnlisted()
    }

    private suspend fun releaseUnlisted() {
        val needed = documents.addresses().toSet() + waiting.mapNotNull { it.address }
        grants.kept().forEach { if (it !in needed) grants.release(it) }
    }

    private suspend fun <T> change(block: suspend () -> T): T? = changing.withLock { attempt { block() } }

    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val RETRY_MILLIS = 1_000L

        /** The oldest go silently (SPEC §4.4); the system allows 512 kept accesses. */
        const val MOST_LISTED = 200
        const val MOST = 1000
    }
}
