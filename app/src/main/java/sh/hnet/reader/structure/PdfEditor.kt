package sh.hnet.reader.structure

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.BitSet
import java.util.TreeMap

/**
 * Changes the annotations of a PDF (LOGIKA §5i, A1). Everything it doesn't change goes over byte for byte. It never leaves a trace of what was removed: this app's own annotations stand in one part at the end of the file, made anew each time ([append]), and to take out one of those within the file it is written anew with only what the document still uses ([rewrite]). Throws a [PdfFormatException] when the file can't be written to without a loss.
 *
 * @param structure The file without the app's own part ([PdfStructure.ownPartFrom]); for [hide] as it is
 */
class PdfEditor(private val structure: PdfStructure) {
    private val pages = PdfGuide(structure).pages

    /** How many pages have the same list of annotations, by the list's object. A page that stands twice in the document is one. */
    private val sharing: Map<Int, Int> by lazy(LazyThreadSafetyMode.NONE) {
        pages.mapNotNull { it.entry as? PdfReference }.distinctBy { it.number }.mapNotNull { ((structure.resolve(it) as? PdfDictionary)?.get("Annots") as? PdfReference)?.number }.groupingBy { it }.eachCount()
    }

    /** How an annotation looks, and the box it stands in: left, bottom, right and top in the page's own coordinates. */
    sealed class Look(box: DoubleArray) {
        val place = PdfArray(box.map(::PdfNumber))
    }

    /** Drawn by [content] within [room], which is laid over the box; the same one when they are drawn in the page's own coordinates. [source]: the document whose objects the [resources] lead to. */
    class Drawn(box: DoubleArray, val resources: PdfDictionary, val content: ByteArray, room: DoubleArray = box, val source: PdfStructure? = null) : Look(box) {
        val room = PdfArray(room.map(::PdfNumber))
    }

    /** As the object [form] of [source] draws it. */
    class Copied(box: DoubleArray, val source: PdfStructure, val form: Int) : Look(box)

    /** What becomes of an annotation of the file. */
    sealed interface Change

    /** A new annotation of a [page]: what is written about it, without its look and type. */
    class Added(val page: Int, val entries: Map<String, PdfObject>, val look: Look) : Change

    /** One that keeps its look, and stands so many points further [across] and [up]. [entries]: what else tells its place. */
    class Moved(val across: Double, val up: Double, val entries: Map<String, PdfObject>) : Change

    /** The list of a page's annotations: the object that holds it, from where to where in it, and its items as they stand in [input]. */
    private class Holder(val stored: PdfStructure.Stored, val from: Long, val until: Long, val before: String, val input: PdfInput, val items: List<PdfParser.Span>) {
        /** The object with only some of the items, and with [more] at the end. */
        fun body(more: List<Int> = emptyList(), keeps: (Int) -> Boolean = { true }): ByteArray {
            val body = ByteArrayOutputStream()
            fun copy(input: PdfInput, from: Long, until: Long) = body.write(input.bytes(from, (until - from).toInt()))
            copy(stored.input, stored.start, from)
            body.write("$before[".toByteArray())
            items.forEachIndexed { i, item ->
                if (keeps(i)) {
                    copy(input, item.start, item.end)
                    body.write(' '.code)
                }
            }
            body.write(more.joinToString(" ", postfix = "]") { "$it 0 R" }.toByteArray())
            copy(stored.input, until, stored.end)
            return body.toByteArray()
        }
    }

    private fun holder(page: Int): Holder {
        val number = (pages.getOrNull(page)?.entry as? PdfReference)?.number ?: throw PdfFormatException("Page $page is no object")
        val stored = structure.stored(number) ?: throw PdfFormatException("Page $page is missing")
        val parser = PdfParser(stored.input, stored.start)
        val entry = parser.entries().lastOrNull { it.first == "Annots" }?.second ?: return Holder(stored, parser.position, parser.position, " /Annots ", stored.input, emptyList())
        fun items(input: PdfInput, at: Long) = PdfParser(input, at).items()
        var value = PdfParser(stored.input, entry.start).value()
        if (value is PdfArray) return Holder(stored, entry.start, entry.end, "", stored.input, items(stored.input, entry.start))
        var list: PdfStructure.Stored? = null
        var steps = 0
        while (value is PdfReference && steps++ < MOST_STEPS) {
            list = structure.stored(value.number)
            value = list?.value ?: PdfNull
        }
        if (list == null || value !is PdfArray) return Holder(stored, entry.start, entry.end, "", stored.input, emptyList())
        val spans = items(list.input, list.start)
        if ((sharing[number(stored, entry)] ?: 1) <= 1) return Holder(list, list.start, list.end, "", list.input, spans)
        // Pages with one list between them: this one gets its own. A text that stands in the list itself is encrypted for that object only
        if (structure.protectedBy != null && value.items.any { it !is PdfReference }) throw PdfFormatException("Pages share annotations")
        return Holder(stored, entry.start, entry.end, "", list.input, spans)
    }

