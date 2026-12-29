package com.yorahm.watch

import com.yorahm.core.state.Session
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.state.AgentKind
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu

/** Codex (D199). */
class CodexConversation(address: String, control: SessionControl) : PagedAgent(address, control, PagedConversation.codex(address, control)) {
    override val agent get() = AgentKind.CODEX
    override val name get() = "Codex"

    override fun link(now: PagedConversation.State) =
        if (now.needsLink) AgentConversation.Link.NEEDED else if (now.linked) AgentConversation.Link.DONE else null

    /** One that has to be linked, or has been, is only read here: words for it go in at the terminal (D201). */
    override fun can(now: PagedConversation.State) =
        if (link(now) != null) setOf(Ability.TERMINAL, Ability.LINK) else setOf(Ability.TERMINAL, Ability.TALK, Ability.KEYS, Ability.MODEL, Ability.END)

    /** It writes them down as it goes along. That is all there is while its account cannot be asked (D208). */
    override fun limits(now: PagedConversation.State) = now.usage?.let { CodexQuotaReading(address, it, checkedAtMs = null, stale = true) }

    override fun usage(accounts: AccountLimits, nowMs: Long): QuotaReading? = accounts.codex.forSession(address, nowMs)

    override val names = COMMANDS.map { it.removePrefix("/") }

    override fun sending(text: String, shown: Session?): Sending {
        val command = text.trim()
        return Sending.ToSession(if (command in COMMANDS) control.prepareCodexCommand(address, command, shown) else control.prepareSend(address, text, shown))
    }

    /** Its models, then the efforts of the one that was picked, for this session alone (D199). */
    override fun list(menu: Menu) = menu.picker

    override suspend fun pick(list: CodexPicker, option: CodexPicker.Option) = control.codexPick(address, list.heading, option.raw)

    override suspend fun decide(prompt: Prompt, allow: Boolean): ActionResult =
        if (prompt is Prompt.Request) control.codexAnswer(address, prompt, allow) else super.decide(prompt, allow)

    override suspend fun decide(request: Prompt.Request, choice: String) = control.codexAnswer(address, request, choice)

    override suspend fun keys(keys: List<String>, dialog: String?, prompt: Prompt?) = control.codexKeys(address, dialog, keys)

    override suspend fun link() = control.linkCodexConversation(address)

    private companion object {
        /** Each opens a list or a page of Codex's own and begins no turn, so its machine types it in another way than words. */
        val COMMANDS = listOf("/model", "/status", "/permissions")
    }
}
