package sh.hnet.reader.pages

import androidx.compose.ui.graphics.ImageBitmap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** A piece of a page of one of the open documents. */
data class PictureKey(val document: Int, val piece: Piece)

/** A drawn piece; [born] (nanoseconds) is when it was first there to be shown, for its crossfade. */
class Picture(val image: ImageBitmap, val born: Long)

/**
 * Draws the pages of all open documents, one thing at a time (LOGIKA §1.2): the system's component has one lock for the whole process. The thread lives as long as the process and sleeps when nothing is wanted.
 *
 * @param limit Bytes of pictures kept in memory
 */
class PageEngine(limit: Long) {
    /** An open document. Both functions are called on the engine's thread. */
    interface Client {
        /** The next thing this document needs, null when it has everything or isn't on the screen. */
        fun next(): Runnable?

        /** The pictures that must stay in memory. */
        fun needed(): Set<PictureKey>
    }

    private val clients = CopyOnWriteArrayList<Client>()
    private val urgent = ConcurrentLinkedQueue<Runnable>()
    private val signal = Semaphore(0)
    private var turn = 0

    val pictures = PageCache<PictureKey, Picture>(limit, isTile = { it.piece is Piece.Tile }, needed = ::needed)

    /** How many tiles fit in memory. */
    val tileLimit = (limit / RenderPlan.TILE_BYTES).toInt()

    init {
        thread(name = "pages", isDaemon = true) {
            while (true) {
                signal.acquire()
                signal.drainPermits()
                while (true) (urgent.poll() ?: next() ?: break).run()
            }
        }
    }

    /** One piece for each document in turn: two of them can be on a split screen. */
    private fun next(): Runnable? {
        val now = clients.toList()
        for (i in now.indices) {
            val at = (turn + i) % now.size
            now[at].next()?.let {
                turn = at + 1
                return it
            }
        }
        return null
    }

    private fun needed(): Set<PictureKey> = clients.flatMapTo(HashSet()) { it.needed() }

    fun add(client: Client) {
        clients.addIfAbsent(client)
        wake()
    }

    fun remove(client: Client) {
        clients.remove(client)
    }

    /** Something a document needs may have changed. */
    fun wake() = signal.release()

    /** Runs [block] on the engine's thread, before any drawing. */
    fun post(block: () -> Unit) {
        urgent += Runnable(block)
        wake()
    }

    suspend fun <T> run(block: () -> T): T = suspendCancellableCoroutine { continuation ->
        post {
            val result = runCatching(block)
            result.fold(onSuccess = { continuation.resume(it) }, onFailure = { continuation.resumeWithException(it) })
        }
    }

    /** The app has left the screen, or there is no memory: only the soft pages that were on it stay (LOGIKA §1.3). */
    fun trim() {
        val keep = needed()
        pictures.removeAll { it.piece is Piece.Tile || it !in keep }
    }
}
