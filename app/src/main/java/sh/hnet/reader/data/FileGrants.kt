package sh.hnet.reader.data

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

/** The files the system lets the app open again after a restart. */
interface FileGrants {
    /** Asks to keep the access to [address], for writing too where that is given; false when it is only lent, until the document is closed. */
    fun keep(address: String): Boolean

    fun kept(): List<String>

    fun release(address: String)
}

class SystemFileGrants(context: Context) : FileGrants {
    private val resolver = context.contentResolver

    // Annotations are written into the file itself (LOGIKA §5i); many files are given only to be read
    override fun keep(address: String): Boolean = take(address, READ_AND_WRITE) || take(address, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun take(address: String, access: Int): Boolean = try {
        resolver.takePersistableUriPermission(address.toUri(), access)
        true
    } catch (_: SecurityException) {
        false
    }

    override fun kept(): List<String> = resolver.persistedUriPermissions.map { it.uri.toString() }

    override fun release(address: String) = try {
        resolver.releasePersistableUriPermission(address.toUri(), READ_AND_WRITE)
    } catch (_: SecurityException) {
        // Taken back by the system meanwhile
    }

    private companion object {
        const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
