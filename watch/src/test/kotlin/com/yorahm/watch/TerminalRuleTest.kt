package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import com.yorahm.core.system.SystemInfo
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.NoteKind
import com.yorahm.watch.AgentConversation.Link
import kotlin.test.Test
import kotlin.test.assertEquals

/** Whether the terminal stands in place of a conversation (D264). */
class TerminalRuleTest {
    private fun session(program: String?, app: String? = null) =
        Session("desk/h.1", foreground = program, status = app?.let { AgentStatus(it, "idle") }, system = SystemInfo("herdr", null, setOf("read"), running = true), can = setOf(Can.READ))

    private val nothing = AgentConversation.State()
    private val words = AgentConversation.State(ConversationView(items = listOf(ChatItem.Note("1", "said", NoteKind.PRINTED))))

    @Test
    fun `it does where no agent runs that has a conversation, and where nobody knows what runs`() {
        val table = mapOf(
            session("bash") to true, session("tmux") to true, session("mine", "my-agent") to true,
            session("claude") to false, session("codex", "codex") to false, session("agy") to false,
            // A script has started it: what is in front is a shell, and the agent speaks for itself.
            session("bash", "claude-code") to false,
            // It says who it is, and nobody has seen it. Without its program its conversation cannot be found either.
            session(null) to true, session(null, "claude-code") to true,
        )
        for ((session, alone) in table) assertEquals(alone, TerminalRule.alone(session, nothing), "$session")
    }

    @Test
    fun `what is shown of a conversation stays`() {
        for (session in listOf(session("bash"), session(null), session(null, "claude-code"))) assertEquals(false, TerminalRule.alone(session, words), "$session")
    }

    @Test
    fun `under it stand its keys and the box for words, each only where that goes to the session`() {
        fun under(can: Set<Can>) = TerminalRule.keys(can) to TerminalRule.words(can)
        assertEquals(listOf(true to true, false to true, true to false, false to false), listOf(Can.ALL, Can.ALL - Can.KEYS, Can.ALL - Can.WORDS, setOf(Can.READ)).map(::under))
    }

    @Test
    fun `it does where nobody can say here which conversation it is`() {
        for (link in Link.entries) assertEquals(link == Link.NOT_HERE, TerminalRule.alone(session("codex"), nothing.copy(link = link)), "$link")
    }

    @Test
    fun `never with hc, nor where its terminal cannot be read or is gone, nor before anything is known of it`() {
        for (link in Link.entries) for (session in listOf(session("bash"), session(null))) {
            for (other in listOf(session.copy(system = null), session.copy(can = Can.ALL - Can.READ), session.copy(alive = false), null)) assertEquals(false, TerminalRule.alone(other, nothing.copy(link = link)), "$other")
        }
    }
}
