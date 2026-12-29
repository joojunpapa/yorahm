package com.yorahm.core.state

import com.yorahm.core.state.Lines.feed
import com.yorahm.core.state.Step.Companion.heard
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
    fun `a session that began during a drop alerts on a machine that was known before it, if it waits or is done`() {
        fun view(vararg terminals: String) = mergeSessions(listOf(StreamState("server").feed(Lines.snapshot(1, *terminals))))
        val before = view(Lines.terminal("t5", "working"))
        val after = view(
            Lines.terminal("t5", "working"), Lines.terminal("t6", "blocked"), Lines.terminal("t7", "done"), Lines.terminal("t8", "working"),
            Lines.terminal("t9", null), Lines.terminal("desk/t1", "blocked"),
        )
        assertEquals(listOf("server/t6", "server/t7"), alertsBetween(before, after, acrossDrop = true, known = setOf("server")).map { it.address })
        assertEquals(emptyList(), alertsBetween(before, after, acrossDrop = true)) // the first list of all
        assertEquals(emptyList(), alertsBetween(before, after, known = setOf("server"))) // live, it was told as it came
        // A question whose program has ended waits for nobody; an answer can still be read.
        val ended = after.mapValues { it.value.copy(alive = false) }
        assertEquals(listOf("server/t7"), alertsBetween(before, ended, acrossDrop = true, known = setOf("server")).map { it.address })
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

    // ── done and background are one stop (D264) ──────────────────────────────────────────────────────────────

    private val shell = "1 shell still running"
    private fun StreamState.view() = mergeSessions(listOf(this))
    private fun background(turn: Int, vararg after: String, filtered: Boolean = false) =
        StreamState("desk", filtered).feed(Lines.snapshot(1, Lines.terminal("t1", "working", turn, msg = shell)), *after)

    @Test
    fun `the work behind an answer is ended by hand - no second ring while the phone listens, and the next answer rings`() {
        val ended = arrayOf(Lines.status(2, "t1", "done"), Lines.turn(3, "t1", 23), Lines.status(4, "t1", "done"))
        assertEquals(emptyList(), liveAlerts(views(background(22), *ended)))
        // With the app closed the count is all that comes of it (D53).
        assertEquals(emptyList(), liveAlerts(views(background(22, filtered = true), Lines.turn(3, "t1", 23))))
        val next = views(background(22), *ended, Lines.status(5, "t1", "working"), Lines.status(6, "t1", "working", msg = shell), Lines.status(7, "t1", "working"), Lines.status(8, "t1", "done"))
        assertEquals(listOf(DisplayState.BACKGROUND, DisplayState.DONE), liveAlerts(next).map { it.state })
        assertEquals(listOf(DisplayState.BLOCKED), liveAlerts(views(background(22, *ended), Lines.status(5, "t1", "blocked"))).map { it.state })
    }

    @Test
    fun `what may have been another answer rings as ever - hc counts no stop for one that leaves work behind`() {
        val done = StreamState("desk").feed(Lines.snapshot(1, Lines.terminal("t1", "done", turn = 22))).view()
        assertEquals(listOf(Alert("desk/t1", DisplayState.BACKGROUND, 22)), alertsBetween(done, background(22).view(), acrossDrop = true))
        assertEquals(listOf(Alert("desk/t1", DisplayState.BACKGROUND, 22)), alertsBetween(done, background(22).view()))
        // Across a drop nobody knows by whom the work was ended: the count alone says that something was.
        val later = StreamState("desk").feed(Lines.snapshot(9, Lines.terminal("t1", "done", turn = 23))).view()
        assertEquals(listOf(Alert("desk/t1", DisplayState.DONE, 23)), alertsBetween(background(22).view(), later, acrossDrop = true))
    }

    @Test
    fun `when the machine's own link is lost, what a relay has heard meanwhile decides`() {
        val own = background(22)
        fun relayed(vararg heard: String) = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("desk/t1", "working", 22, msg = shell)), *heard)
        val answered = relayed(Lines.status(2, "desk/t1", "working"), Lines.status(3, "desk/t1", "done"), Lines.turn(4, "desk/t1", 23))
        assertEquals(listOf(Alert("desk/t1", DisplayState.DONE, 23)), alertsBetween(mergeSessions(listOf(own, answered)), answered.view()))
        val ended = relayed(Lines.status(2, "desk/t1", "done"), Lines.turn(3, "desk/t1", 23), Lines.status(4, "desk/t1", "done"))
        assertEquals(emptyList(), alertsBetween(mergeSessions(listOf(own, ended)), ended.view()))
        // What the relay has heard is no news only to somebody who knows of the answer.
        val working = StreamState("desk").feed(Lines.snapshot(1, Lines.terminal("t1", "working", 22)))
        assertEquals(listOf(Alert("desk/t1", DisplayState.DONE, 23)), alertsBetween(mergeSessions(listOf(working, ended)), ended.view()))
    }

    /** Claude Code 2.1.355 through hc 0.1.21, measured 2026-12-24: every status and every count that came of what somebody did with it. */
    @Test
    fun `a day of real stops rings once for each of them`() {
        val steps = Step.of("/hc/desk-d264-stops.txt")
        assertEquals(13, steps.sumOf { it.rings })
        var stream = StreamState("desk").feed(Lines.snapshot(100, Lines.terminal("t1", null, turn = 0)))
        assertEquals(steps, steps.heard { line -> val before = stream; stream = stream.feed(line); alertsBetween(before.view(), stream.view()).size })
        assertEquals(0, stream.skippedLines)
    }
}
