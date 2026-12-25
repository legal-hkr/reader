package sh.hnet.reader.document

import java.security.MessageDigest

/** How much of a document's beginning and end its fingerprint reads. */
private const val SAMPLE = 64 * 1024

/**
 * SHA-256 of a document's [size], its first and its last 64 KB; of all of it when it is shorter than both.
 *
 * @param read Fills as much of the buffer as it can from a place in the file and returns how much that was, 0 at the end
 */
fun fingerprint(size: Long, read: (buffer: ByteArray, at: Long) -> Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(size.toString().toByteArray())
    fun add(from: Long, until: Long) {
        var at = from
        while (at < until) {
            val buffer = ByteArray(minOf(until - at, SAMPLE.toLong()).toInt())
            val count = read(buffer, at)
            if (count <= 0) return
            digest.update(buffer, 0, count)
            at += count
        }
    }
    if (size <= 2 * SAMPLE) {
        add(0, size)
    } else {
        add(0, SAMPLE.toLong())
        add(size - SAMPLE, size)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
