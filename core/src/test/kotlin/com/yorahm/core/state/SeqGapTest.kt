package com.yorahm.core.state

import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals

class SeqGapTest {
    @Test
    fun `consecutive events and repeating heartbeats are not gaps`() {
        // Shape of the real desk record: snap 9077, hb 9077, ev 9078, ev 9079, hb 9079 ×5, ev 9080.
        val stream = StreamState("desk").feed(
            Lines.snapshot(9077), Lines.heartbeat(9077), Lines.status(9078, "t11", "done"), Lines.turn(9079, "t11", 23),
            Lines.heartbeat(9079), Lines.heartbeat(9079), Lines.status(9080, "t11", "working"),
        )
        assertEquals(emptyList(), stream.gaps)
        assertEquals(9080, stream.lastSeq)
    }

    @Test
    fun `skipped event seq is a gap`() {
        val stream = StreamState("server").feed(Lines.snapshot(10), Lines.status(11, "t5", "working"), Lines.status(14, "t5", "done"))
        assertEquals(listOf(SeqGap(11, 14)), stream.gaps)
    }

    @Test
    fun `heartbeat ahead of the last event shows a silent gap`() {
        val stream = StreamState("server").feed(Lines.snapshot(10), Lines.heartbeat(12))
        assertEquals(listOf(SeqGap(10, 12)), stream.gaps)
    }

    @Test
    fun `filtered stream drops events on purpose, so no gaps (D53)`() {
        val stream = StreamState("server", filtered = true).feed(Lines.snapshot(10), Lines.status(15, "t5", "blocked"))
        assertEquals(emptyList(), stream.gaps)
        assertEquals(15, stream.lastSeq)
    }

    @Test
    fun `seq is per connection - each stream counts its own`() {
        val desk = StreamState("desk").feed(Lines.snapshot(9077), Lines.status(9078, "t11", "working"))
        val server = StreamState("server").feed(Lines.snapshot(12523), Lines.status(12524, "desk/t11", "working"))
        assertEquals(emptyList(), desk.gaps + server.gaps)
    }

    @Test
    fun `new snapshot resets the baseline`() {
        val stream = StreamState("nas").feed(Lines.snapshot(10), Lines.snapshot(50), Lines.status(51, "t8", "done"))
        assertEquals(emptyList(), stream.gaps)
    }
}