    private fun number(stored: PdfStructure.Stored, entry: PdfParser.Span): Int? = (PdfParser(stored.input, entry.start).value() as? PdfReference)?.number

    /** Writes the part with the app's own annotations, to stand right after the file. */
    fun append(added: List<Added>, out: OutputStream) {
        requireSound()
        // By the object: a page may stand in the document twice
        val holders = added.map { it.page }.distinct().associateWith(::holder)
        requireNumbers(added.size * 3L)
        val output = PdfOutput(out, structure.fileSize - structure.headerAt, structure.nextNumber, structure.hasTableStream || holders.values.any { it.stored.packed }, structure.protectedBy)
        if (!structure.endsLine) output.write("\n")
        val numbers = HashMap<Int, ArrayList<Int>>()
        for (annotation in added) {
            val look = output.newNumber()
            val number = output.newNumber()
            output.addLook(look, annotation)
            output.add(number, PdfDictionary(mapOf("Type" to PdfName("Annot"), "F" to PdfNumber(PRINTED)) + annotation.entries + looks(annotation, look)))
            numbers.getOrPut(holders.getValue(annotation.page).stored.number) { ArrayList() } += number
        }
        for (holder in holders.values.distinctBy { it.stored.number }) output.replace(holder.stored, holder.body(more = numbers.getValue(holder.stored.number)))
        output.requireNumbers()
        requireSound()
        output.finish(trailer(), previous = structure.tableAt, own = structure.fileSize - structure.headerAt)
    }

    /** Writes a part to stand right after the file that takes annotations off its pages (by page, their places in its list). Only for a working copy to be looked at (LOGIKA §5i, A8): they stay in the file. */
    fun hide(hidden: Map<Int, Set<Int>>, out: OutputStream) {
        requireSound()
        requireNumbers(0)
        val lists = byHolder(hidden)
        val output = PdfOutput(out, structure.fileSize - structure.headerAt, structure.nextNumber, structure.hasTableStream || lists.any { (holder, _) -> holder.stored.packed }, structure.protectedBy)
        if (!structure.endsLine) output.write("\n")
        for ((holder, places) in lists) output.replace(holder.stored, holder.body { it !in places })
        requireSound()
        output.finish(trailer(), previous = structure.tableAt)
    }

    /** By the object: a page may stand in the document twice, and then its annotations do too. */
    private fun byHolder(places: Map<Int, Set<Int>>): List<Pair<Holder, Set<Int>>> =
        places.map { (page, own) -> holder(page) to own }.groupBy { it.first.stored.number }.values.map { same -> same.first().first to same.flatMapTo(HashSet()) { it.second } }

