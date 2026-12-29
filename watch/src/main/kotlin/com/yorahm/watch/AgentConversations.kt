package com.yorahm.watch

import com.yorahm.core.state.AgentKind
import com.yorahm.ssh.SshConnection

/** The conversations that one place on the screen has had in a session: with whichever agents ran there, and with their subagents. */
class AgentConversations(
    /** `host/tN`. */
    private val address: String,
    private val control: SessionControl,
    private val feeds: FeedStore,
    private val connection: suspend (host: String) -> SshConnection?,
) {
    /** One that gives way to another agent's: with its agent back, its words are there at once. */
    private val kept = mutableMapOf<AgentKind, AgentConversation>()

    private var claude: Pair<String?, ClaudeConversation>? = null

    /** The one with [agent], or with its subagent [agentId]. */
    fun of(agent: AgentKind?, agentId: String?): AgentConversation {
        val new: (String, SessionControl) -> AgentConversation = when (agent) {
            AgentKind.CODEX -> ::CodexConversation
            AgentKind.ANTIGRAVITY -> ::AgyConversation
            else -> return claude(agentId)
        }
        claude = null
        return kept.getOrPut(agent) { new(address, control) }
    }

    /**
     * Claude Code's also stands where no agent runs that the app knows, and says that there is no conversation. What it has read the store
     * keeps, but only ten of them: one that it has let go would be started again and never stopped. So the store is asked each time that
     * one comes on the screen.
     */
    private fun claude(agentId: String?): ClaudeConversation = claude?.takeIf { it.first == agentId }?.second
        ?: ClaudeConversation(address, agentId, control, feeds, connection).also { claude = agentId to it }

    /** What has been read is let go. The next time each is read from its newest page on. */
    fun forget() {
        kept.clear()
    }
}
