package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus

/**
 * Which agent runs in a session. Only a name: what the app does for one of them stands where it is done and refers to this, never the
 * other way round. Of two objects that need each other as they start, one finds the other half made (Pickers and LaunchSpec, once).
 */
enum class AgentKind {
    CLAUDE, CODEX, ANTIGRAVITY,

    /** One that the app does not know: it reports what it does, under another name or without one. */
    OTHER,

    /** A shell, or a program that reports nothing. */
    NONE;

    companion object {
        /**
         * By the program in front or by the one that reports [status]: either is enough. An agent that has only just started has not
         * reported yet. One that a script started, or that runs a tool, need not be in front, and Codex can hide: hc then names the
         * shell that it was started from, or nobody (D258).
         *
         * The two name different agents for a moment only: in a shell within a shell hc does not see that one has ended, and keeps its
         * status until the next one reports. Then the order here decides, as it always has. The machine's own reading (programs.py
         * agent_of) goes by the program in front instead.
         */
        fun of(foreground: String?, status: AgentStatus?): AgentKind = when {
            foreground == "codex" || status?.app == "codex" -> CODEX
            foreground == "agy" || status?.app == "antigravity" -> ANTIGRAVITY
            foreground == "claude" || status?.app == "claude-code" -> CLAUDE
            status != null -> OTHER
            else -> NONE
        }
    }
}
