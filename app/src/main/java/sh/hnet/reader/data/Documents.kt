package sh.hnet.reader.data

import androidx.room3.AutoMigration
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow
import sh.hnet.reader.pages.Place

/**
 * What is remembered of a document (SPEC §4.2), known by its [fingerprint]: where the reader was. With an [address] it is also an entry of the history (§4.1): only a file whose access can be kept has one; of any other neither the name nor where it came from is written.
 *
 * @param current The page the reading screen named, which covered most of the screen; [page] is the one under the top bar
 * @param dark Dark pages chosen for this document alone; null when it follows Settings
 * @param single One page at a time (true) or all of them one under another (false), chosen in the same way
 * @param margins How its pages are cropped, as [sh.hnet.reader.pages.Margins] writes it; null when they are shown whole
 * @param bookmarks The pages with a bookmark: their indexes in order, with commas between them. Nothing else of them is written
 * @param usedAt When it was last read, [openedAt] when it was last opened, which orders the history
 */
@Entity(tableName = "documents")
data class DocumentRecord(
    @PrimaryKey val fingerprint: String,
    val page: Int,
    val down: Double,
    val across: Double,
    val zoom: Double,
    val usedAt: Long,
    val address: String? = null,
    val name: String? = null,
    @ColumnInfo(defaultValue = "0") val pageCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val current: Int = 0,
    @ColumnInfo(defaultValue = "0") val openedAt: Long = 0,
    val dark: Boolean? = null,
    @ColumnInfo(defaultValue = "") val bookmarks: String = "",
    val single: Boolean? = null,
    val margins: String? = null,
) {
    val place: Place get() = Place(page, down, across, zoom)

    /** The pages with a bookmark, in order. */
    val bookmarked: Set<Int> get() = pagesOf(bookmarks)

    /** Neither an entry nor a place other than the beginning, nor a look or a view of its own, nor a bookmark. */
    val isNothing: Boolean get() = address == null && place == Place.START && dark == null && single == null && margins == null && bookmarks.isEmpty()

    fun at(place: Place, current: Int, now: Long) = copy(page = place.page, down = place.down, across = place.across, zoom = place.zoom, current = current, usedAt = now)

    fun withBookmarks(pages: Set<Int>) = copy(bookmarks = pages.sorted().joinToString(","))

    companion object {
        fun pagesOf(bookmarks: String): Set<Int> = bookmarks.split(',').mapNotNullTo(LinkedHashSet()) { it.toIntOrNull() }

        fun of(fingerprint: String, place: Place, current: Int, now: Long) = DocumentRecord(fingerprint, place.page, place.down, place.across, place.zoom, now, current = current)
    }
}

@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents WHERE fingerprint = :fingerprint")
    suspend fun get(fingerprint: String): DocumentRecord?

    @Query("SELECT * FROM documents WHERE address = :address LIMIT 1")
    suspend fun at(address: String): DocumentRecord?

    @Query("SELECT * FROM documents WHERE address IS NOT NULL ORDER BY openedAt DESC")
    fun listed(): Flow<List<DocumentRecord>>

    /** Empty when nothing is known of the document. */
    @Query("SELECT bookmarks FROM documents WHERE fingerprint = :fingerprint")
    fun bookmarks(fingerprint: String): Flow<List<String>>

    @Query("SELECT address FROM documents WHERE address IS NOT NULL")
    suspend fun addresses(): List<String>

    @Query("SELECT * FROM documents")
    suspend fun all(): List<DocumentRecord>

    @Upsert
    suspend fun put(record: DocumentRecord)

    @Query("DELETE FROM documents WHERE fingerprint = :fingerprint")
    suspend fun remove(fingerprint: String)

    @Query("DELETE FROM documents")
    suspend fun clear()

    /** A document with bookmarks never goes: they were put there on purpose. */
    @Query("DELETE FROM documents WHERE bookmarks = '' AND fingerprint NOT IN (SELECT fingerprint FROM documents ORDER BY usedAt DESC LIMIT :count)")
    suspend fun keepNewest(count: Int)

    @Query("UPDATE documents SET address = NULL, name = NULL WHERE address IS NOT NULL AND fingerprint NOT IN (SELECT fingerprint FROM documents WHERE address IS NOT NULL ORDER BY openedAt DESC LIMIT :count)")
    suspend fun keepListed(count: Int)

    /** Puts [records] in, in place of [former] when there is one, and lets the oldest go. */
    @Transaction
    suspend fun put(records: List<DocumentRecord>, former: DocumentRecord?, mostListed: Int, most: Int) {
        if (former != null) remove(former.fingerprint)
        records.forEach { put(it) }
        keepListed(mostListed)
        keepNewest(most)
    }
}

/** What the app remembers of documents. Never backed up by the system. */
@Database(entities = [DocumentRecord::class], version = 6, autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6)])
abstract class ReaderDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao
}