    /**
     * Writes the whole file anew, with only what the document still uses.
     *
     * @param removed The annotations to leave out: by page, their places in its list
     * @param changed Those that are to look as an [Added] one, or are [Moved], by page and place; all else that is written about them stays
     */
    fun rewrite(removed: Map<Int, Set<Int>>, out: OutputStream, changed: Map<Int, Map<Int, Change>> = emptyMap()) {
        requireSound()
        requireNumbers(changed.values.sumOf { it.size.toLong() })
        val without = HashSet<Int>()
        val replaced = HashMap<Int, ByteArray>()
        for ((holder, places) in byHolder(removed)) {
            val all = withWhatHangsOn(holder, places)
            for (place in all) {
                holder.reference(place)?.let { without += it }
                // Its window goes even if the page doesn't name it
                ((structure.resolve(holder.value(place)) as? PdfDictionary)?.get("Popup") as? PdfReference)?.let { without += it.number }
            }
            replaced[holder.stored.number] = holder.body { it !in all }
        }
        val changes = LinkedHashMap<Int, Change>()
        for ((page, places) in changed) {
            val holder = holder(page)
            for ((place, change) in places) {
                val number = holder.takeIf { place in it.items.indices }?.reference(place) ?: throw PdfFormatException("Annotation $place of page $page is no object")
                if (number !in without) changes[number] = change
            }
        }
        val output = PdfOutput(out, 0, structure.nextNumber, structure.hasPacked, structure.protectedBy)
        output.write("${structure.version}\n%")
        // Tells other programs that this is no text
        output.write(ByteArray(4) { 0xE2.toByte() } + '\n'.code.toByte())
        val trailer = trailer()
        for ((number, change) in changes) {
            val stored = structure.stored(number) ?: throw PdfFormatException("Annotation $number is missing")
            replaced[number] = when (change) {
                is Added -> {
                    val form = output.newNumber()
                    output.addLook(form, change)
                    // The kind stays
                    // Of one that is a text itself nothing it said before stays either
                    stored.with(looks(change, form) + (change.entries - "Subtype"), kept = if ("Contents" in change.entries) LASTING - TEXTS else LASTING)
                }
                is Moved -> stored.with(change.entries + ("Rect" to stored.place(change)), kept = LASTING + LOOKS)
            }
        }

        val met = BitSet()
        val plain = ArrayDeque<Int>()
        // Those of one object stream together, or it would be unpacked again for each of them
        val packed = TreeMap<Int, ArrayDeque<Int>>()
        fun meet(value: PdfObject) {
            when (value) {
                is PdfReference -> if (value.number > 0 && value.number !in without && !met[value.number]) {
                    met.set(value.number)
                    val stream = structure.streamOf(value.number)
                    if (stream == 0) plain += value.number else packed.getOrPut(stream) { ArrayDeque() } += value.number
                }
                is PdfArray -> value.items.forEach(::meet)
                is PdfDictionary -> value.entries.values.forEach(::meet)
                is PdfStream -> meet(value.dictionary)
                else -> Unit
            }
        }
        fun take(number: Int) {
            val stored = structure.stored(number) ?: return
            val body = replaced[number]
            if (body == null) {
                output.copy(stored)
                meet(stored.value)
            } else {
                output.replace(stored, body)
                meet(PdfParser(PdfInput(ByteArraySource(body)), 0).value())
            }
        }
        trailer.values.forEach { meet(PdfParser(PdfInput(ByteArraySource(it)), 0).value()) }
        while (true) {
            val number = plain.poll()
            if (number != null) {
                take(number)
                continue
            }
            val (stream, waiting) = packed.firstEntry() ?: break
            while (true) take(waiting.poll() ?: break)
            packed.remove(stream)
        }
        output.requireNumbers()
        requireSound()
        output.finish(trailer)
    }

    private fun PdfOutput.addLook(number: Int, annotation: Added) = when (val look = annotation.look) {
        is Copied -> PdfGraft(look.source, this).run {
            copy(look.form, number)
            finish()
        }
        is Drawn -> {
            val graft = look.source?.let { PdfGraft(it, this) }
            addStream(number, mapOf("Type" to PdfName("XObject"), "Subtype" to PdfName("Form"), "BBox" to look.room, "Resources" to (graft?.value(look.resources) ?: look.resources)), look.content)
            graft?.finish() ?: Unit
        }
    }

    /** What an annotation says about its look, which is the object [form]. The place goes with it: programs stretch the one to the other. */
    private fun looks(annotation: Added, form: Int): Map<String, PdfObject> = mapOf("Rect" to annotation.look.place, "AP" to PdfDictionary(mapOf("N" to PdfReference(form, 0))))

    /** Where an annotation stands once it is moved. */
    private fun PdfStructure.Stored.place(by: Moved): PdfArray {
        val sides = (structure.resolve((value as? PdfDictionary)?.get("Rect")) as? PdfArray)?.items?.map { (structure.resolve(it) as? PdfNumber)?.value }
        if (sides?.size != 4) throw PdfFormatException("Annotation $number has no place")
        return PdfArray(sides.mapIndexed { i, side -> PdfNumber((side ?: throw PdfFormatException("Annotation $number has no place")) + if (i % 2 == 0) by.across else by.up) })
    }

