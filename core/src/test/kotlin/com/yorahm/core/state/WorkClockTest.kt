package com.yorahm.core.state

import com.yorahm.core.state.DisplayState.BACKGROUND
import com.yorahm.core.state.DisplayState.BLOCKED
import com.yorahm.core.state.DisplayState.DONE
import com.yorahm.core.state.DisplayState.IDLE
import com.yorahm.core.state.DisplayState.WORKING
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WorkClockTest {
    @Test
    fun `turn time runs from entering working to done (D21)`() {
        val running = WorkTime().observe(WORKING, nowMs = 1_000)
        assertEquals(30_000, running.elapsedMs(nowMs = 31_000))

        val done = running.observe(DONE, nowMs = 61_000)
        assertEquals(60_000, done.lastTurnMs)
        assertEquals(61_000, done.lastAnswerAtMs)
        assertNull(done.elapsedMs(nowMs = 70_000))
    }

    @Test
    fun `progress messages do not restart the clock`() {
        // hc sends status working again for every progress message; status_ms moves, the turn does not restart.
        val t = WorkTime().observe(WORKING, 1_000).observe(WORKING, 20_000).observe(WORKING, 40_000)
        assertEquals(1_000, t.workingSinceMs)
    }

    @Test
    fun `blocked keeps the turn running`() {
        val t = WorkTime().observe(WORKING, 1_000).observe(BLOCKED, 5_000).observe(WORKING, 9_000).observe(DONE, 11_000)
        assertEquals(10_000, t.lastTurnMs)
    }

    @Test
    fun `joining mid-turn leaves the start unknown`() {
        val t = WorkTime().observe(WORKING, 5_000, firstSight = true)
        assertNull(t.elapsedMs(nowMs = 9_000))
        val done = t.observe(DONE, 9_000)
        assertNull(done.lastTurnMs)
        assertEquals(9_000, done.lastAnswerAtMs)
    }

    @Test
    fun `interrupted turn ends without an answer time`() {
        val t = WorkTime().observe(WORKING, 1_000).observe(IDLE, 4_000)
        assertEquals(3_000, t.lastTurnMs)
        assertNull(t.lastAnswerAtMs)
    }

    @Test
    fun `next turn keeps the previous answer time until it is done`() {
        val first = WorkTime().observe(WORKING, 0).observe(DONE, 10_000)
        val second = first.observe(WORKING, 20_000)
        assertEquals(10_000, second.lastAnswerAtMs)
        assertEquals(5_000, second.elapsedMs(25_000))
    }

    @Test
    fun `since the last answer - only while done, the live switch first, else hc's status time`() {
        val done = Session("t1", status = com.yorahm.core.hc.AgentStatus("claude-code", "done", null), changedAtMs = 5_000)
        assertEquals(9_000, answeredAtMs(done, WorkTime(lastAnswerAtMs = 9_000)))
        assertEquals(5_000, answeredAtMs(done, null))
        assertNull(answeredAtMs(done.copy(status = com.yorahm.core.hc.AgentStatus("claude-code", "working", null)), WorkTime(lastAnswerAtMs = 9_000)))
        assertEquals(listOf("0s", "59s", "1m", "59m", "1h", "23h", "1d", "3d"),
            listOf(0L, 59_999, 60_000, 3_599_999, 3_600_000, 86_399_999, 86_400_000, 3 * 86_400_000L + 5).map(::ago))
    }

    @Test
    fun `background ends the turn like done, waking is a new turn, the done after it alone counts nothing (D139)`() {
        val answered = WorkTime().observe(WORKING, 1_000).observe(BACKGROUND, 61_000)
        assertEquals(WorkTime(lastTurnMs = 60_000, lastAnswerAtMs = 61_000), answered)
        assertEquals(answered, answered.observe(BACKGROUND, 70_000)) // hc repeating the status

        val woke = answered.observe(WORKING, 3_600_000)
        assertEquals(10_000, woke.elapsedMs(3_610_000))
        assertEquals(WorkTime(lastTurnMs = 20_000, lastAnswerAtMs = 3_620_000), woke.observe(DONE, 3_620_000))

        // the wake-up was not seen (filtered stream, or a drop): the done ends nothing a second time
        assertEquals(answered, answered.observe(DONE, 3_620_000))
    }

    @Test
    fun `since the last answer - also while background work runs (D139)`() {
        val status = com.yorahm.core.hc.AgentStatus("claude-code", "working", "1 shell still running")
        val background = Session("t1", status = status, changedAtMs = 5_000)
        assertEquals(9_000, answeredAtMs(background, WorkTime(lastAnswerAtMs = 9_000)))
        assertEquals(5_000, answeredAtMs(background, null))
    }

    @Test
    fun `turn length in h m s, empty units left out`() {
        assertEquals(listOf("0s", "45s", "3m 12s", "1h 5m 3s", "2h"), listOf(0L, 45_400, 192_000, 3_903_000, 7_200_000).map(::hms))
    }
}
