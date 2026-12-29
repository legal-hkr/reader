package sh.hnet.reader.document

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import sh.hnet.reader.annotations.Edits
import sh.hnet.reader.annotations.writeAnnotated
import sh.hnet.reader.structure.PdfEditor
import sh.hnet.reader.structure.PdfFormatException
import sh.hnet.reader.structure.PdfStructure

/** The original couldn't be written to, and is as it was. */
class OriginalUnchangedException(cause: Exception) : IOException(cause)

/** The original was written only in part: the new document stays with the app until it is saved somewhere. */
class OriginalIncompleteException(cause: Exception) : IOException(cause)

/** Annotations not saved yet. [toCopy]: they are to go into a copy, not into the original. */
@Serializable
data class Draft(val edits: Edits, val toCopy: Boolean = false)

/**
 * Saves annotated documents (LOGIKA §5i, A5, A6, A9). All in the app's own storage, and only until the work is done: these files may hold what the user has removed.
 *
 * While the original is written over it is always a beginning of the new document. So whatever ends the work, even the end of the process, it can be gone on with from there: [recover].
 */
class AnnotationFiles(private val context: Context, private val files: FileAccess, private val texts: TextSetter) {
    private val saving = File(context.noBackupFilesDir, "saving")
    private val drafts = File(context.noBackupFilesDir, "drafts")
    private val drafting = Mutex()

    /** One document is written, or gone on with, by one at a time: it may be open on two screens. */
    private val writing = ConcurrentHashMap<String, Mutex>()

    private fun turnOf(uri: Uri) = writing.computeIfAbsent(uri.toString()) { Mutex() }

    /** The names of the new documents being written now: they aren't left over from anything. */
    private val underWay = ConcurrentHashMap.newKeySet<String>()

    /** A new document, whole and checked. [keeps]: so many bytes at its beginning are those of the document it was made from. */
    class NewDocument internal constructor(internal val path: File, val file: DocumentFile, internal val keeps: Long)

    /** What was being done when the process ended: which address was written over, the fingerprint of the document before, and the address that one was opened at. */
    @Serializable
    private data class Journal(val address: String, val from: String, val opened: String = address)

    private val File.journal: File get() = File(parentFile, "$name.json")

    /** At every start of the app: new documents nobody has begun to write anywhere, and whatever nobody has come back to for long. */
    fun clean() {
        val old = System.currentTimeMillis() - KEPT_FOR_MILLIS
        saving.listFiles()?.forEach { if (it.name.endsWith(".json") && it.lastModified() < old) it.delete() }
        saving.listFiles()?.forEach { if (!it.name.endsWith(".json") && !it.journal.exists()) it.delete() }
        drafts.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
    }

