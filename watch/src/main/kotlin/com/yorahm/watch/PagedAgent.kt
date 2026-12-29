package com.yorahm.watch

import com.yorahm.core.hc.SlashCommands
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * An agent whose record comes in [pages], and whose machine makes out what stands in front on its terminal (D257): a request for Allow and
 * Deny, or a menu for the pad. Claude Code's dialogs the phone reads off the screen itself; here it never does ([screen], [choose]).
 */
abstract class PagedAgent(
    /** `host/tN`. */
    protected val address: String,
    protected val control: SessionControl,
    protected val pages: PagedConversation<*>,
) : AgentConversation {
    /** What can be done in it as it is [now]. */
    protected abstract fun can(now: PagedConversation.State): Set<Ability>

    /** What becomes of words, where they are none for the account of the machine: those are not for the phone, whichever agent it is. */
    protected abstract fun sending(text: String, shown: Session?): Sending

    final override fun send(text: String, shown: Session?): Sending = SlashCommands.blocked(text)?.let(Sending::Refused) ?: sending(text, shown)

    protected open fun link(now: PagedConversation.State): AgentConversation.Link? = null
    protected open fun limits(now: PagedConversation.State): QuotaReading? = null

    private fun stateOf(now: PagedConversation.State) = AgentConversation.State(now.view, now.contextLeft, can(now), link = link(now), limits = limits(now))

    override val state get() = stateOf(pages.state.value)
    override val states: Flow<AgentConversation.State> = pages.state.map(::stateOf)

    override suspend fun follow() = pages.follow()
    override suspend fun older() = pages.update(older = true)
    override suspend fun refresh() = pages.update()

    /** A request from an earlier turn has been answered at the desk since. It is not what the session waits for now. */
    override fun asks(session: Session?, menu: Menu): Prompt? =
        menu.request?.takeIf { session?.state == DisplayState.BLOCKED && session.turn == it.turn }

    override fun undrawn(session: Session?, menu: Menu) = KeyPadRule.undrawn(session?.state, menu)

    override suspend fun menu(session: () -> Session?): Menu? = control.agentScreen(address)?.let(Menu::of)

    override suspend fun sendFiles(paths: List<String>, words: String) = control.sendFiles(address, paths, words)

    /** Esc alone: whether these agents put the stopped words back into their input box, as Claude Code does (D23), nobody has measured. */
    override suspend fun stop() = control.stop(address, clear = 0)
}
