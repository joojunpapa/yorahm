package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.flow.Flow

/**
 * What the conversation on the screen asks of the agent in its session. The screen knows no more of an agent than this: a new one is a new
 * class behind it, with its line in [AgentConversations], and nothing changes in the pane that shows it. Of all this an agent whose machine
 * makes out what stands on its terminal needs a few lines: it builds on [PagedAgent].
 *
 * What is the same for all of them stands beside it: when the terminal is read again ([MenuReads]), what becomes of a dialog that was read
 * ([DialogReads]), and when there are keys ([KeyPadRule]).
 */
interface AgentConversation {
    /** What there is to show. */
    data class State(
        val view: ConversationView = ConversationView(),
        /** Room in the context, in percent; null while nobody knows how much there is. */
        val contextLeft: Int? = null,
        /**
         * What can be done here; the screen offers no more. It can change with the conversation. An agent says what it can, whatever keeps its
         * session: what that takes from it is for [within].
         */
        val can: Set<Ability> = emptySet(),
        /** What could be done here besides, if what keeps the session could do its part. The screen says that it is missing where it would stand. */
        val lacks: Set<Ability> = emptySet(),
        /** Set where the agent's machine cannot tell which conversation this is, and the person has to. */
        val link: Link? = null,
        /** The limits of its account as its own record last had them, for when nothing is known of the account itself ([usage]). */
        val limits: QuotaReading? = null,
    ) {
        /** It is only there to be read, whatever keeps the session: a subagent's, or one that the person has linked. So nothing is missing under it. */
        val readOnly: Boolean get() = Ability.TALK !in can && Ability.TALK !in lacks

        /** The end of the session is a matter of this conversation, and none of a subagent's. Whether there is a way to it from here [EndRule] says. */
        val ends: Boolean get() = Ability.END in can || Ability.END in lacks

        /**
         * The same in a session with which no more can be done than [allowed] ([Session.can]): the agent and what keeps the session both have a
         * say, and neither adds to what the other can.
         */
        fun within(allowed: Set<Can>): State {
            val (left, lost) = can.partition { allowed.containsAll(it.needs) }
            // It takes no agent to show a terminal, and where no words go in, what this one asks can be read nowhere else.
            val look = Ability.TERMINAL.takeIf { Ability.TALK in lost && allowed.containsAll(it.needs) }
            return copy(
                can = left.toSet() + listOfNotNull(look), lacks = lost.toSet(),
                link = if (link == Link.NEEDED && Ability.LINK in lost) Link.NOT_HERE else link,
            )
        }
    }

    /** Behind a server that several terminals share nothing says which of its conversations is whose (D201). */
    enum class Link {
        /** There is nothing to read until the person has said it. */
        NEEDED,

        /** The person has. */
        DONE,

        /** There is nothing to read, and what keeps the session keeps no word that the person could say. */
        NOT_HERE,
    }

    /**
     * Which agent it is with. For what the app has once for an agent and not for each conversation: its window for model and effort, and the
     * limits of its accounts.
     */
    val agent: AgentKind

    /** As it is at this moment. */
    val state: State

    /** To draw from: as it is, and each time it changes. */
    val states: Flow<State>

    /** Reads the conversation until it is cancelled: while it is on the screen and the app in front. What has been read is kept. */
    suspend fun follow()

    /** The messages before the first of those that are there. */
    suspend fun older() = Unit

    /** What has come since the last look, now and not with the next one. */
    suspend fun refresh() = Unit

    /** The [session] has taken a step, and is now as the phone has it here: a conversation that was not there may have begun. */
    fun moved(session: Session?) = Unit

    /** What it goes by where nothing else is known: its model, or what the person calls the session. Null: nothing is shown then. */
    val name: String? get() = null

    /** What people call the model with this [id]. */
    fun modelName(id: String): String = id

    /**
     * What the [session] waits for, null: for nothing. [menu] = what the phone knows of its terminal. Whether there are buttons for it,
     * [KeyPadRule.ownButtons] says.
     */
    fun asks(session: Session?, menu: Menu): Prompt?

    /** The session waits, and its machine does not see yet what for: the terminal is looked at until it does. Not every machine can tell. */
    fun undrawn(session: Session?, menu: Menu): Boolean = false

    /**
     * What stands on the terminal and waits for keys, for the pad under it; null when it cannot be read. [session] = as the phone has it by
     * then: a dialog can come or go while the terminal is read.
     */
    suspend fun menu(session: () -> Session?): Menu?

    /** The app itself has a menu open on the terminal just now, for a window of its own (D240): none of the person's. */
    val picking: Boolean get() = false

