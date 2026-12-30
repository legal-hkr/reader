package sh.hnet.reader.document

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the app that gives the file says about it; either may be missing. */
class FileFacts(val name: String?, val size: Long?)

/** What a quick look at a file of the history finds. */
sealed interface Glance {
    /** It can be read; [file] is the caller's to close. */
    class Here(val file: DocumentFile) : Glance

    /** Deleted, moved, on a card that was taken out, or not the app's to open any more. */
    data object Gone : Glance

    /** Nothing was learned in time, or the file would have to be fetched whole. */
    data object Unknown : Glance
}

/** Reads the files other apps hand over (SPEC §7.2), writes copies where the user wants them. Nothing of a document stays with the app from here, except a copy made for another app, for a day; what a save keeps is in [AnnotationFiles]. */
class FileAccess(private val context: Context) {
    private val directory = File(context.cacheDir, "opening")
    private val shared = File(context.cacheDir, "share")

    // As many threads as there are files looked at, but few for each app that gives them: one that doesn't answer can't hold up the files of the others
    private val glancing by lazy { Executors.newCachedThreadPool { Thread(it, "glances").apply { isDaemon = true } } }
    private val glances = ConcurrentHashMap<String, Semaphore>()

    /** At every start of the app: old copies made for other apps, and a file left when the process ended between creating it and taking its name away. */
    fun clean() {
        directory.deleteRecursively()
        deleteOldCopies()
    }

    /** Also while the app lives on: a copy may be as large as a book. */
    suspend fun dropOldCopies(): Unit = withContext(Dispatchers.IO) { deleteOldCopies() }

    /** All of them: the user clears the history. */
    suspend fun dropCopies(): Unit = withContext(Dispatchers.IO) { shared.deleteRecursively() }

    private fun deleteOldCopies() {
        // Not the new ones: the system may have started the app only for another one to read its copy
        val old = System.currentTimeMillis() - SHARED_FOR_MILLIS
        shared.listFiles()?.forEach { folder -> if ((folder.name.toLongOrNull() ?: 0) !in old..System.currentTimeMillis()) folder.deleteRecursively() }
    }

