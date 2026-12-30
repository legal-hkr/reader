package sh.hnet.reader.document

/** The most a name may take; the file system allows 255 bytes. */
private const val MOST_BYTES = 200

/** The name of a copy made for another app, from the [name] that the document of this [format] came with. Another app gave it: it must not lead out of the folder, and it may be too long or without the extension that tells the receiver what the file is. */
fun copyName(name: String, format: DocumentFormat): String {
    val safe = name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").trim().withoutExtension(listOf(format)).trimStart('.')
    val base = StringBuilder()
    var bytes = 0
    for (character in safe.codePoints().toArray()) {
        val next = String(Character.toChars(character))
        bytes += next.toByteArray().size
        if (bytes > MOST_BYTES) break
        base.append(next)
    }
    return base.toString().trim().ifEmpty { "document" } + format.extensions.first()
}
