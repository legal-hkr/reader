package sh.hnet.reader.pages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageCacheTest {
    private var needed = emptySet<String>()
    private val cache = PageCache<String, String>(100, isTile = { it.startsWith("tile") }, needed = { needed })

    @Test
    fun theLongestUnseenTileGoesFirstAndSoftPagesLast() {
        cache.put("soft", "s", 10)
        cache.put("tile 1", "1", 40)
        cache.put("tile 2", "2", 40)
        assertEquals("1", cache["tile 1"])
        cache.put("tile 3", "3", 40)
        assertNull(cache["tile 2"])
        assertEquals("1", cache["tile 1"])
        assertEquals("s", cache["soft"])
        assertEquals(90, cache.used())
    }

    @Test
    fun whatIsNeededStaysEvenOverTheLimit() {
        needed = setOf("tile 1", "tile 2")
        cache.put("tile 1", "1", 60)
        cache.put("tile 2", "2", 60)
        cache.put("tile 3", "3", 10)
        assertTrue("tile 1" in cache && "tile 2" in cache && "tile 3" in cache)
        needed = emptySet()
        cache.put("tile 4", "4", 10)
        assertFalse("tile 1" in cache)
        assertEquals(80, cache.used())
    }

    @Test
    fun askingWhetherItIsThereDoesNotCountAsSeeingIt() {
        cache.put("tile 1", "1", 50)
        cache.put("tile 2", "2", 50)
        assertTrue("tile 1" in cache)
        cache.put("tile 3", "3", 50)
        assertFalse("tile 1" in cache)
    }

    @Test
    fun replacingAndRemovingKeepTheCountRight() {
        cache.put("tile 1", "1", 50)
        cache.put("tile 1", "1b", 30)
        assertEquals(30, cache.used())
        cache.removeAll { true }
        assertEquals(0, cache.used())
    }
}