    suspend fun facts(uri: Uri): FileFacts = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)
                FileFacts(name, size?.takeIf { it > 0 })
            }
        } catch (_: Exception) {
            // Other apps' providers fail in every way there is; the file may still open
            null
        } ?: FileFacts(null, null)
    }

    /** The name of the app the file comes from; null when the system doesn't tell. */
    fun sourceOf(uri: Uri): String? = try {
        uri.authority?.let { context.packageManager.resolveContentProvider(it, PackageManager.ComponentInfoFlags.of(0)) }?.loadLabel(context.packageManager)?.toString()?.ifBlank { null }
    } catch (_: Exception) {
        null
    }

    /**
     * The file, readable at any place in it, as the system's component needs. One that comes only as a stream (some cloud drives and mail apps) is first read whole, with [onProgress] from 0 to 1 when [size] is known: into memory, or above 64 MB into a file that has no name and is gone with its descriptor.
     */
    suspend fun open(uri: Uri, size: Long?, onProgress: (Float) -> Unit): DocumentFile {
        var file: DocumentFile? = null
        try {
            withContext(Dispatchers.IO) { file = DocumentFile(read(uri, size, onProgress)) }
            return checkNotNull(file)
        } catch (e: CancellationException) {
            // Given up just as it was ready
            file?.close()
            throw e
        }
    }

    /**
     * Whether the file is there, for the history: gives up after [wait] milliseconds and never reads a file that comes only as a stream (LOGIKA §5a, H6 and H7).
     */
    suspend fun glance(uri: Uri, wait: Long = GLANCE_MILLIS): Glance {
        val signal = CancellationSignal()
        val turns = glances.computeIfAbsent(uri.authority.orEmpty()) { Semaphore(4) }
        return withTimeoutOrNull(wait) {
            turns.acquire()
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { signal.cancel() }
                // On a thread of its own: another app's answer can't be interrupted, only waited for no longer
                glancing.execute {
                    val glance = try {
                        glanceNow(uri, signal)
                    } finally {
                        turns.release()
                    }
                    continuation.resume(glance) { _, late, _ -> (late as? Glance.Here)?.file?.close() }
                }
            }
        } ?: Glance.Unknown
    }

    private fun glanceNow(uri: Uri, signal: CancellationSignal): Glance = try {
        when (val file = context.contentResolver.openFileDescriptor(uri, "r", signal)) {
            null -> Glance.Gone
            else -> if (isSeekable(file)) {
                Glance.Here(DocumentFile(file))
            } else {
                file.close()
                Glance.Unknown
            }
        }
    } catch (_: FileNotFoundException) {
        Glance.Gone
    } catch (_: SecurityException) {
        Glance.Gone
    } catch (_: IllegalArgumentException) {
        Glance.Gone
    } catch (_: Exception) {
        Glance.Unknown
    }

    suspend fun isGone(uri: Uri, wait: Long = GLANCE_MILLIS): Boolean {
        val glance = glance(uri, wait)
        (glance as? Glance.Here)?.file?.close()
        return glance is Glance.Gone
    }

    /** What tells this document from another one (LOGIKA §5): made of its size, its beginning and its end. */
    suspend fun fingerprint(file: DocumentFile): String = withContext(Dispatchers.IO) { fingerprint(file.size, file::read) }

    /** Writes the document into [target], a file the user has just named. When that fails or is given up, nothing half written stays, unless the user chose a file that was there before. */
    suspend fun copy(file: DocumentFile, target: Uri, onProgress: (Float) -> Unit): Unit = withContext(Dispatchers.IO) {
        // The picker lets the user choose the open file itself; writing would empty it before it is read
        if (holds(target, file)) return@withContext
        val new = isEmpty(target)
        try {
            val output = context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("The provider gave no file")
            output.use { file.writeTo(it, onProgress) }
            requireWhole(target, file.size, orShorter = true)
        } catch (e: Exception) {
            if (new) withContext(NonCancellable) { delete(target) }
            throw e
        }
    }

    /** Some providers don't cut the file they write over: the end of what was there would stay after the document. Those that give only a stream can't be asked. [orShorter]: a shorter one is taken for one that is still on its way. */
    suspend fun requireWhole(target: Uri, size: Long, orShorter: Boolean = false) {
        repeat(WHOLE_TRIES) {
            val written = try {
                context.contentResolver.openFileDescriptor(target, "r")?.use { it.statSize }
            } catch (_: Exception) {
                // Some give a file only to be written
                null
            }
            if (written == null || written < 0 || written == size) return
            if (orShorter && written < size) return
            // What went through a pipe may still be on its way
            delay(WHOLE_MILLIS)
        }
        throw IOException("The file doesn't have $size bytes")
    }

    /** Whether the document is already there. */
    private fun holds(target: Uri, file: DocumentFile): Boolean = try {
        context.contentResolver.openFileDescriptor(target, "r")?.let(::DocumentFile)?.use { there -> there.size > 0 && (there.identity()?.let { it == file.identity() } == true || there.holdsTheSameAs(file)) } == true
    } catch (_: Exception) {
        false
    }

    /** Takes away the empty file made for a copy that didn't come about. One that was there before has something in it, and stays. */
    suspend fun discard(target: Uri): Unit = withContext(Dispatchers.IO) { if (isEmpty(target)) delete(target) }

    private fun delete(target: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, target)
        } catch (_: Exception) {
            // Not every provider deletes; the file stays then
        }
    }

    /** False also when that can't be told. */
    fun isEmpty(target: Uri): Boolean = try {
        // A cloud drive may give a pipe, which has no size; then it is what the drive says
        val size = context.contentResolver.openFileDescriptor(target, "r")?.use { it.statSize }?.takeIf { it >= 0 }
            ?: context.contentResolver.query(target, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        size == 0L
    } catch (_: Exception) {
        false
    }

    /** The document without its [password], for the system's print page, which can't ask for one. Only in memory, or above 64 MB in a file that has no name; the caller closes it. */
    fun withoutPassword(file: DocumentFile, password: String): DocumentFile {
        val target = if (file.size > MEMORY_LIMIT) namelessFile() else memoryFile()
        try {
            val pages = openPdf(file, password).use {
                it.writeWithoutPassword(target.dup())
                it.pageCount
            }
            val open = DocumentFile(target)
            if (openPdf(open).use { it.pageCount } != pages) throw IOException("Not all pages were written")
            return open
        } catch (e: Exception) {
            target.close()
            throw e
        }
    }

    /** A copy of [file] with [more] written after it, only for this screen. Where it is kept is as with [withoutPassword]. */
    suspend fun workingCopy(file: DocumentFile, more: (OutputStream) -> Unit): DocumentFile {
        val target = if (file.size > MEMORY_LIMIT) namelessFile() else memoryFile()
        try {
            // Over a borrowed descriptor: not closed here
            val out = FileOutputStream(target.fileDescriptor)
            file.writeTo(out) {}
            more(out)
            return DocumentFile(target)
        } catch (e: Exception) {
            target.close()
            throw e
        }
    }

    /** An address of the app's own for another app, when the document's own can't be passed on: a copy under [name], kept for a day. */
    suspend fun forOtherApps(file: DocumentFile, name: String, format: DocumentFormat): Uri = withContext(Dispatchers.IO) {
        deleteOldCopies()
        val folder = File(shared, System.currentTimeMillis().toString())
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No place for a temporary file")
        try {
            val copy = File(folder, copyName(name, format))
            FileOutputStream(copy).use { file.writeTo(it) {} }
            FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }

    private suspend fun read(uri: Uri, size: Long?, onProgress: (Float) -> Unit): ParcelFileDescriptor {
        // Another app decides what this address is: only a file it gives, never one of the app's own
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Not a content address")
        val asset = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: throw FileNotFoundException("The provider gave no file")
        val whole = asset.startOffset == 0L && (asset.declaredLength < 0 || asset.declaredLength == asset.parcelFileDescriptor.statSize)
        if (whole && isSeekable(asset.parcelFileDescriptor)) return asset.parcelFileDescriptor
        return asset.use { given -> given.createInputStream().use { copy(it, size, onProgress) } }
    }

    private fun isSeekable(file: ParcelFileDescriptor): Boolean = try {
        Os.lseek(file.fileDescriptor, 0, OsConstants.SEEK_SET)
        true
    } catch (_: ErrnoException) {
        false
    }

    private suspend fun copy(input: InputStream, size: Long?, onProgress: (Float) -> Unit): ParcelFileDescriptor {
        var target = if (size != null && size > MEMORY_LIMIT) namelessFile() else memoryFile()
        var inMemory = size == null || size <= MEMORY_LIMIT
        try {
            val buffer = ByteArray(1 shl 16)
            var done = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (inMemory && done + read > MEMORY_LIMIT) {
                    val file = namelessFile()
                    try {
                        Os.lseek(target.fileDescriptor, 0, OsConstants.SEEK_SET)
                        // Streams over a borrowed descriptor: not closed here, or the descriptor would go with them
                        FileInputStream(target.fileDescriptor).copyTo(FileOutputStream(file.fileDescriptor))
                    } catch (e: Exception) {
                        file.close()
                        throw e
                    }
                    target.close()
                    target = file
                    inMemory = false
                }
                writeAll(target, buffer, read)
                done += read
                if (size != null) onProgress((done.toFloat() / size).coerceAtMost(1f))
            }
            return target
        } catch (e: Exception) {
            target.close()
            throw e
        }
    }

    private fun writeAll(target: ParcelFileDescriptor, buffer: ByteArray, count: Int) {
        var written = 0
        while (written < count) written += Os.write(target.fileDescriptor, buffer, written, count - written)
    }

    private fun memoryFile(): ParcelFileDescriptor {
        val descriptor = Os.memfd_create("document", 0)
        return try {
            ParcelFileDescriptor.dup(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    private fun namelessFile(): ParcelFileDescriptor {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No place for a temporary file")
        val file = File.createTempFile("document", null, directory)
        try {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
        } finally {
            // Its content lives on as long as the descriptor does
            file.delete()
        }
    }

    private companion object {
        const val MEMORY_LIMIT = 64L shl 20
        const val WHOLE_TRIES = 10
        const val WHOLE_MILLIS = 500L

        /** What doesn't answer in this time isn't there to be shown, but may still open (SPEC §6.1.4). */
        const val GLANCE_MILLIS = 2_000L

        /** Long enough for a mail to be written and sent with it. */
        const val SHARED_FOR_MILLIS = 24 * 60 * 60 * 1000L
    }
}
