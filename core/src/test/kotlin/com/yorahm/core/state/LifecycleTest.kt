package com.yorahm.core.state

import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcStreamParser
import com.yorahm.core.hc.TerminalChange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * D61 run on desk, 2026-11-28: a throwaway Claude session asked to approve `touch probe.txt`, was denied (Esc),
 * then answered one plain prompt and exited. Only that terminal's events are kept, so the stream counts as filtered.
 */
class LifecycleTest {
    private val lines = javaClass.getResource("/hc/desk-d61-lifecycle.jsonl")!!.readText().lines().filter { it.isNotBlank() }
    private val messages = lines.map(HcStreamParser::parse)
    private val states = messages.runningFold(StreamState("desk", filtered = true)) { s, m -> s.apply(m, nowMs = 0) }.drop(1)

    @Test
    fun `every line parses into a known kind`() {
        val changes = messages.filterIsInstance<HcMessage.Event>().map { it.change }
        assertEquals(lines.size - 1, changes.size)
        assertTrue(changes.none { it is TerminalChange.Other })
        assertIs<TerminalChange.Created>(changes.first())
        assertEquals(TerminalChange.Finished(0, "exited"), changes[changes.size - 2])
        assertEquals(TerminalChange.Removed, changes.last())
    }

    @Test
    fun `tool approval arrives as blocked with kind permission (D61)`() {
        val blocked = states.mapNotNull { it.sessions["desk/t13"] }.first { it.state == DisplayState.BLOCKED }
        assertEquals("permission", blocked.status?.kind)
        assertEquals("approve Bash: touch probe.txt", blocked.status?.msg)
    }

    @Test
    fun `created adds, finished marks ended, removed drops`() {
        assertTrue(states[1].sessions.getValue("desk/t13").alive)
        assertFalse(states[states.size - 2].sessions.getValue("desk/t13").alive)
        assertFalse("desk/t13" in states.last().sessions)
    }

    @Test
    fun `turn counts every stop, blocked and done`() {
        val turns = messages.filterIsInstance<HcMessage.Event>().map { it.change }.filterIsInstance<TerminalChange.Turn>()
        assertEquals(listOf(TerminalChange.Turn("blocked", 1), TerminalChange.Turn("done", 2)), turns)
    }

    @Test
    fun `the real run rings exactly twice - the approval and the answer`() {
        val views = states.map { mergeSessions(listOf(it)) }
        val alerts = views.zipWithNext { a, b -> alertsBetween(a, b) }.flatten()
        // Denying the approval goes to idle with no turn event, so it does not ring.
        assertEquals(listOf(DisplayState.BLOCKED, DisplayState.DONE), alerts.map { it.state })
    }
}
