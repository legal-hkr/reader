package sh.hnet.reader.structure

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** A PDF's texts for people (a title, an author) and its dates. */
object PdfTexts {
    /** Null when nothing is left to show. */
    fun text(bytes: ByteArray): String? = tidy(decoded(bytes))

    /** In one line; null when nothing is left. */
    fun tidy(text: String): String? = text.replace(CONTROL, " ").trim().ifEmpty { null }

    private fun decoded(bytes: ByteArray): String {
        val text = when {
            bytes.startsWith(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            bytes.startsWith(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.startsWith(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            else -> String(CharArray(bytes.size) { character(bytes[it].toInt() and 0xFF) })
        }
        // An escape says the language of what follows
        return text.replace(LANGUAGE, "")
    }

    /** A text as it is written, with its lines. */
    fun written(text: String) = PdfString(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.replace('\n', '\r').toByteArray(Charsets.UTF_16BE))

    /** What [written] has written, or another program in its place; nothing in it is changed but the ends of its lines. */
    fun lines(bytes: ByteArray): String = decoded(bytes).replace("\r\n", "\n").replace('\r', '\n')

    /** An address: plain ASCII by the format, but some programs write other letters as they are, in UTF-8 or in one byte each. */
    fun address(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, Charsets.ISO_8859_1)
    }

    private fun ByteArray.startsWith(vararg start: Int): Boolean = size >= start.size && start.indices.all { this[it].toInt() and 0xFF == start[it] }

    /** PDFDocEncoding: Latin 1 with other characters in its two gaps. */
    private fun character(byte: Int): Char = when (byte) {
        in 0x18..0x1F -> "˘ˇˆ˙˝˛˚˜"[byte - 0x18]
        in 0x80..0x9E -> "•†‡…—–ƒ⁄‹›−‰„“”‘’‚™ﬁﬂŁŒŠŸŽıłœšž"[byte - 0x80]
        0xA0 -> '€'
        else -> byte.toChar()
    }

    /** "D:20260303112000+01'00'", with everything after the year optional, or "2026-03-03T11:20:00+01:00", which some programs write; without a zone it is taken as [zone]'s. */
    fun date(text: String, zone: ZoneId): Instant? {
        val parts = DATE.find(text) ?: ISO_DATE.find(text) ?: return null
        fun part(index: Int, missing: Int) = parts.groupValues[index].ifEmpty { null }?.toInt() ?: missing
        return try {
            val local = LocalDateTime.of(part(1, 0), part(2, 1), part(3, 1), part(4, 0), part(5, 0), part(6, 0).coerceAtMost(59))
            when (val sign = parts.groupValues[7]) {
                "" -> local.atZone(zone).toInstant()
                "Z" -> local.toInstant(ZoneOffset.UTC)
                else -> local.toInstant(ZoneOffset.ofTotalSeconds((part(8, 0) * 60 + part(9, 0)) * 60 * if (sign == "-") -1 else 1))
            }
        } catch (_: DateTimeException) {
            null
        }
    }

    // The same groups in both: the year, month, day, hour, minute, second, the zone's sign, hours and minutes. A zone only after a time
    private val DATE = Regex("""^\s*(?:D:)?(\d{4})(?:(\d{2})(?:(\d{2})(?:(\d{2})(?:(\d{2})(\d{2})?)?(?:([Z+-])(\d{2})?'?(\d{2})?'?)?)?)?)?\s*$""")
    private val ISO_DATE = Regex("""^\s*(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?\s*(?:([Z+-])(\d{2})?:?(\d{2})?)?)?\s*$""")
    private val LANGUAGE = Regex("""\x1B[^\x1B]*\x1B""")
    private val CONTROL = Regex("""[\x00-\x1F\x7F\s]+""")
}
