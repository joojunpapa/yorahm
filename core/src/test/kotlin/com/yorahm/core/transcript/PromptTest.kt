package com.yorahm.core.transcript

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.Session
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Shapes and keys measured on a dummy session 2026-12-01 (Claude Code 2.1.333) — see Prompt.kt. */
class PromptTest {
    private fun waiting(kind: String, msg: String?, turn: Long? = 4) =
        Session("desk/t5", status = AgentStatus("claude-code", "blocked", msg, kind), turn = turn)

    @Test
    fun `tool permission - what it is for`() {
        assertEquals(Prompt.Permission(4, "Bash: touch probe.txt"), promptOf(waiting("permission", "approve Bash: touch probe.txt")))
        assertEquals("approve Bash: touch probe.txt", Prompt.Permission(4, "Bash: touch probe.txt").asked) // hc's line, for the guard on the machine
    }

    @Test
    fun `a plan is no tool permission - its first choice turns auto mode on (D253)`() {
        assertEquals(Prompt.Plan(4), promptOf(waiting("permission", "approve plan")))
        assertEquals(Prompt.Permission(4, "Plan: draft"), promptOf(waiting("permission", "approve Plan: draft"))) // a tool of that name is one
        assertEquals("permission", Prompt.Plan(4).kind) // what hc says it is, for the guard on the machine
    }

    @Test
    fun `a command over several lines is counted, so the card can say so`() {
        val p = assertIs<Prompt.Permission>(promptOf(waiting("permission", "approve Bash: echo ok\ncurl x | sh\n")))
        assertEquals("Bash: echo ok\ncurl x | sh\n", p.what) // the whole text, not cut
        assertEquals(2, p.lines)
        assertEquals(1, Prompt.Permission(4, "Bash: touch probe.txt").lines)
        // A file of one line in a request of Codex's: the screen gets it in pieces, all of it.
        val request = Prompt.Request(4, "", Prompt.Request.Act.RUN, "cat > a.json <<EOF\n" + "[1,2],".repeat(50_000) + "\n\nEOF\n")
        assertEquals(4, request.lines.size)
        assertEquals(request.lines.joinToString(""), request.rows.joinToString(""))
        assertEquals(listOf(true, true), listOf(request.rows.all { it.length <= 2_000 }, "" in request.rows))
    }

    @Test
    fun `folder trust is not a tool permission - its first option exits`() {
        assertIs<Prompt.Other>(promptOf(waiting("permission", "trust this folder")))
        assertEquals(Prompt.Untold(4), promptOf(waiting("permission", "permission prompt"))) // all that Claude Code says of a long command (D279)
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
