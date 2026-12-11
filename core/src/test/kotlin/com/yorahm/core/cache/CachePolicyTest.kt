package com.yorahm.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals

class CachePolicyTest {
    private val day = 24 * 3600_000L

    @Test
    fun `unused for longer than the age goes first, then the least recently used until it fits`() {
        val now = 30 * day
        val entries = listOf(
            CacheEntry("old", 10, now - 8 * day),
            CacheEntry("a", 40, now - 3 * day),
            CacheEntry("b", 40, now - 2 * day),
            CacheEntry("c", 40, now - 1 * day),
        )
        assertEquals(listOf("old", "a"), CachePolicy.evict(entries, capBytes = 80, maxAgeMs = 7 * day, nowMs = now))
    }

    @Test
    fun `no age limit - only the size cap, oldest first, nothing when it fits`() {
        val entries = listOf(CacheEntry("x", 300, 1), CacheEntry("y", 300, 2), CacheEntry("z", 300, 3))
        assertEquals(listOf("x"), CachePolicy.evict(entries, capBytes = 600, maxAgeMs = null, nowMs = 10))
        assertEquals(emptyList(), CachePolicy.evict(entries, capBytes = 900, maxAgeMs = null, nowMs = 10))
    }
}
