package com.yorahm.core.state

import com.yorahm.core.hc.HcStreamParser
import com.yorahm.core.state.DisplayState.BACKGROUND
import com.yorahm.core.state.DisplayState.DONE
import com.yorahm.core.state.DisplayState.WORKING
import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * D139 run on desk, 2026-12-03 (Claude Code 2.1.333): a dummy session asked to run `sleep 60` in the background and
 * not wait. Its answer ended with the shell still running (hc: working, 「1 shell still running」); when the shell
 * ended Claude woke by itself and answered again (working, done, turn). Only that terminal's 8 events are kept; the
 * snapshot in front of them is added here — the run joined mid-turn, the counter at 22 as the turn event shows.
 */
class BackgroundWorkTest {
    private val lines = javaClass.getResource("/hc/desk-d139-background-shell.jsonl")!!.readText().lines().filter { it.isNotBlank() }
    private val start = StreamState("desk", filtered = true).feed(Lines.snapshot(12985, Lines.terminal("t1s", "working", turn = 22)))

    /** Line i (from 1) is received at i seconds. */
    private val states = lines.withIndex().runningFold(start) { s, (i, l) -> s.apply(HcStreamParser.parse(l), nowMs = (i + 1) * 1_000L) }
    private val views = states.map { mergeSessions(listOf(it)) }
    private val shown = views.map { it.getValue("desk/t1s").state }

    @Test
    fun `the answer's end shows as background, Claude waking as working, then done`() {
        assertEquals(listOf(WORKING, WORKING, WORKING, WORKING, BACKGROUND, WORKING, WORKING, DONE, DONE), shown)
        assertEquals("1 shell still running", views[4].getValue("desk/t1s").status?.msg)
    }

    @Test
    fun `it rings at the answer's end and again at the follow-up answer, nowhere else`() {
        val alerts = views.zipWithNext { a, b -> alertsBetween(a, b) }.flatten()
        assertEquals(listOf(Alert("desk/t1s", BACKGROUND, 22), Alert("desk/t1s", DONE, 22)), alerts)
    }

    @Test
    fun `the work clock stops at the answer's end and times Claude's wake-up as a turn of its own`() {
        val times = shown.withIndex().runningFold(WorkTime()) { w, (i, s) -> w.observe(s, nowMs = i * 1_000L, firstSight = i == 0) }.drop(1)
        val answered = times[4]
        assertEquals(false, answered.working)
        assertNull(answered.lastTurnMs) // joined mid-turn: the start was not seen
        assertEquals(4_000, answered.lastAnswerAtMs)
        val followUp = times.last()
        assertEquals(2_000, followUp.lastTurnMs) // woke at 5 s, done at 7 s
        assertEquals(7_000, followUp.lastAnswerAtMs)
    }

    @Test
    fun `the list puts it with the answered ones and dates it from the answer's end`() {
        val rows = boardRows(views[4].values)
        assertEquals(listOf(Section.TOP to "background"), rows.filter { !it.subtask }.map { it.section to it.word })
        assertEquals(4_000, answeredAtMs(views[4].getValue("desk/t1s"), null)) // the 4th line, received at 4 s
    }

    @Test
    fun `two answers in a row that both leave background work ring twice, as the background stream sees them`() {
        // The person types while the shell still runs; that answer also ends with it running. Same turn, no turn event between —
        // only the answer starting (working, no msg) separates the two, which the background filter passes (D139).
        val (started, answered) = lines[0] to lines[3]
        val again = listOf(started, answered).mapIndexed { i, l -> l.replace(Regex("\"seq\":\\d+"), "\"seq\":${13_000 + i}") }
        val seen = (listOf(started, answered) + again).runningFold(StreamState("desk", filtered = true).feed(Lines.snapshot(12985, Lines.terminal("t1s", "working", turn = 22)))) { s, l ->
            s.apply(HcStreamParser.parse(l), nowMs = 0)
        }.map { mergeSessions(listOf(it)) }
        assertEquals(listOf(WORKING, WORKING, BACKGROUND, WORKING, BACKGROUND), seen.map { it.getValue("desk/t1s").state })
        val alerts = seen.zipWithNext { a, b -> alertsBetween(a, b) }.flatten()
        assertEquals(listOf(Alert("desk/t1s", BACKGROUND, 22), Alert("desk/t1s", BACKGROUND, 22)), alerts)
    }

    @Test
    fun `across a reconnect it rings once for the answer, not again for the same one, and for the follow-up`() {
        fun snapshot(state: String, turn: Int, msg: String? = null) =
            mergeSessions(listOf(StreamState("desk").feed(Lines.snapshot(20_000, Lines.terminal("t1s", state, turn, msg = msg)))))
        val working = views[3]
        val background = snapshot("working", 22, "1 shell still running")
        assertEquals(listOf(Alert("desk/t1s", BACKGROUND, 22)), alertsBetween(working, background, acrossDrop = true))
        assertEquals(emptyList(), alertsBetween(views[4], background, acrossDrop = true))
        assertEquals(listOf(Alert("desk/t1s", DONE, 23)), alertsBetween(views[4], snapshot("done", 23), acrossDrop = true))
    }
}
