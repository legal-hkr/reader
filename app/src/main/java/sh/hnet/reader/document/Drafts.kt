package sh.hnet.reader.document

import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import sh.hnet.reader.annotations.Edits

/** Annotations not saved yet. [toCopy]: they are to go into a copy, not into the original. */
@Serializable
data class Draft(val edits: Edits, val toCopy: Boolean = false)

/**
 * The annotations that aren't saved yet, for the case that the process ends (LOGIKA §5i, A9): one file in [directory] for each document, named by its fingerprint. The same document may be open on two screens; its draft belongs to the one that has begun it.
 */
class Drafts(private val directory: File) {
    /** The screen a draft belongs to; [hasGone]: it left the draft for the next one that opens the document. */
    private class Holder(val owner: Any, val hasGone: Boolean = false)

    private val turn = Mutex()
    private val holders = HashMap<String, Holder>()

    private fun read(fingerprint: String): Draft? = try {
        Json.decodeFromString(Draft.serializer(), File(directory, fingerprint).readText()).takeIf { !it.edits.isEmpty }
    } catch (_: Exception) {
        null
    }

    private fun delete(fingerprint: String) {
        File(directory, fingerprint).delete()
        File(directory, fingerprint + NEXT).delete()
    }

    private suspend fun <T> alone(block: () -> T): T = withContext(NonCancellable + Dispatchers.IO) { turn.withLock { block() } }

    /** At every start of the app: those nobody has come back to since [old]. Under the other name one was only being written, and belongs to nobody. */
    fun clean(old: Long) {
        directory.listFiles()?.forEach { if (it.lastModified() < old || it.name.endsWith(NEXT)) it.delete() }
    }

    suspend fun has(fingerprint: String): Boolean = alone { read(fingerprint) != null }

    /** What was kept of a document that is being opened; null also when another screen than [owner] has it. */
    suspend fun open(fingerprint: String, owner: Any): Draft? = alone {
        val draft = read(fingerprint)
        val holder = holders[fingerprint]
        if (draft == null || holder != null && !holder.hasGone && holder.owner !== owner) return@alone null
        holders[fingerprint] = Holder(owner)
        // The time it is kept for begins anew
        draft.also { File(directory, fingerprint).setLastModified(System.currentTimeMillis()) }
    }

    /** Keeps the annotations of now; none: there is nothing to keep any more. */
    suspend fun keep(fingerprint: String, draft: Draft, owner: Any) {
        if (draft.edits.isEmpty) return forget(fingerprint, owner)
        alone {
            val holder = holders[fingerprint]
            if (holder?.owner !== owner) {
                // One that is another screen's, or waits for its document to be opened again, isn't written over
                if (holder != null && !holder.hasGone || read(fingerprint) != null) return@alone
                holders[fingerprint] = Holder(owner)
            }
            val next = File(directory, fingerprint + NEXT)
            try {
                directory.mkdirs()
                next.writeText(Json.encodeToString(Draft.serializer(), draft))
                if (!next.renameTo(File(directory, fingerprint))) next.delete()
            } catch (_: IOException) {
                // No room: they are still in memory
                next.delete()
            }
        }
    }

    /** Saved or thrown away. Only the screen that has the draft, or had it last, can say that. */
    suspend fun forget(fingerprint: String, owner: Any): Unit = alone {
        if (holders[fingerprint]?.owner !== owner) return@alone
        holders -= fingerprint
        delete(fingerprint)
    }

    /** The screen has gone, or shows another document. What it hasn't saved stays for the next one. */
    suspend fun release(fingerprint: String, owner: Any): Unit = alone { if (holders[fingerprint]?.owner === owner) holders[fingerprint] = Holder(owner, hasGone = true) }

    /** A document made with this draft at [time] has come to where it was to be saved. Unless the draft has grown since, or is being worked on, nothing in it is left to save. */
    suspend fun dropUnlessNewer(fingerprint: String, time: Long): Unit = alone {
        if (holders[fingerprint]?.hasGone == false || File(directory, fingerprint).lastModified() > time) return@alone
        holders -= fingerprint
        delete(fingerprint)
    }

    private companion object {
        /** The end of a draft's name while it is written. */
        const val NEXT = ".new"
    }
}
