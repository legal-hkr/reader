package sh.hnet.reader.document

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What the app that gives the file says about it; either may be missing. */
class FileFacts(val name: String?, val size: Long?)

/** Reads the files other apps hand over (SPEC §7.2). Nothing of a document stays on the phone. */
class FileAccess(private val context: Context) {
    private val directory = File(context.cacheDir, "opening")

    /** At every start of the app: a file left when the process ended between creating it and taking its name away. */
    fun clean() {
        directory.deleteRecursively()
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

    /**
     * The file, readable at any place in it, as the system's component needs. One that comes only as a stream (some cloud drives and mail apps) is first read whole, with [onProgress] from 0 to 1 when [size] is known: into memory, or above 64 MB into a file that has no name and is gone with its descriptor.
     */
    suspend fun open(uri: Uri, size: Long?, onProgress: (Float) -> Unit): ParcelFileDescriptor {
        var file: ParcelFileDescriptor? = null
        try {
            withContext(Dispatchers.IO) { file = read(uri, size, onProgress) }
            return checkNotNull(file)
        } catch (e: CancellationException) {
            // Given up just as it was ready
            file?.close()
            throw e
        }
    }

    /** What tells this document from another one (LOGIKA §5): made of its size, its beginning and its end. Doesn't close the file or move its position. */
    suspend fun fingerprint(file: ParcelFileDescriptor): String = withContext(Dispatchers.IO) {
        fingerprint(file.statSize) { buffer, at -> Os.pread(file.fileDescriptor, buffer, 0, buffer.size, at) }
    }

    private suspend fun read(uri: Uri, size: Long?, onProgress: (Float) -> Unit): ParcelFileDescriptor {
        // Another app decides what this address is: only a file it gives, never one of the app's own
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw FileNotFoundException("Not a content address")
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
    }
}