    /** The terminal's screen, for a dialog whose buttons are made from what stands there ([DialogReads]); null when it cannot be read. */
    suspend fun screen(): TerminalScreen? = null

    /** What of the [menu] on its terminal gets buttons here, in place of the pad: a list to pick from (so far only Codex has such). Null: nothing does. */
    fun list(menu: Menu): CodexPicker? = null

    /** That row of the [list], if it is there still. */
    suspend fun pick(list: CodexPicker, option: CodexPicker.Option): ActionResult = NOT_THERE

    /** What becomes of the words in the input box. */
    fun send(text: String, shown: Session? = null): Sending

    /** Files that are on its machine by now, in this order, and [words] if there are any, as one message. */
    suspend fun sendFiles(paths: List<String>, words: String): ActionResult

    /** Allow or Deny for what [prompt] asks. */
    suspend fun decide(prompt: Prompt, allow: Boolean): ActionResult = NOT_THERE

    /** One of the terminal's own choices for this request ([Prompt.Request.choices]). */
    suspend fun decide(request: Prompt.Request, choice: String): ActionResult = NOT_THERE

    /** The choice with this number in the dialog that [view] shows. */
    suspend fun choose(prompt: Prompt, view: DialogView, key: String): ActionResult = NOT_THERE

    /** The person's own words for an answer, through the row for them in the dialog that [view] shows (D173). */
    suspend fun answerText(prompt: Prompt, view: DialogView, text: String): ActionResult = NOT_THERE

    /**
     * Keys for the [dialog] that the phone showed as they were pressed, null: it showed none. [prompt] = what waited for an answer then,
     * null: nothing, so it is a menu that somebody has opened. Neither is looked up again: something else may stand there by now, and must
     * not get them.
     */
    suspend fun keys(keys: List<String>, dialog: String?, prompt: Prompt?): ActionResult

    suspend fun stop(): ActionResult

    /** The conversation that is on its terminal now is this one ([Link]): the person says so. */
    suspend fun link(): ActionResult = NOT_THERE

    /** The names behind 「/」 that every session of it has, offered first. */
    val names: List<String> get() = emptyList()

    /** Those that this session has besides, by its machine and [folder]; none when the machine cannot be reached. */
    suspend fun namesIn(folder: String?): List<String> = emptyList()

    /**
     * The limits of the account it runs on, for the line over the conversation; null where it has none or none are known. [accounts] = what
     * was last heard of all.
     */
    fun usage(accounts: AccountLimits, nowMs: Long): QuotaReading? = null

    /** The lines that were not wholly understood, each with what was made of it (D157). */
    suspend fun oddLines(): List<Pair<String, HelperLine>> = emptyList()

    /** Somebody is about to look at the list of its subagents. */
    fun refreshSubagents() = Unit
}

/** What can be done in a conversation. [needs] = what that takes from the session system that keeps it. */
enum class Ability(val needs: Set<Can>) {
    /** Words for it, and files with them. */
    TALK(setOf(Can.WORDS)),

    /**
     * Words also while a menu stands over the key pad: it may have been closed at the desk, and the machine looks again before it types.
     * Without this they have to wait until the phone knows that it is closed.
     */
    TALK_OVER_MENU(setOf(Can.WORDS)),

    /** Answers to what it asks, the pad for a menu, and stopping it. With neither words nor these the conversation is only there to be read. */
    KEYS(setOf(Can.KEYS)),

    /** Another model or effort: 「/model」 asks for it, typed or tapped. Its window is read on the terminal, or it would stay open there. */
    MODEL(setOf(Can.READ, Can.WORDS, Can.KEYS)),

    /** The terminal itself, as text. What is typed under it is no matter of the agent's ([Session.can]). */
    TERMINAL(setOf(Can.READ)),

    /** The person says that the conversation on its terminal is this one: its number is asked for there, and kept as a label ([AgentConversation.link]). */
    LINK(setOf(Can.LABEL, Can.WORDS, Can.KEYS)),

    /** The session is ended from here. */
    END(setOf(Can.END)),
}

/** What becomes of the words in the input box. */
sealed interface Sending {
    /** They ask for another model or effort: the app has a window of its own for that. */
    data object ModelWindow : Sending

    /** Nothing: [name] is a command that is not for the phone. */
    data class Refused(val name: String) : Sending

    /** They go to the session, and not before [go] is called. */
    class ToSession(val go: suspend () -> ActionResult) : Sending
}

/** Nothing of that kind is there: nothing was pressed. */
private val NOT_THERE = ActionResult(false, "changed", null, emptyList())
