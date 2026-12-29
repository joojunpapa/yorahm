package com.yorahm.watch

import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can

/** A session's terminal on the screen, as text: when it stands there by itself, and what stands under it. */
object TerminalRule {
    /**
     * It stands in place of a conversation: there is none to show, and the terminal can be read. So a shell can be looked at, and an agent that the app
     * has no conversation for, or whose conversation nobody can tell here ([AgentConversation.Link.NOT_HERE]). Not with hc: there the app says that no
     * agent runs in it, and offers to type all the same. [state] = as it is in this session ([AgentConversation.State.within]). What is shown of a
     * conversation stays until that is known to be over.
     */
    fun alone(session: Session?, state: AgentConversation.State): Boolean {
        if (session?.system == null || !session.alive || Can.READ !in session.can || state.view.items.isNotEmpty()) return false
        return session.unseen || session.agent == AgentKind.NONE || session.agent == AgentKind.OTHER || state.link == AgentConversation.Link.NOT_HERE
    }

    /** Its keys stand under it, as far as any go there. */
    fun keys(can: Set<Can>): Boolean = Can.KEYS in can

    /** And the box for words. Where none go in, a line in its place says so. */
    fun words(can: Set<Can>): Boolean = Can.WORDS in can
}
