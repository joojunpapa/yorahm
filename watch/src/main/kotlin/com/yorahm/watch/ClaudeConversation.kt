package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.SlashCommands
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Session
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.ContextGauge
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.promptOf
import com.yorahm.ssh.SshConnection
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

/**
 * Claude Code. Its conversation comes from its own transcript ([ConversationFeed]), what it asks is only on the terminal. It also stands
 * where no agent runs that the app knows: the transcript is then not found, and the screen says so.
 */
class ClaudeConversation(
    /** `host/tN`, also for a subagent. */
    private val address: String,
    /** One of its subagents (D22): its conversation can only be read. */
    private val agentId: String?,
    private val control: SessionControl,
    private val feeds: FeedStore,
    private val connection: suspend (host: String) -> SshConnection?,
) : AgentConversation {
    /** Also where it only stands in: whatever the app offers there is Claude Code's. */
    override val agent get() = AgentKind.CLAUDE

    // One feed per conversation for the app's life (D148): back from the background it shows what it held at once and the new records
    // join it; one the app no longer holds starts from its copy on disk.
    private val feed = feeds.get(address, agentId, connection)
    private val can = if (agentId == null) setOf(Ability.TALK, Ability.TALK_OVER_MENU, Ability.KEYS, Ability.MODEL, Ability.END) else emptySet()

    private fun stateOf(view: ConversationView) =
        AgentConversation.State(view, ContextGauge.remainingPercent(view.model, view.contextTokens, view.compactWindow), can)

    override val state get() = stateOf(feed.view.value)
    override val states: Flow<AgentConversation.State> = feed.view.map(::stateOf)

    /** The transcript is read only while the screen shows it and the app is in front (D97). */
    override suspend fun follow() {
        feeds.follow(feed, connection)
        try {
            awaitCancellation()
        } finally {
            feeds.release(feed, address, agentId)
        }
    }

    override suspend fun older() = feed.loadOlder()

    /** Not under a subagent, and not where no Claude Code has answered yet. Once the week is over its number says nothing. */
    override fun usage(accounts: AccountLimits, nowMs: Long): QuotaReading? =
        accounts.claudeWeek?.takeIf { agentId == null && feed.view.value.model != null && (it.resetsAtSec ?: Long.MAX_VALUE) > nowMs / 1000 }?.let(::ClaudeWeekReading)

    /** When the phone has first seen that Claude Code is there, by the way that its session went last. */
    private var there: TimeMark? = null

    override fun moved(session: Session?) {
        there = if (session?.agent == agent) there ?: control.time.markNow() else null
        val since = there
        feed.moved { ConversationFeed.STARTING.takeIf { session?.alive != false && begins(session, since) } }
    }

    /**
     * Claude Code is about to begin a conversation: it has reported nothing yet, or it asks something first (whether to trust the folder), or
     * hc has only just heard of it. Which program is in front hc says up to half a second later than that, and by that the machine finds the
     * conversation (measured 2026-12-24). Before all that there is the shell alone in which the phone has typed the command.
     */
    private fun begins(session: Session?, since: TimeMark?): Boolean =
        since != null && (session?.status == null || promptOf(session) is Prompt.Other || since.elapsedNow() < HC_LAGS) ||
            control.justOpened(address) && !feed.began

    override fun modelName(id: String) = com.yorahm.core.transcript.modelName(id)

    override fun asks(session: Session?, menu: Menu): Prompt? = session?.let(::promptOf)

    /** D173: a menu read while a question or a request shows is not kept. */
    override suspend fun menu(session: () -> Session?): Menu? {
        val before = session()?.let(::promptOf)
        // Its card reads the screen itself, and what stands there would not be kept anyway (KeyPadRule.kept).
        if (KeyPadRule.ownButtons(before)) return Menu(open = false, sideways = false)
        return control.menuOnScreen(address, waiting = before != null)?.let { KeyPadRule.kept(it, before, session()?.let(::promptOf)) }
    }

    override suspend fun screen(): TerminalScreen? = control.claudeScreen(address)

    override fun send(text: String, shown: Session?): Sending = when (val route = SlashCommands.route(text)) {
        // Claude Code's own picker saves a global default on Enter — the session-only buttons instead (D103).
        SlashCommands.Route.Picker -> Sending.ModelWindow
        is SlashCommands.Route.Blocked -> Sending.Refused(route.name)
        SlashCommands.Route.Keys -> Sending.ToSession(control.prepareCommand(address, text.trim(), shown))
        SlashCommands.Route.Send -> Sending.ToSession(control.prepareSend(address, text, shown))
    }

    override suspend fun sendFiles(paths: List<String>, words: String) = control.sendFiles(address, paths, words)

    /** For a tool alone. The first choice of a plan would turn auto mode on: it is answered by its own (D253). */
    override suspend fun decide(prompt: Prompt, allow: Boolean): ActionResult =
        if (prompt is Prompt.Permission) control.permit(address, prompt, allow) else super.decide(prompt, allow)

    /** The row for words of one's own goes along: in there a number would be typed. */
    override suspend fun choose(prompt: Prompt, view: DialogView, key: String): ActionResult =
        view.dialog?.let { control.choose(address, prompt, it, key, view.words) } ?: super.choose(prompt, view, key)

    override suspend fun answerText(prompt: Prompt, view: DialogView, text: String): ActionResult {
        val dialog = view.dialog
        val row = view.words
        return if (dialog == null || row == null) super.answerText(prompt, view, text) else control.answerText(address, prompt, dialog, row, text)
    }

    /** A dialog that waits has a turn and a kind, and takes only a key that is meant for it by those too. Of a menu hc knows nothing. */
    override suspend fun keys(keys: List<String>, dialog: String?, prompt: Prompt?): ActionResult =
        if (prompt != null) control.answer(address, prompt, dialog, keys.single()) else control.menuKey(address, dialog, keys.single())

    /** Claude Code refills the input box with the stopped prompt: as many lines are cleared as it had, plus spare. */
    override suspend fun stop(): ActionResult {
        val stopped = feed.view.value.items.lastOrNull { it is ChatItem.User } as ChatItem.User?
        return control.stop(address, ((stopped?.text?.lines()?.size ?: 10) + 2).coerceAtMost(200))
    }

    override val names get() = SlashCommands.SUGGESTED

    /** D119: the session machine's skills and commands. */
    override suspend fun namesIn(folder: String?) = control.commands(address, folder)

    override suspend fun oddLines() = feed.oddLines()

    override fun refreshSubagents() = feed.refreshSubagents()

    private companion object {
        /** With time for the way to the machine and back. */
        val HC_LAGS = 3.seconds
    }
}
