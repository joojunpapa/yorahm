package com.yorahm.core.cache

/** One file in a cache, as the policy sees it. */
data class CacheEntry(val name: String, val bytes: Long, val lastUsedMs: Long)

/**
 * The phone's caches (D147 media, D148 conversations): what is not used for a while goes, then the least recently
 * used until the rest fits — the shape messengers and browsers use (a size cap, an age, least recently used first).
 */
object CachePolicy {
    /** Names to delete: those unused for longer than [maxAgeMs] (null = no age limit), then oldest-used until the rest is at most [capBytes]. */
    fun evict(entries: List<CacheEntry>, capBytes: Long, maxAgeMs: Long?, nowMs: Long): List<String> {
        val (old, kept) = entries.partition { maxAgeMs != null && nowMs - it.lastUsedMs > maxAgeMs }
        var total = kept.sumOf { it.bytes }
        val over = mutableListOf<String>()
        for (e in kept.sortedBy { it.lastUsedMs }) {
            if (total <= capBytes) break
            over += e.name
            total -= e.bytes
        }
        return old.map { it.name } + over
    }
}
