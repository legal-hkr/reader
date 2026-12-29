package sh.hnet.reader.structure

import java.util.ArrayDeque

/** Takes objects of [source], another document, with all they lead to, over into what is written to [output], where they get numbers of their own. */
internal class PdfGraft(private val source: PdfStructure, private val output: PdfOutput) {
    private val numbers = HashMap<Int, Int>()
    private val waiting = ArrayDeque<Int>()

    /** The object [number] of the source is to be [new] here. */
    fun copy(number: Int, new: Int) {
        numbers[number] = new
        waiting += number
    }

    /** A value of the source as it is to stand here; what it leads to is written by [finish]. */
    fun value(value: PdfObject): PdfObject = when (value) {
        is PdfReference -> PdfReference(numbers[value.number] ?: output.newNumber().also { copy(value.number, it) }, 0)
        is PdfArray -> PdfArray(value.items.map(::value))
        is PdfDictionary -> PdfDictionary(value.entries.mapValues { value(it.value) })
        else -> value
    }

    fun finish() {
        while (true) {
            val number = waiting.poll() ?: return
            if (numbers.size > MOST_OBJECTS) throw PdfFormatException("A look of too many objects")
            val new = numbers.getValue(number)
            when (val found = source.resolve(PdfReference(number, 0))) {
                is PdfStream -> output.addPacked(new, (value(PdfDictionary(found.dictionary.entries - "Length")) as PdfDictionary).entries, source.packedContent(found, number))
                else -> output.add(new, value(found ?: PdfNull))
            }
        }
    }

    private companion object {
        /** A long text in Chinese has a drawing for each of its signs. */
        const val MOST_OBJECTS = 20_000
    }
}
