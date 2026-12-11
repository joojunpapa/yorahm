package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcStreamParser
import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals

class SessionStateTest {
    @Test
    fun `hc states map to display states (D9)`() {
        val table = mapOf(
            "working" to DisplayState.WORKING, "blocked" to DisplayState.BLOCKED, "done" to DisplayState.DONE,
            "idle" to DisplayState.IDLE, "error" to DisplayState.ERROR, "unknown" to DisplayState.UNKNOWN,
            "something-new" to DisplayState.UNKNOWN,
        )
        for ((hc, shown) in table) assertEquals(shown, DisplayState.of(AgentStatus("claude-code", hc)), hc)
        assertEquals(DisplayState.NO_AGENT, DisplayState.of(null))
    }

    @Test
    fun `working with only background work left reads as background (D139)`() {
        fun shown(state: String, msg: String?) = DisplayState.of(AgentStatus("claude-code", state, msg))
        // measured: 「1 shell still running」; the plural and other kinds are assumed to read the same way
        for (msg in listOf("1 shell still running", "2 shells still running", "3 background tasks still running")) {
            assertEquals(DisplayState.BACKGROUND, shown("working", msg), msg)
        }
        for (msg in listOf(null, "", "Running sleep 60 in background without waiting", "shell still running", "1 shell still running tests", "x 1 shell still running")) {
            assertEquals(DisplayState.WORKING, shown("working", msg), msg)
        }
        assertEquals(DisplayState.DONE, shown("done", "1 shell still running"))
        assertEquals(listOf(DisplayState.DONE, DisplayState.BACKGROUND), DisplayState.entries.filter { it.answered })
    }

    @Test
    fun `a terminal name commands could not take is dropped where it comes in`() {
        val odd = "t5;reboot"
        val s = StreamState("server").feed(
            Lines.snapshot(1, Lines.terminal("t1", "done"), Lines.terminal(odd, "done")),
            Lines.status(2, odd, "working"),
            Lines.status(3, "t1", "working"),
        )
        assertEquals(setOf("server/t1"), s.sessions.keys)
        assertEquals(1, s.skippedLines)
        assertEquals(true, usableAddress("desk/t1m"))
        for (a in listOf("server/T5", "server/", "/t5", "a/b/t5", "server/t5 x")) assertEquals(false, usableAddress(a), a)
    }

    @Test
    fun `addresses read machine slash terminal (D19)`() {
        assertEquals("server/t5", canonicalAddress("server", "t5"))
        assertEquals("desk/t11", canonicalAddress("server", "desk/t11"))
        assertEquals("server", ownerOf("server/t1m"))
    }

    @Test
    fun `real desk sample builds canonical sessions`() {
        val lines = javaClass.getResource("/hc/desk-stream.jsonl")!!.readText().lines().filter { it.isNotBlank() }
        val stream = lines.fold(StreamState("desk")) { s, l -> s.apply(HcStreamParser.parse(l), nowMs = 0) }

        assertEquals(
            setOf("desk/t4", "desk/t5", "desk/t11", "nas/t8", "server/t1f", "server/t1m"),
            stream.sessions.keys,
        )
        assertEquals("server/t1f", stream.sessions.getValue("server/t1m").parent)
        assertEquals(DisplayState.NO_AGENT, stream.sessions.getValue("desk/t5").state)
        val t11 = stream.sessions.getValue("desk/t11")
        assertEquals(DisplayState.WORKING, t11.state)
        assertEquals("Reading the server record", t11.status?.msg)
        assertEquals(23, t11.turn)
        assertEquals("title of t11", t11.title)
        assertEquals("bash", t11.foreground)
        assertEquals(0, stream.skippedLines)
    }

    @Test
    fun `local parent gets the stream host`() {
        val stream = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("t1m", "done", parent = "t1f")))
        assertEquals("server/t1f", stream.sessions.getValue("server/t1m").parent)
    }

    @Test
    fun `terminal first seen through an event is added`() {
        val stream = StreamState("nas").feed(Lines.snapshot(1), Lines.status(2, "t9", "working"))
        assertEquals(DisplayState.WORKING, stream.sessions.getValue("nas/t9").state)
    }

    @Test
    fun `bad lines are counted, not applied`() {
        val stream = StreamState("nas").feed(Lines.snapshot(1), "garbage", """{"jsonrpc":"2.0","method":"bye"}""")
        assertEquals(2, stream.skippedLines)
        assertEquals(1, stream.lastSeq)
    }

    @Test
    fun `owner stream wins over a relayed copy`() {
        val desk = StreamState("desk").feed(Lines.snapshot(10, Lines.terminal("t4", "done"), Lines.terminal("server/t1f", "done")))
        val server = StreamState("server").feed(Lines.snapshot(20, Lines.terminal("t1f", "working"), Lines.terminal("desk/t4", "working")))

        val merged = mergeSessions(listOf(desk, server))
        assertEquals(setOf("desk/t4", "server/t1f"), merged.keys)
        assertEquals(DisplayState.DONE, merged.getValue("desk/t4").state)
        assertEquals(DisplayState.WORKING, merged.getValue("server/t1f").state)
    }

    @Test
    fun `relayed copy is used while the owner is not connected`() {
        val desk = StreamState("desk").feed(Lines.snapshot(10, Lines.terminal("server/t1f", "blocked")))
        assertEquals(DisplayState.BLOCKED, mergeSessions(listOf(desk)).getValue("server/t1f").state)
    }

    @Test
    fun `relay pick does not depend on stream order`() {
        val desk = StreamState("desk").feed(Lines.snapshot(10, Lines.terminal("server/t1f", "done")))
        val nas = StreamState("nas").feed(Lines.snapshot(10, Lines.terminal("server/t1f", "working")))
        assertEquals(mergeSessions(listOf(desk, nas)), mergeSessions(listOf(nas, desk)))
    }

    @Test
    fun `persona read from the program's argv (2026-12-03)`() {
        assertEquals("pm", personaOf(listOf("claude", "--model", "opus", "--agent", "pm")))
        assertEquals("validator", personaOf(listOf("claude", "--agent=validator")))
        assertEquals(null, personaOf(listOf("claude", "--agent")))
        assertEquals(null, personaOf(listOf("claude", "--model", "haiku")))
    }
}
