package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.AgentKind.ANTIGRAVITY
import com.yorahm.core.state.AgentKind.CLAUDE
import com.yorahm.core.state.AgentKind.CODEX
import com.yorahm.core.state.AgentKind.NONE
import com.yorahm.core.state.AgentKind.OTHER
import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals

class AgentKindTest {
    /**
     * Down: the program in front, - for none. Across: who reports a status, - for nobody, ? for one without a name. Tools, the shells and
     * the script that starts npm's Codex (node) stand in front of an agent that goes on; names that only look like one are none.
     */
    private val table = """
        in-front          -            claude-code  codex  antigravity  opencode     ?
        -                 NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        claude            CLAUDE       CLAUDE       CODEX  ANTIGRAVITY  CLAUDE       CLAUDE
        codex             CODEX        CODEX        CODEX  CODEX        CODEX        CODEX
        agy               ANTIGRAVITY  ANTIGRAVITY  CODEX  ANTIGRAVITY  ANTIGRAVITY  ANTIGRAVITY
        bash              NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        zsh               NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        fish              NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        sh                NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        node              NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        vim               NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        opencode          NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        Codex             NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        codex-app-server  NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        antigravity       NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
        claude-code       NONE         CLAUDE       CODEX  ANTIGRAVITY  OTHER        OTHER
    """.trimIndent().lines().map { it.split(Regex("\\s+")) }

    @Test
    fun `an agent is told by the program in front or by its report, and everything else is a program or an agent of its own`() {
        val apps = table.first().drop(1)
        for (row in table.drop(1)) for ((app, expected) in apps.zip(row.drop(1))) {
            val status = if (app == "-") null else AgentStatus(app.takeIf { it != "?" }, "working")
            val session = Session("desk/t5", foreground = row.first().takeIf { it != "-" }, status = status)
            assertEquals(expected, session.agent.name, "${row.first()} in front, $app reports")
        }
    }

    private fun listed(more: String) = StreamState("desk").feed(Lines.snapshot(1, """{"address":"t5","state":"live"$more}""")).agent()
    private fun StreamState.agent() = sessions.getValue("desk/t5").agent
    private fun event(seq: Long, type: String, data: String) = """{"jsonrpc":"2.0","method":"event","params":{"seq":$seq,"terminal":"t5","type":"$type","data":$data}}"""
    private fun reports(seq: Long, status: String?) = event(seq, "status", """{"records":{},"status":${status ?: "null"}}""")
    private fun inFront(seq: Long, name: String) = event(seq, "foreground", """{"argv":["$name"],"name":"$name","pid":1}""")

    @Test
    fun `a Codex that hides itself is told by its report - hc names the shell it was started from, or nobody (D258)`() {
        val asks = ""","status":{"app":"codex","kind":"permission","state":"blocked"},"turn":2"""
        assertEquals(CODEX, listed(""","argv":["/bin/bash"]$asks"""), "as hc 0.1.23 lists one")
        assertEquals(CODEX, listed(""","argv":["/bin/bash"],"foreground":null$asks"""))
        assertEquals(CODEX, listed(asks))
        assertEquals(CODEX, listed(""","argv":["/home/u/.local/bin/codex","--no-daemon"]"""), "nothing reported yet, but a terminal of its own")
        assertEquals(NONE, listed(""","argv":["/bin/bash"],"status":null"""), "nothing reported yet, in a shell")
    }

    @Test
    fun `before its first word an agent is told by the piece of its work that asks - Codex, whether to trust the folder (D264)`() {
        val trust = """{"startup/trust":{"app":"codex","kind":"permission","state":"blocked"}}"""
        val script = ""","argv":["/bin/bash"],"foreground":{"name":"bash"}"""
        assertEquals(CODEX, listed("""$script,"status":null,"records":$trust"""), "a script has started it, and leads there")
        assertEquals(NONE, listed("""$script,"status":null,"records":{"task/1":{"app":"codex","state":"working"}}"""), "work that only goes on may be all that is left of one")
        assertEquals(CLAUDE, listed("""$script,"status":{"app":"claude-code","state":"idle"},"records":$trust"""), "its own word counts")
        val bash = StreamState("desk").feed(Lines.snapshot(1, """{"address":"t5","state":"live"$script}"""))
        val asks = bash.feed(event(2, "status", """{"records":$trust,"status":null}"""))
        assertEquals(CODEX, asks.agent())
        assertEquals(CODEX, asks.feed(reports(3, """{"app":"codex","state":"idle"}""")).agent())
        assertEquals(NONE, asks.feed(reports(3, null)).agent(), "it has ended without an answer")
    }

    @Test
    fun `one terminal through its day - a shell, an agent, a tool in front of it, the shell again, the next agent`() {
        var s = StreamState("desk").feed(Lines.snapshot(1, """{"address":"t5","state":"live","argv":["/bin/zsh"],"foreground":{"name":"zsh"}}"""))
        val day = listOf<Pair<String, AgentKind>>(
            inFront(2, "codex") to CODEX, // seconds before it reports
            reports(3, """{"app":"codex","state":"working"}""") to CODEX,
            inFront(4, "git") to CODEX,
            inFront(5, "codex") to CODEX,
            reports(6, null) to CODEX,
            inFront(7, "zsh") to NONE,
            inFront(8, "agy") to ANTIGRAVITY,
            reports(9, """{"app":"antigravity","state":"idle"}""") to ANTIGRAVITY,
            reports(10, null) to ANTIGRAVITY,
            inFront(11, "opencode") to NONE,
            reports(12, """{"app":"opencode","state":"idle"}""") to OTHER,
        )
        for ((line, agent) in day) { s = s.feed(line); assertEquals(agent, s.agent(), line) }
        assertEquals(0, s.skippedLines)
    }

    @Test
    fun `an answer from an agent that has not reported says that there is one, not which`() {
        val zsh = StreamState("desk").feed(Lines.snapshot(1, """{"address":"t5","state":"live","foreground":{"name":"zsh"}}"""))
        assertEquals(OTHER to DisplayState.DONE, zsh.feed(Lines.turn(2, "t5", 1)).let { it.agent() to it.sessions.getValue("desk/t5").state })
        assertEquals(CODEX, zsh.feed(inFront(2, "codex"), Lines.turn(3, "t5", 1)).agent())
    }
}
