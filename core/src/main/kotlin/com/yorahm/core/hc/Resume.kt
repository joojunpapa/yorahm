package com.yorahm.core.hc

import com.yorahm.core.state.AgentKind

/** How a conversation goes on once its session has ended: the [agent] as people call it, and the [command] that picks it up again. */
data class Resume(val agent: String, val command: String) {
    companion object {
        /** Null for a shell, and for an agent that the app does not know. */
        fun of(kind: AgentKind): Resume? = when (kind) {
            AgentKind.CLAUDE -> Resume("Claude", "claude --resume")
            AgentKind.CODEX -> Resume("Codex", "codex resume")
            AgentKind.ANTIGRAVITY -> Resume("Antigravity", "agy → /resume") // --continue takes the last one, which need not be this
            AgentKind.OTHER, AgentKind.NONE -> null
        }
    }
}