    /** An annotation of the file with some entries in place of its own, and of the others only those [kept]; its texts go over as they are, encrypted for this very object. */
    private fun PdfStructure.Stored.with(own: Map<String, PdfObject>, kept: Set<String>): ByteArray {
        val entries = PdfParser(input, start).entries()
        val body = ByteArrayOutputStream()
        body.write("<<".toByteArray())
        for ((key, span) in entries) {
            if (key in own || key !in kept) continue
            body.write(PdfWriting.bytes(PdfName(key)))
            body.write(' '.code)
            body.write(input.bytes(span.start, (span.end - span.start).toInt()))
            body.write(' '.code)
        }
        for ((key, value) in own) {
            body.write(PdfWriting.bytes(PdfName(key)))
            body.write(' '.code)
            // In an object stream it is encrypted with all the rest
            body.write(PdfWriting.bytes(value) { text -> structure.protectedBy?.takeIf { !packed }?.encryptString(text, number, generation) ?: text })
            body.write(' '.code)
        }
        body.write(">>".toByteArray())
        return body.toByteArray()
    }

    private fun Holder.value(place: Int): PdfObject = PdfParser(input, items[place].start).value()

    private fun Holder.reference(place: Int): Int? = (value(place) as? PdfReference)?.number

    /** The annotations at [places] with their note windows and the answers to them, and to those: nobody sees them any more, but their texts would stay in the file. */
    private fun withWhatHangsOn(holder: Holder, places: Set<Int>): Set<Int> {
        val all = places.filterTo(HashSet()) { it in holder.items.indices }
        val dictionaries = holder.items.indices.map { structure.resolve(holder.value(it)) as? PdfDictionary }
        do {
            val numbers = all.mapNotNullTo(HashSet()) { holder.reference(it) }
            val windows = all.mapNotNull { (dictionaries[it]?.get("Popup") as? PdfReference)?.number }
            val more = holder.items.indices.filter { place ->
                place !in all && (holder.reference(place) in windows || listOf("IRT", "Parent").any { (dictionaries[place]?.get(it) as? PdfReference)?.number in numbers })
            }
            all += more
        } while (more.isNotEmpty())
        return all
    }

    /** What the end of the file has to say; anything else there, as a checksum, wouldn't be true any more. */
    private fun trailer(): Map<String, ByteArray> = listOf("Root", "Info", "Encrypt", "ID").mapNotNull { key -> structure.trailerEntry(key)?.let { key to it } }.toMap()

    /** Asked at the end too: only on the way the tables may turn out to be wrong. */
    private fun requireSound() {
        if (!structure.isSound) throw PdfFormatException("The file is damaged")
    }

    /** Other programs know no higher numbers, and a file may say it has more objects than it does. */
    private fun requireNumbers(more: Long) {
        // The streams of packed objects need numbers too
        if (structure.nextNumber + more * 2 + structure.nextNumber / PdfOutput.MOST_PACKED + 2 > MOST_NUMBERS) throw PdfFormatException("Too many objects")
    }

    /** The same once it is known how many objects the looks have brought with them. */
    private fun PdfOutput.requireNumbers() {
        if (next + structure.nextNumber / PdfOutput.MOST_PACKED + 2 > MOST_NUMBERS) throw PdfFormatException("Too many objects")
    }

    private companion object {
        const val MOST_STEPS = 32
        const val MOST_NUMBERS = 4_194_304

        /** What stays of an annotation that is changed. All else goes: programs keep copies of its lines under names of their own, and there what was erased would still be. */
        val LASTING = setOf("Type", "Subtype", "P", "F", "NM", "M", "CreationDate", "T", "Subj", "Contents", "RC", "DS", "Popup", "IRT", "RT", "CA", "ca", "BM", "OC", "AF", "StructParent", "Lang")

        /** What a text says, in all the ways there are. */
        val TEXTS = setOf("Contents", "RC", "DS")

        /** What tells how it looks: only one that is moved keeps that. */
        val LOOKS = setOf("AP", "AS", "C", "BS", "BE", "Border", "RD")

        /** The flag of an annotation that is on paper too. */
        const val PRINTED = 4.0
    }
}
