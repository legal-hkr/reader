package sh.hnet.reader.pages

/**
 * Pictures in memory, at most [limit] bytes of them, for all open documents together (LOGIKA §1.3). When there is no room, the first to go are those nobody needs now, longest unseen first, tiles before soft pages; what [needed] names is never dropped. Safe to use from several threads.
 */
class PageCache<K : Any, V : Any>(private val limit: Long, private val isTile: (K) -> Boolean, private val needed: () -> Set<K>) {
    private class Entry<V>(val value: V, val bytes: Long)

    // Read order: the longest unseen first
    private val entries = LinkedHashMap<K, Entry<V>>(64, 0.75f, true)
    private var bytes = 0L

    @Synchronized
    operator fun get(key: K): V? = entries[key]?.value

    // containsKey doesn't count as seeing it
    @Synchronized
    operator fun contains(key: K): Boolean = entries.containsKey(key)

    @Synchronized
    fun used(): Long = bytes

    @Synchronized
    fun put(key: K, value: V, size: Long) {
        entries.remove(key)?.let { bytes -= it.bytes }
        entries[key] = Entry(value, size)
        bytes += size
        if (bytes <= limit) return
        val keep = needed() + key
        drop(keep) { isTile(it) }
        drop(keep) { true }
    }

    private fun drop(keep: Set<K>, which: (K) -> Boolean) {
        val all = entries.entries.iterator()
        while (bytes > limit && all.hasNext()) {
            val (key, entry) = all.next()
            if (key in keep || !which(key)) continue
            all.remove()
            bytes -= entry.bytes
        }
    }

    /** The keys for which [which] holds, without counting them as seen. */
    @Synchronized
    fun keys(which: (K) -> Boolean): List<K> = entries.keys.filter(which)

    @Synchronized
    fun removeAll(which: (K) -> Boolean) {
        val all = entries.entries.iterator()
        while (all.hasNext()) {
            val (key, entry) = all.next()
            if (!which(key)) continue
            all.remove()
            bytes -= entry.bytes
        }
    }
}
