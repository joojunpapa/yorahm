package com.yorahm.core.state

import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals

/** What one machine says does not fill the phone's memory (D187). Each of these grew for as long as the machine went on. */
class StreamLimitsTest {
    private val most = StreamState.SESSIONS

    private fun live(n: Int) = Lines.terminal("t$n", "working")
    private fun ended(n: Int) = live(n).replace(""""state":"live"""", """"state":"finished"""")
    private fun names(ns: Iterable<Int>) = ns.map { "server/t$it" }
    private fun listed(vararg terminals: String) = StreamState("server").feed(Lines.snapshot(1, *terminals))

    @Test
    fun `a list keeps so many sessions and no more, and none that lives gives way to one that has ended`() {
        val whole = (1..most).map { if (it % 2 == 0) live(it) else ended(it) }
        assertEquals(names(1..most), listed(*whole.toTypedArray()).sessions.keys.toList(), "as many as fit stay as they are listed")
        val tooMany = listed(*((1..10).map(::ended) + (11..most + 5).map(::live)).toTypedArray()).sessions
        assertEquals(names((11..most + 5) + (1..5)).toSet(), tooMany.keys)
        val missed = listed().feed(Lines.missed(9, *(1..most + 1).map(::live).toTypedArray()))
        assertEquals(names(1..most).toSet(), missed.sessions.keys, "the list that comes in between is one like the first")
    }

    @Test
    fun `sessions that come one by one stop at the same number, until there is room again`() {
        val full = listed(*(1..most).map(::live).toTypedArray())
        val news = arrayOf(Lines.status(2, "t0", "blocked"), created(3, "t9000"), Lines.turn(4, "server/t9001", 1))
        assertEquals(full.sessions, full.feed(*news).sessions)
        assertEquals(DisplayState.BLOCKED, full.feed(Lines.status(2, "t7", "blocked")).sessions.getValue("server/t7").state, "one that is there goes on")
        val room = full.feed(event(2, "t7", "finished"), Lines.status(3, "t0", "blocked"))
        assertEquals(names(0..most).toSet() - "server/t7", room.sessions.keys, "one that has ended makes room")
        assertEquals(names(0..most).toSet() - "server/t8", full.feed(event(2, "t8", "removed"), Lines.status(3, "t0", "blocked")).sessions.keys)
    }

    @Test
    fun `of the work and the labels of one session so many are kept`() {
        val work = (1..StreamState.SUBTASKS + 50).joinToString(",") { """"b${1000 + it}":{"state":"working"}""" }
        val labels = (1..StreamState.LABELS + 50).joinToString(",") { """"l$it":"$it"""" }
        val session = listed("""{"address":"t5","state":"live","records":{$work},"labels":{$labels}}""")
        val changed = session.feed(event(2, "t5", "status", """{"status":{"state":"working"},"records":{$work}}"""))
        for (s in listOf(session, changed).map { it.sessions.getValue("server/t5") }) {
            assertEquals((1..StreamState.SUBTASKS).map { "b${1000 + it}" }, s.subtasks.map { it.id })
            assertEquals((1..StreamState.LABELS).associate { "l$it" to "$it" }, s.labels)
        }
    }

    @Test
    fun `of the gaps in its count the last ones are kept`() {
        val gaps = (1..StreamState.GAPS + 50).fold(listed()) { s, i -> s.feed(Lines.heartbeat(1L + i * 10)) }.gaps
        assertEquals((51..StreamState.GAPS + 50).map { SeqGap(1L + (it - 1) * 10, 1L + it * 10) }, gaps)
    }

    private fun event(seq: Long, terminal: String, type: String, data: String = "{}") =
        """{"jsonrpc":"2.0","method":"event","params":{"seq":$seq,"terminal":"$terminal","type":"$type","data":$data}}"""

    private fun created(seq: Long, terminal: String) = event(seq, terminal, "created", Lines.terminal(terminal, "working"))
}
