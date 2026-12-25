package sh.hnet.reader.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FingerprintTest {
    /** Reads as a file does: sometimes less than was asked for. */
    private fun of(content: ByteArray, most: Int = Int.MAX_VALUE): String = fingerprint(content.size.toLong()) { buffer, at ->
        val count = minOf(buffer.size, content.size - at.toInt(), most)
        content.copyInto(buffer, 0, at.toInt(), at.toInt() + count)
        count
    }

    private val long = ByteArray(300_000) { (it % 251).toByte() }

    @Test
    fun theBeginningTheEndAndTheSizeCount() {
        val original = of(long)
        assertEquals(original, of(long.copyOf()))
        assertNotEquals(original, of(long.copyOf().also { it[10] = 99 }))
        assertNotEquals(original, of(long.copyOf().also { it[299_990] = 99 }))
        assertNotEquals(original, of(long.copyOf(299_999)))
        // The middle isn't read
        assertEquals(original, of(long.copyOf().also { it[150_000] = 99 }))
    }

    @Test
    fun shortFilesAreReadWhole() {
        val short = long.copyOf(100_000)
        assertNotEquals(of(short), of(short.copyOf().also { it[50_000] = 99 }))
        assertEquals(64, of(ByteArray(0)).length)
    }

    @Test
    fun readingInSmallPiecesGivesTheSame() {
        assertEquals(of(long), of(long, most = 1000))
    }
}
