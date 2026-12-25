package sh.hnet.reader.document

/**
 * An address a link leads to outside the document, as it is shown before it is opened (SPEC §6.8.2). What is shown is what is opened: a document comes from a stranger, and the words of a link may say something else.
 *
 * @param uri What is opened
 * @param before What stands before [strong], [after] what follows it
 * @param strong The part that says whose address it is: a website's host, the whole of a mail address or a phone number
 * @param encoded The host as computers write it, when [strong] has other letters than English ones: they can look like those
 */
data class LinkAddress(val kind: Kind, val uri: String, val before: String, val strong: String, val after: String, val encoded: String? = null) {
    enum class Kind { WEB, MAIL, PHONE }

    /** For the clipboard: a mail address or a number without its "mailto:" or "tel:". */
    val copied: String get() = if (kind == Kind.WEB) uri else before + strong + after

    companion object {
        private val SCHEME = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")
        private val BARE_MAIL = Regex("""^[^\s@/:?#]+@[^\s@/:?#]+\.[^\s@/:?#]+$""")

        // Longer ones are no addresses for people, and one of a megabyte would be too much for the saved state
        private const val LONGEST = 8_000
        private val SPACES = Regex("%20|%C2%A0", RegexOption.IGNORE_CASE)

        /** Null for an address of a kind the app doesn't open. */
        fun of(text: String): LinkAddress? {
            if (text.length > LONGEST) return null
            val clean = visible(text)
            val full = when {
                clean.startsWith("www.", ignoreCase = true) -> "http://$clean"
                BARE_MAIL.matches(clean) -> "mailto:$clean"
                else -> clean
            }
            val scheme = SCHEME.find(full)?.groupValues?.get(1)?.lowercase() ?: return null
            val rest = full.substring(scheme.length + 1)
            return when (scheme) {
                "http", "https" -> web(scheme, rest)
                "mailto" -> plain(Kind.MAIL, scheme, rest)
                "tel" -> plain(Kind.PHONE, scheme, rest.replace(SPACES, ""))
                else -> null
            }
        }

        private fun plain(kind: Kind, scheme: String, rest: String): LinkAddress? {
            val strong = rest.substringBefore('?')
            return if (strong.isEmpty()) null else LinkAddress(kind, "$scheme:$rest", "", strong, rest.substring(strong.length))
        }

        /** Taken apart as browsers do it: the slashes may lean either way and be any in number, and all up to the last @ is a user's name, whatever it looks like. */
        private fun web(scheme: String, rest: String): LinkAddress? {
            val slashes = rest.takeWhile { it == '/' || it == '\\' }
            val address = rest.substring(slashes.length)
            val authority = address.takeWhile { it !in "/\\?#" }
            val after = address.substring(authority.length)
            val user = authority.substring(0, authority.lastIndexOf('@') + 1)
            val port = authority.substring(user.length).let { host -> host.substring(host.length - (PORT.find(host)?.value?.length ?: 0)) }
            val host = authority.substring(user.length, authority.length - port.length)
            if (host.isEmpty()) return null
            val name = HostName.of(host) ?: return null
            val encoded = name.encoded
            // Full-width letters become plain ones here, "＠" and "／" too: a browser would take such a host apart anew, and go somewhere else than is shown
            if (!IP_6.matches(encoded) && encoded.any { it !in '!'..'~' || it in NOT_IN_HOST }) return null
            // The host goes on as it was understood here, so that the browser has nothing of its own to make of it
            return LinkAddress(Kind.WEB, "$scheme://$user$encoded$port$after", "$scheme://$user", name.readable, port + after, encoded.takeIf { !it.equals(name.readable, ignoreCase = true) })
        }

        private const val NOT_IN_HOST = "/\\?#@:%[]<>^|"
        private val IP_6 = Regex("""^\[[0-9A-Fa-f:.]+]$""")
        private val PORT = Regex(""":\d*$""")

        /** Without what a browser leaves out itself (line ends, tabs, spaces around); spaces and characters that can't be seen, or that turn the order of the others, are written as codes. */
        private fun visible(text: String): String = buildString {
            val trimmed = text.filter { it != '\n' && it != '\r' && it != '\t' }.trim()
            var at = 0
            while (at < trimmed.length) {
                val code = trimmed.codePointAt(at)
                val hidden = when (Character.getType(code).toByte()) {
                    Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED, Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
                    else -> false
                }
                if (hidden) String(Character.toChars(code)).toByteArray().forEach { append("%%%02X".format(it)) } else appendCodePoint(code)
                at += Character.charCount(code)
            }
        }
    }
}
