package com.yorahm.core.state

import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals

class AlertsTest {
    private fun views(stream: StreamState, vararg lines: String): List<Map<String, Session>> =
        lines.runningFold(stream) { s, l -> s.feed(l) }.map { mergeSessions(listOf(it)) }

    private fun liveAlerts(views: List<Map<String, Session>>) = views.zipWithNext { a, b -> alertsBetween(a, b) }.flatten()

    @Test
    fun `done after working alerts once, the turn bump right after does not`() {
        val start = StreamState("desk").feed(Lines.snapshot(9077, Lines.terminal("t11", "working", turn = 22)))
        val alerts = liveAlerts(views(start, Lines.status(9078, "t11", "done"), Lines.turn(9079, "t11", 23)))
        assertEquals(listOf(Alert("desk/t11", DisplayState.DONE, 22)), alerts)
    }

    @Test
    fun `blocked alerts`() {
        val start = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("t5", "working")))
        assertEquals(listOf(DisplayState.BLOCKED), liveAlerts(views(start, Lines.status(2, "t5", "blocked"))).map { it.state })
    }

    @Test
    fun `working and progress messages never alert`() {
        val start = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("t5", "done")))
        val alerts = liveAlerts(views(start, Lines.status(2, "t5", "working"), Lines.status(3, "t5", "working", msg = "reading")))
        assertEquals(emptyList(), alerts)
    }

    @Test
    fun `one blocked session seen through two streams rings once`() {
        val desk = StreamState("desk").feed(Lines.snapshot(10, Lines.terminal("server/t1f", "working")))
        val server = StreamState("server").feed(Lines.snapshot(20, Lines.terminal("t1f", "working")))
        val before = mergeSessions(listOf(desk, server))
        val after = mergeSessions(listOf(desk.feed(Lines.status(11, "server/t1f", "blocked")), server.feed(Lines.status(21, "t1f", "blocked"))))
        assertEquals(listOf(Alert("server/t1f", DisplayState.BLOCKED, 1)), alertsBetween(before, after))
    }

    @Test
    fun `reconnect snapshot reports what changed during the drop (D54)`() {
        val before = mergeSessions(listOf(StreamState("nas").feed(Lines.snapshot(1,
            Lines.terminal("t8", "working", turn = 5), Lines.terminal("t9", "done", turn = 99), Lines.terminal("t10", "done", turn = 10)))))
        val after = mergeSessions(listOf(StreamState("nas").feed(Lines.snapshot(40,
            Lines.terminal("t8", "blocked", turn = 5), Lines.terminal("t9", "done", turn = 100), Lines.terminal("t10", "done", turn = 10)))))

        assertEquals(
            listOf(Alert("nas/t8", DisplayState.BLOCKED, 5), Alert("nas/t9", DisplayState.DONE, 100)),
            alertsBetween(before, after, acrossDrop = true).sortedBy { it.address },
        )
    }

    @Test
    fun `first sight of a session never alerts`() {
        val after = mergeSessions(listOf(StreamState("nas").feed(Lines.snapshot(1, Lines.terminal("t8", "blocked"), Lines.terminal("t9", "done")))))
        assertEquals(emptyList(), alertsBetween(emptyMap(), after, acrossDrop = true))
    }

    @Test
    fun `background stream - the turn event alone says done and rings once`() {
        // Server-side filter (D53) drops status done; only status working and the turn event come through.
        val start = StreamState("server", filtered = true).feed(Lines.snapshot(1, Lines.terminal("desk/t11", "done", turn = 30)))
        val views = views(start, Lines.status(5, "desk/t11", "working"), Lines.turn(9, "desk/t11", 31))
        assertEquals(listOf(Alert("desk/t11", DisplayState.DONE, 31)), liveAlerts(views))
    }

    @Test
    fun `foreground - status done then the turn bump still rings only once`() {
        val start = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("t5", "working", turn = 3)))
        val views = views(start, Lines.status(2, "t5", "done"), Lines.turn(3, "t5", 4))
        assertEquals(1, liveAlerts(views).size)
    }
}
