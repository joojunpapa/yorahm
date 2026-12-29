package com.yorahm.watch

import com.yorahm.core.state.Session
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.state.AgentKind
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.Prompt

/** Antigravity (D236). */
class AgyConversation(address: String, control: SessionControl) : PagedAgent(address, control, PagedConversation.agy(address, control)) {
    override val agent get() = AgentKind.ANTIGRAVITY
    override val name get() = "Antigravity"
    override fun can(now: PagedConversation.State) = setOf(Ability.TERMINAL, Ability.TALK, Ability.KEYS, Ability.MODEL, Ability.END)

    override fun modelName(id: String) = AgyTranscript.displayModel(id)

    override fun usage(accounts: AccountLimits, nowMs: Long): QuotaReading? = accounts.agy.forSession(address, nowMs)

    override val names = listOf("usage", "clear", "compact", "help")

    override fun sending(text: String, shown: Session?): Sending =
        if (text.trim().substringBefore(' ') in OWN_WINDOW) Sending.ModelWindow else Sending.ToSession(control.prepareSend(address, text, shown))

    /** For its window the app opens the lists of both on the terminal, reads or picks, and closes them: one at a time, whatever session (D240). */
    override val picking get() = control.isAgyPickerRunning()

    override suspend fun decide(prompt: Prompt, allow: Boolean): ActionResult =
        if (prompt is Prompt.Request) control.agyAnswer(address, prompt, allow) else super.decide(prompt, allow)

    override suspend fun decide(request: Prompt.Request, choice: String) = control.agyAnswer(address, request, choice)

    override suspend fun keys(keys: List<String>, dialog: String?, prompt: Prompt?) = control.agyKeys(address, dialog, keys)

    private companion object {
        /** What is picked in these holds for every new session on that machine too (settings.json, D236): the app's window says so. */
        val OWN_WINDOW = setOf("/model", "/effort")
    }
}
