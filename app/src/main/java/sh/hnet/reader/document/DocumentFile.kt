package sh.hnet.reader.document

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.Arrays
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import sh.hnet.reader.structure.ByteSource

/** An open file, readable at any place in it by several at once. Work that may outlive the screen takes a [copy] of its own: closing one leaves the others. */
class DocumentFile(private val descriptor: ParcelFileDescriptor) : ByteSource, Closeable {
    override val size: Long = descriptor.statSize.coerceAtLeast(0)

    override fun read(buffer: ByteArray, at: Long): Int = read(buffer, 0, at)

    private fun read(buffer: ByteArray, from: Int, at: Long): Int = try {
        Os.pread(descriptor.fileDescriptor, buffer, from, buffer.size - from, at)
    } catch (e: ErrnoException) {
        throw e.rethrowAsIOException()
    }

    fun copy() = DocumentFile(descriptor.dup())

    /** For the system's component, which closes what it is given. */
    fun forComponent(): ParcelFileDescriptor = descriptor.dup()

    /** Which file on the phone this is; null when that can't be told. */
    fun identity(): Pair<Long, Long>? = try {
        Os.fstat(descriptor.fileDescriptor).let { it.st_dev to it.st_ino }
    } catch (_: ErrnoException) {
        null
    }

    /** Compared byte by byte: a fingerprint, made of a part of the file, isn't enough to leave out writing it. */
    fun holdsTheSameAs(other: DocumentFile): Boolean = size == other.size && beginsWith(other)

    /** Whether [other] is the beginning of this one, or all of it. */
    fun beginsWith(other: DocumentFile): Boolean {
        if (other.size > size) return false
        val mine = ByteArray(1 shl 18)
        val its = ByteArray(1 shl 18)
        var at = 0L
        while (at < other.size) {
            val count = other.readFully(its, at)
            if (count <= 0 || readFully(mine, at) < count || !Arrays.equals(mine, 0, count, its, 0, count)) return false
            at += count
        }
        return true
    }

    private fun readFully(buffer: ByteArray, at: Long): Int {
        var filled = 0
        while (filled < buffer.size) {
            val count = read(buffer, filled, at + filled)
            if (count <= 0) break
            filled += count
        }
        return filled
    }

    /** Everything from [from] on. */
    fun part(from: Long): ByteArray = ByteArray((size - from).toInt()).also { if (readFully(it, from) < it.size) throw IOException("The file ended before its end") }

    /** Gives everything from [from] on piece by piece: the bytes, and how many of them. */
    inline fun copyTo(from: Long, write: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(1 shl 18)
        var at = from
        while (at < size) {
            val count = read(buffer, at)
            if (count <= 0) throw IOException("The file ended after $at of $size bytes")
            write(buffer, count)
            at += count
        }
    }

    suspend fun writeTo(output: OutputStream, onProgress: (Float) -> Unit) {
        val buffer = ByteArray(1 shl 18)
        var done = 0L
        while (done < size) {
            currentCoroutineContext().ensureActive()
            val count = read(buffer, done)
            if (count <= 0) break
            output.write(buffer, 0, count)
            done += count
            onProgress(done.toFloat() / size)
        }
        // Made shorter by another app while it is open: a part of a document is no copy of it
        if (done < size) throw IOException("The file ended after $done of $size bytes")
    }

    override fun close() = descriptor.close()
}