    /** Whether the document at [uri] can be written over; nothing is written. */
    suspend fun isWritable(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { true } ?: false
        } catch (_: Exception) {
            // Other apps' providers fail in every way there is
            false
        }
    }

    /** Makes the whole new document and opens it, as the system will: only then the original is touched. The caller closes its file, and ends with [replace] or [done]. */
    suspend fun make(file: DocumentFile, password: String?, pageCount: Int, edits: Edits): NewDocument = withContext(Dispatchers.IO) {
        if (!saving.isDirectory && !saving.mkdirs()) throw IOException("No place for the new document")
        val path = File(saving, UUID.randomUUID().toString())
        var made: DocumentFile? = null
        try {
            val keeps = FileOutputStream(path).use { out ->
                val opened = ArrayList<DocumentFile>()
                try {
                    writeAnnotated(file, password, edits, out, texts::draw) { open(path).also { opened += it } }.also { out.fd.sync() }
                } finally {
                    opened.forEach { it.close() }
                }
            }
            made = open(path)
            if (openPdf(made, password).use { it.pageCount } != pageCount) throw PdfFormatException("Not all pages were written")
            NewDocument(path, made, keeps)
        } catch (e: Throwable) {
            made?.close()
            path.delete()
            throw e
        }
    }

    private fun open(path: File) = DocumentFile(ParcelFileDescriptor.open(path, ParcelFileDescriptor.MODE_READ_ONLY))

    /** Writes [new] over the document at [uri], which has to be [old] still. Not given up half way. Throws an [OriginalUnchangedException] or an [OriginalIncompleteException]. */
    suspend fun replace(uri: Uri, old: DocumentFile, from: String, new: NewDocument): Unit = put(new, uri, null) {
        files.open(uri, null) {}.use { if (files.fingerprint(it) != from) throw IOException("The file has changed since it was opened") }
        write(uri, Journal(uri.toString(), from), new, new.keeps, old)
    }

    /**
     * Writes [new] into [target], a file the user has just named, instead of the document [old] opened at [opened]. Throws as [replace]. [earlier]: a document that was still to be saved, and has gone into this one. The user may have named a file that was there before, even the original itself by another address: then the new document stays with the app until it is written whole.
     */
    suspend fun saveCopy(target: Uri, old: DocumentFile, opened: Uri, from: String, new: NewDocument, earlier: NewDocument?): Unit = put(new, target, earlier) {
        if (files.isEmpty(target)) {
            files.copy(new.file, target) {}
            return@put files.requireWhole(target, new.file.size)
        }
        val isOld = try {
            files.open(target, null) {}.use { it.holdsTheSameAs(old) }
        } catch (_: Exception) {
            false
        }
        write(target, Journal(target.toString(), from, opened.toString()), new, if (isOld) new.keeps else 0, old.takeIf { isOld })
    }

    private suspend fun put(new: NewDocument, uri: Uri, earlier: NewDocument?, write: suspend () -> Unit): Unit = withContext(NonCancellable + Dispatchers.IO) {
        turnOf(uri).withLock {
            underWay += new.path.name
            try {
                write()
                earlier?.let(::done)
                done(new)
            } catch (e: OriginalIncompleteException) {
                earlier?.let(::done)
                throw e
            } catch (e: Exception) {
                done(new)
                throw e as? OriginalUnchangedException ?: OriginalUnchangedException(e)
            } finally {
                underWay -= new.path.name
            }
        }
    }

    /** Under a name of its own first: a journal is there whole or not at all. */
    private fun note(new: NewDocument, journal: Journal) {
        val next = File(saving, "${new.path.name}.json.new")
        FileOutputStream(next).use {
            it.write(Json.encodeToString(Journal.serializer(), journal).toByteArray())
            it.fd.sync()
        }
        if (!next.renameTo(new.path.journal)) throw IOException("The journal couldn't be written")
    }

    /** Writes what follows after the first [keeps] bytes, which are there already. [journal]: null when it is there from before. [old]: what the file was, null when that is lost. Throws as [replace]; the journal stays. */
    private suspend fun write(uri: Uri, journal: Journal?, new: NewDocument, keeps: Long, old: DocumentFile?) {
        var isTouched = false
        try {
            // Kept in memory: once the file is cut they are nowhere else
            val tail = old?.takeIf { keeps > 0 && it.size - keeps <= MOST_IN_MEMORY }?.part(keeps)
            if (journal != null) note(new, journal)
            val file = try {
                context.contentResolver.openFileDescriptor(uri, "rw")
            } catch (_: Exception) {
                // Some take a document only to be written
                null
            }
            val isWritten = file?.use {
                if (!it.isPlain()) return@use false
                it.requireRoom(new.file.size - keeps, it.statSize - keeps)
                if (!it.cut(keeps)) return@use false
                isTouched = true
                try {
                    it.write(new.file, keeps)
                } catch (e: Exception) {
                    if (tail == null || !it.cut(keeps)) throw e
                    try {
                        it.write(tail, 0, tail.size, keeps)
                        Os.fsync(it.fileDescriptor)
                        isTouched = false
                    } catch (_: Exception) {
                        // At least a beginning of the new document again
                        it.cut(keeps)
                    }
                    throw e
                }
                true
            }
            if (isWritten != true) {
                // A cloud drive takes the document only as a whole
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("The provider gave no file")
                isTouched = true
                output.use { out -> new.file.copyTo(0) { bytes, count -> out.write(bytes, 0, count) } }
                files.requireWhole(uri, new.file.size)
            }
        } catch (e: Exception) {
            throw if (isTouched) OriginalIncompleteException(e) else OriginalUnchangedException(e)
        }
    }

    /** Takes the name of the new document away: it is gone once its file is closed. */
    fun done(new: NewDocument) {
        // In this order: a document without its journal is cleaned away at the next start
        new.path.journal.delete()
        new.path.delete()
    }

    /** What [recover] has found: the whole [document], made from the one with the fingerprint [from]; [isUnfinished]: the file at the address still isn't whole. */
    class Recovered(val document: NewDocument, val from: String, val isUnfinished: Boolean)

    /** Goes on with a save at [uri] the process had no time to end, or that failed: when the file there is only the beginning of a new document kept here. Asked before a file is opened, as it may be written to here, and may not open any more. Null when there is nothing to go on with. */
    suspend fun recover(uri: Uri): Recovered? = withContext(NonCancellable + Dispatchers.IO) { turnOf(uri).withLock { goOn(uri) } }

    private fun read(note: File): Journal? = try {
        Json.decodeFromString(Journal.serializer(), note.readText())
    } catch (_: Exception) {
        null
    }

    private fun addressOf(note: File): String? = read(note)?.address

    private suspend fun goOn(uri: Uri): Recovered? {
        // The newest first: what it was made from is in it
        val notes = saving.listFiles().orEmpty().filter { it.name.endsWith(".json") && it.name.removeSuffix(".json") !in underWay }.sortedByDescending { it.lastModified() }
        val left = notes.toMutableList()
        for (note in notes) {
            left -= note
            // One that can't be read may be about the only whole document, so nothing is deleted
            val journal = read(note) ?: continue
            if (uri.toString() != journal.address && uri.toString() != journal.opened) continue
            val path = File(saving, note.name.removeSuffix(".json"))
            val document = try {
                NewDocument(path, open(path), 0)
            } catch (_: IOException) {
                note.delete()
                continue
            }
            val isWhole = try {
                // Opened here, as another screen may have written to it until now
                files.open(uri, null) {}.use { file ->
                    // Where it was only opened, nothing is written: the user wanted the original unchanged
                    val begins = uri.toString() == journal.address && document.file.beginsWith(file)
                    if (!begins && files.fingerprint(file) == journal.from) null
                    else if (!begins) false
                    else {
                        if (document.file.size > file.size) write(uri, null, document, file.size, null)
                        true
                    }
                }
            } catch (_: Exception) {
                false
            }
            if (isWhole == null && draft(journal.from) != null) {
                // The document as it was: nothing was written, or it was put back. The annotations come back from their draft
                done(document)
                document.file.close()
                continue
            }
            forget(journal.from)
            // Else the annotations are nowhere but here, and perhaps the whole document too: it stays until it is saved somewhere
            // The time it is kept for begins anew
            if (isWhole == true) done(document) else note.setLastModified(System.currentTimeMillis())
            for (older in left) if (addressOf(older) == uri.toString()) {
                older.delete()
                File(saving, older.name.removeSuffix(".json")).delete()
            }
            return Recovered(document, journal.from, isUnfinished = isWhole != true)
        }
        return null
    }

    // Drafts

    suspend fun draft(fingerprint: String): Draft? = withContext(Dispatchers.IO) {
        drafting.withLock {
            try {
                val kept = File(drafts, fingerprint)
                // The time it is kept for begins anew
                Json.decodeFromString(Draft.serializer(), kept.readText()).takeIf { !it.edits.isEmpty }?.also { kept.setLastModified(System.currentTimeMillis()) }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Keeps the annotations that aren't saved yet, for the case that the process ends. */
    suspend fun keep(fingerprint: String, draft: Draft): Unit = withContext(NonCancellable + Dispatchers.IO) {
        if (draft.edits.isEmpty) return@withContext forget(fingerprint)
        drafting.withLock {
            try {
                drafts.mkdirs()
                val next = File(drafts, "$fingerprint.new")
                next.writeText(Json.encodeToString(Draft.serializer(), draft))
                next.renameTo(File(drafts, fingerprint))
            } catch (_: IOException) {
                // No room: they are still in memory
            }
        }
    }

    suspend fun forget(fingerprint: String): Unit = withContext(NonCancellable + Dispatchers.IO) { drafting.withLock { File(drafts, fingerprint).delete() } }

    /** A copy of [file] for the page view, with the annotations at these places (by page) taken off its pages (LOGIKA §5i, A8). In memory, or in a file that has no name. */
    suspend fun hiding(file: DocumentFile, password: String?, hidden: Map<Int, Set<Int>>): DocumentFile = withContext(Dispatchers.IO) {
        files.workingCopy(file) { out -> PdfEditor(PdfStructure.read(file, password, searches = false) ?: throw PdfFormatException("The file is damaged")).hide(hidden, out) }
    }

    // Bytes

    private fun ParcelFileDescriptor.isPlain(): Boolean = OsConstants.S_ISREG(Os.fstat(fileDescriptor).st_mode)

    /** False when what gives the file doesn't let it be cut; it is as it was then. */
    private fun ParcelFileDescriptor.cut(size: Long): Boolean = try {
        Os.ftruncate(fileDescriptor, size)
        true
    } catch (_: ErrnoException) {
        false
    }

    /** Asked before the file is cut, which frees [freed] bytes. */
    private fun ParcelFileDescriptor.requireRoom(needed: Long, freed: Long) {
        val space = Os.fstatvfs(fileDescriptor)
        val free = space.f_bavail * space.f_frsize
        // Some providers don't know
        if (free in 1..<needed - freed) throw IOException("Only $free bytes free, ${needed - freed} needed")
    }

    private fun ParcelFileDescriptor.write(source: DocumentFile, from: Long) {
        var at = from
        source.copyTo(from) { bytes, count ->
            write(bytes, 0, count, at)
            at += count
        }
        Os.fsync(fileDescriptor)
        val size = Os.fstat(fileDescriptor).st_size
        if (size != source.size) throw IOException("The file has $size of ${source.size} bytes")
    }

    private fun ParcelFileDescriptor.write(bytes: ByteArray, from: Int, count: Int, at: Long) {
        var done = 0
        while (done < count) done += Os.pwrite(fileDescriptor, bytes, from + done, count - done, at + done)
    }

    private companion object {
        const val MOST_IN_MEMORY = 16L shl 20

        /** Annotations and documents that weren't saved, and nobody has come back to in this time. */
        const val KEPT_FOR_MILLIS = 90L * 24 * 60 * 60 * 1000
    }
}
