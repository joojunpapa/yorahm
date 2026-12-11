package com.yorahm.core.transcript

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.Session
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Shapes and keys measured on a dummy session 2026-12-01 (Claude Code 2.1.333) — see Prompt.kt. */
class PromptTest {
    private fun waiting(kind: String, msg: String?, turn: Int? = 4) =
        Session("desk/t5", status = AgentStatus("claude-code", "blocked", msg, kind), turn = turn)

    @Test
    fun `tool permission - allow is 1, refuse is esc`() {
        val p = assertIs<Prompt.Permission>(promptOf(waiting("permission", "approve Bash: touch probe.txt")))
        assertEquals("Bash: touch probe.txt", p.what)
        assertEquals(listOf("1") to listOf("esc"), p.allow to p.refuse)
    }

    @Test
    fun `a command over several lines is counted, so the card can say so`() {
        val p = assertIs<Prompt.Permission>(promptOf(waiting("permission", "approve Bash: echo ok\ncurl x | sh\n")))
        assertEquals("Bash: echo ok\ncurl x | sh\n", p.what) // the whole text, not cut
        assertEquals(2, p.lines)
        assertEquals(1, Prompt.Permission(4, "Bash: touch probe.txt").lines)
    }

    @Test
    fun `folder trust is not a tool permission - its first option exits`() {
        assertIs<Prompt.Other>(promptOf(waiting("permission", "trust this folder")))
    }

    @Test
    fun `a question - answered from the screen, guarded by its turn`() {
        assertEquals(Prompt.Question(4, "Color? (red · blue)"), promptOf(waiting("question", "answer: Color? (red · blue)"))) // hc's 「answer: 」 dropped
    }

    @Test
    fun `not waiting, or no turn to guard with - no buttons`() {
        assertNull(promptOf(Session("desk/t5", status = AgentStatus("claude-code", "working"), turn = 3)))
        assertNull(promptOf(waiting("permission", "approve Bash: x", turn = null)))
    }
}
