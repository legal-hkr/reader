package sh.hnet.reader.pages

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FindingsTest {
    private fun Findings.all() = (0 until size).map { this[it].page to this[it].start }

    @Test
    fun numbersGoFromTheReadersPageRoundTheDocument() {
        val findings = Findings(4, page = 2)
        findings.put(2, intArrayOf(5, 9))
        findings.put(3, intArrayOf())
        findings.put(0, intArrayOf(1))
        assertEquals(listOf(2 to 5, 2 to 9, 0 to 1), findings.all())
        findings.put(1, intArrayOf(7, 8))
        assertEquals(listOf(2 to 5, 2 to 9, 0 to 1, 1 to 7, 1 to 8), findings.all())
    }

    @Test
    fun fromASelectedPlaceWhatIsBeforeItComesLast() {
        val findings = Findings(2, page = 1, start = 6)
        findings.put(1, intArrayOf(2, 6, 9))
        assertEquals(listOf(1 to 6, 1 to 9), findings.all())
        findings.put(0, intArrayOf(3))
        assertEquals(listOf(1 to 6, 1 to 9, 0 to 3, 1 to 2), findings.all())
    }

    @Test
    fun aPageIsCountedOnceAllBeforeItAre() {
        val findings = Findings(3)
        findings.put(2, intArrayOf(1))
        assertEquals(0, findings.size)
        assertArrayEquals(intArrayOf(1), findings.on(2))
        assertNull(findings.on(0))
        assertArrayEquals(intArrayOf(0, 1), findings.missing())
        findings.put(0, intArrayOf(4))
        assertEquals(listOf(0 to 4), findings.all())
        findings.put(1, intArrayOf())
        assertEquals(listOf(0 to 4, 2 to 1), findings.all())
    }

    @Test
    fun aDocumentOfOnePage() {
        val findings = Findings(1, start = 5)
        findings.put(0, intArrayOf(1, 5))
        assertEquals(listOf(0 to 5, 0 to 1), findings.all())
    }

    @Test
    fun theSameFromAnotherPlace() {
        val findings = Findings(3)
        findings.put(0, intArrayOf(4))
        findings.put(1, intArrayOf(5))
        val next = findings.from(1, 0)
        assertEquals(listOf(1 to 5), next.all())
        assertArrayEquals(intArrayOf(2), next.missing())
    }

    @Test
    fun aNarrowerOneSkipsPagesWithoutAMatch() {
        val findings = Findings(4)
        findings.put(0, intArrayOf())
        findings.put(1, intArrayOf(5))
        findings.put(2, intArrayOf())
        assertArrayEquals(intArrayOf(3, 1), findings.narrowed(3, 0).missing())
    }
}
