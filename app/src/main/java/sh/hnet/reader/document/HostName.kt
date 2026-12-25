package sh.hnet.reader.document

import java.net.IDN
import java.util.Locale

/**
 * A website's host in both forms: [encoded] as computers write it and [readable]. Java knows only the older rules, which turn "ß" into "ss" and a final "ς" into "σ"; browsers keep both as letters of their own, so that the host is another one.
 */
class HostName private constructor(val encoded: String, val readable: String) {
    companion object {
        /** Null for a host that can't be encoded. */
        fun of(host: String): HostName? {
            if (host.none { it in KEPT }) {
                val encoded = attempt { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) } ?: host
                return HostName(encoded, attempt { IDN.toUnicode(encoded, IDN.ALLOW_UNASSIGNED) } ?: host)
            }
            val labels = host.split(*DOTS).map { label ->
                when {
                    label.isEmpty() -> HostName("", "")
                    label.any { it in KEPT } -> kept(label) ?: return null
                    else -> of(label) ?: return null
                }
            }
            return HostName(labels.joinToString(".") { it.encoded }, labels.joinToString(".") { it.readable })
        }

        /** A part of the host with those letters: what stands between them goes by Java's rules. */
        private fun kept(label: String): HostName? {
            if (label.startsWith(PREFIX, ignoreCase = true)) return null
            val readable = StringBuilder()
            var from = 0
            for (i in 0..label.length) {
                if (i < label.length && label[i] !in KEPT) continue
                if (i > from) readable.append(attempt { IDN.toUnicode(IDN.toASCII(label.substring(from, i), IDN.ALLOW_UNASSIGNED), IDN.ALLOW_UNASSIGNED) }?.lowercase(Locale.ROOT) ?: return null)
                if (i < label.length) readable.append(if (label[i] == 'ẞ') 'ß' else label[i])
                from = i + 1
            }
            val encoded = PREFIX + punycode(readable.toString())
            return if (encoded.length > LONGEST_LABEL) null else HostName(encoded, readable.toString())
        }

        /** RFC 3492. */
        private fun punycode(text: String): String {
            val codes = text.codePoints().toArray()
            val basic = codes.filter { it < FIRST_CODE }
            val out = StringBuilder()
            basic.forEach { out.appendCodePoint(it) }
            if (basic.isNotEmpty()) out.append('-')
            var done = basic.size
            var code = FIRST_CODE
            var delta = 0
            var bias = 72
            while (done < codes.size) {
                val next = codes.filter { it >= code }.min()
                delta += (next - code) * (done + 1)
                code = next
                for (each in codes) {
                    if (each < code) delta++
                    if (each != code) continue
                    var left = delta
                    var place = BASE
                    while (true) {
                        val least = (place - bias).coerceIn(1, 26)
                        if (left < least) break
                        out.append(DIGITS[least + (left - least) % (BASE - least)])
                        left = (left - least) / (BASE - least)
                        place += BASE
                    }
                    out.append(DIGITS[left])
                    bias = adapted(if (done == basic.size) delta / 700 else delta / 2, done + 1)
                    delta = 0
                    done++
                }
                delta++
                code++
            }
            return out.toString()
        }

        private fun adapted(delta: Int, count: Int): Int {
            var left = delta + delta / count
            var steps = 0
            while (left > 455) {
                left /= BASE - 1
                steps += BASE
            }
            return steps + BASE * left / (left + 38)
        }

        private inline fun attempt(block: () -> String): String? = try {
            block()
        } catch (_: IllegalArgumentException) {
            null
        }

        private const val KEPT = "ßẞς"
        private const val PREFIX = "xn--"
        private const val LONGEST_LABEL = 63
        private const val FIRST_CODE = 128
        private const val BASE = 36
        private const val DIGITS = "abcdefghijklmnopqrstuvwxyz0123456789"

        // All that browsers take for a dot
        private val DOTS = charArrayOf('.', '。', '．', '｡')
    }
}
