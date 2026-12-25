package sh.hnet.reader.data

import android.content.Context
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.room3.Upsert
import androidx.sqlite.driver.AndroidSQLiteDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import sh.hnet.reader.pages.Place

/** Where the reader was in a document (SPEC §4.2). Known by its [fingerprint] alone: neither its name nor where it came from is written here. */
@Entity(tableName = "documents")
data class DocumentRecord(
    @PrimaryKey val fingerprint: String,
    val page: Int,
    val down: Double,
    val across: Double,
    val zoom: Double,
    val usedAt: Long,
)

@Dao
interface DocumentRecordDao {
    @Query("SELECT * FROM documents WHERE fingerprint = :fingerprint")
    suspend fun get(fingerprint: String): DocumentRecord?

    @Upsert
    suspend fun put(record: DocumentRecord)

    @Query("DELETE FROM documents WHERE fingerprint NOT IN (SELECT fingerprint FROM documents ORDER BY usedAt DESC LIMIT :count)")
    suspend fun keepNewest(count: Int)

    @Transaction
    suspend fun put(record: DocumentRecord, most: Int) {
        put(record)
        keepNewest(most)
    }
}

/** What the app remembers of documents. Never backed up by the system. */
@Database(entities = [DocumentRecord::class], version = 1)
abstract class ReaderDatabase : RoomDatabase() {
    abstract fun documents(): DocumentRecordDao
}

/** The reading places of the documents opened last. A database that can't be read or written never gets in the way of reading: the document then opens at its beginning. */
class ReadingPlaces(context: Context) {
    private val documents by lazy { Room.databaseBuilder<ReaderDatabase>(context, "reader.db").setDriver(AndroidSQLiteDriver()).build().documents() }

    // One after another, or an older place could be written over a newer one
    private val writing = Mutex()

    /** Opens the database while the file is being read, so that the first page doesn't wait for it. */
    suspend fun prepare() {
        place("")
    }

    suspend fun place(fingerprint: String): Place? = attempt { documents.get(fingerprint)?.let { Place(it.page, it.down, it.across, it.zoom) } }

    suspend fun save(fingerprint: String, place: Place) {
        val record = DocumentRecord(fingerprint, place.page, place.down, place.across, place.zoom, System.currentTimeMillis())
        writing.withLock { attempt { documents.put(record, MOST) } }
    }

    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        /** The oldest go silently (SPEC §4.4). */
        const val MOST = 1000
    }
}
