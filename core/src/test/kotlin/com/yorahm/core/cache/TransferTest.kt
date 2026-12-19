package com.yorahm.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** D237: what a file's card says while it comes in. */
class TransferTest {
    @Test
    fun `percent - known size, unknown size, past the size`() {
        assertEquals(45, Transfer.Running(45, 100).percent)
        assertEquals(0, Transfer.Running(0, 26_000_000).percent)
        assertNull(Transfer.Running(1_000, null).percent)
        assertNull(Transfer.Running(1_000, 0).percent)
        assertEquals(100, Transfer.Running(120, 100).percent)
    }

    @Test
    fun `sizes as a person reads them`() {
        assertEquals("512 B", Transfer.size(512))
        assertEquals("820 KB", Transfer.size(820 * 1024 + 300))
        assertEquals("12.4 MB", Transfer.size((12.4 * 1024 * 1024).toLong()))
        assertEquals("1.2 GB", Transfer.size((1.2 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun `progress reaches the screen on each whole percent or after a while, not on every write`() {
        val gate = ProgressGate(everyMs = 150)
        assertTrue(gate.pass(Transfer.Running(0, 1000), 0)) // the first
        assertFalse(gate.pass(Transfer.Running(5, 1000), 10)) // same percent, too soon
        assertTrue(gate.pass(Transfer.Running(10, 1000), 20)) // 1%
        assertFalse(gate.pass(Transfer.Running(15, 1000), 30))
        assertTrue(gate.pass(Transfer.Running(15, 1000), 200)) // a while
        val unknown = ProgressGate(everyMs = 150)
        assertTrue(unknown.pass(Transfer.Running(1, null), 0))
        assertFalse(unknown.pass(Transfer.Running(9_000, null), 100))
        assertTrue(unknown.pass(Transfer.Running(9_000, null), 150))
    }
}
