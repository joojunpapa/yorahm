package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.Ability.END
import com.yorahm.watch.Ability.KEYS
import com.yorahm.watch.Ability.LINK
import com.yorahm.watch.Ability.MODEL
import com.yorahm.watch.Ability.TALK
import com.yorahm.watch.Ability.TALK_OVER_MENU
import com.yorahm.watch.Ability.TERMINAL
import com.yorahm.watch.AgentConversation.Link
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the screen gets of an agent whose class says nothing of a thing. */
class AgentConversationTest {
    private val done = ActionResult(true, null, null, emptyList())

    /** The least that a new agent has to say: what it shows, what stands on its terminal, and where words, files and keys go. */
    private inner class Plain : AgentConversation {
        override val agent = AgentKind.OTHER
        override val state = AgentConversation.State()
        override val states = flowOf(state)
        override suspend fun follow() = awaitCancellation()
        override fun asks(session: Session?, menu: Menu): Prompt? = null
        override suspend fun menu(session: () -> Session?): Menu? = null
        override fun send(text: String, shown: Session?): Sending = Sending.ToSession { done }
        override suspend fun sendFiles(paths: List<String>, words: String) = done
        override suspend fun keys(keys: List<String>, dialog: String?, prompt: Prompt?) = done
        override suspend fun stop() = done
    }

    @Test
    fun `nothing is offered that an agent says nothing of, and no answer to it passes for given`() = runTest {
        val plain = Plain()
        assertEquals(emptySet(), plain.state.can)
        val question = Prompt.Question(4, "Which?")
        val models = CodexPicker("Select Model and Effort", listOf("GPT-6 (current)  Newest"), at = 0)
        val answers = listOf(
            plain.decide(Prompt.Permission(4, "Bash: ls"), allow = true), plain.choose(question, DialogView.Reading, "1"), plain.answerText(question, DialogView.Reading, "blue"),
            plain.pick(models, models.options[0]), plain.link(),
        )
        assertEquals(List(5) { false to "changed" }, answers.map { it.ok to it.why })
        assertEquals(false, plain.undrawn(Session("server/t5"), Menu(open = false, sideways = false)))
        assertEquals(false to null, plain.picking to plain.list(Menu(open = true, sideways = true, picker = models)))
        val accounts = AccountLimits(CodexQuotaView(emptyMap()), AgyQuotaView(emptyMap()))
        assertEquals(listOf(null, null, null), listOf(plain.name, plain.screen(), plain.usage(accounts, nowMs = 0)))
        assertEquals("a-model-3" to emptyList(), plain.modelName("a-model-3") to plain.names + plain.namesIn("/home/u/demo") + plain.oddLines())
        plain.older()
        plain.refresh()
        plain.refreshSubagents()
    }

    // ── what keeps the session has a say too (D264) ──────────────────────────────────────────────────────────

    /** The agents as they are: one whose terminal the app has no view of, one with a view of it, that one linked by the person, and a subagent. */
    private val plain = AgentConversation.State(can = setOf(TALK, TALK_OVER_MENU, KEYS, MODEL, END))
    private val paged = AgentConversation.State(can = setOf(TERMINAL, TALK, KEYS, MODEL, END))
    private val linked = AgentConversation.State(can = setOf(TERMINAL, LINK), link = Link.DONE)
    private val subagent = AgentConversation.State()

    @Test
    fun `where everything can be done nothing is taken away, and nothing said to be missing`() {
        for (state in listOf(plain, paged, linked, subagent, linked.copy(link = Link.NEEDED), paged.copy(contextLeft = 7))) assertEquals(state, state.within(Can.ALL))
    }

    @Test
    fun `what the session system cannot do is not offered, and said to be missing - each thing by itself`() {
        // What is missing there; then what is left with either agent, and what of theirs is gone.
        val table = listOf(
            Triple(setOf(Can.WORDS), setOf(TERMINAL, KEYS, END) to setOf(TALK, TALK_OVER_MENU, MODEL), setOf(TERMINAL, KEYS, END) to setOf(TALK, MODEL)),
            Triple(setOf(Can.KEYS), setOf(TALK, TALK_OVER_MENU, END) to setOf(KEYS, MODEL), setOf(TERMINAL, TALK, END) to setOf(KEYS, MODEL)),
            Triple(setOf(Can.READ), setOf(TALK, TALK_OVER_MENU, KEYS, END) to setOf(MODEL), setOf(TALK, KEYS, END) to setOf(TERMINAL, MODEL)),
            Triple(setOf(Can.END), setOf(TALK, TALK_OVER_MENU, KEYS, MODEL) to setOf(END), setOf(TERMINAL, TALK, KEYS, MODEL) to setOf(END)),
            // It can only be looked at, as a session that the phone cannot type in yet: with any agent its terminal is offered then.
            Triple(Can.ALL - Can.READ, setOf(TERMINAL) to setOf(TALK, TALK_OVER_MENU, KEYS, MODEL, END), setOf(TERMINAL) to setOf(TALK, KEYS, MODEL, END)),
            // And not even that.
            Triple(Can.ALL, emptySet<Ability>() to setOf(TALK, TALK_OVER_MENU, KEYS, MODEL, END), emptySet<Ability>() to setOf(TERMINAL, TALK, KEYS, MODEL, END)),
            // None of these is a matter of the conversation.
            Triple(setOf(Can.START, Can.REMOVE, Can.LABEL, Can.RELAY), plain.can to emptySet(), paged.can to emptySet()),
        )
        for ((missing, first, second) in table) {
            assertEquals(first, plain.within(Can.ALL - missing).run { can to lacks }, "without $missing")
            assertEquals(second, paged.within(Can.ALL - missing).run { can to lacks }, "without $missing, with a view of its terminal")
        }
    }

    @Test
    fun `a conversation that is only there to be read misses nothing that it never had`() {
        assertEquals(subagent, subagent.within(emptySet()))
        assertEquals(setOf(TERMINAL) to setOf(LINK), linked.within(setOf(Can.READ)).run { can to lacks })
        assertEquals(emptySet<Ability>() to setOf(TERMINAL, LINK), linked.within(emptySet()).run { can to lacks })
        for (allowed in listOf(Can.ALL, setOf(Can.READ), emptySet())) {
            assertEquals(listOf(true, true, false, false), listOf(subagent, linked, plain, paged).map { it.within(allowed).readOnly }, "with $allowed")
        }
    }

    @Test
    fun `the end of the session is a matter of each conversation that takes words, also where there is no way to it from here - and of none that is only read`() {
        for (allowed in listOf(Can.ALL, Can.ALL - Can.END, setOf(Can.REMOVE), emptySet())) assertEquals(listOf(false, false, true, true), listOf(subagent, linked, plain, paged).map { it.within(allowed).ends }, "with $allowed")
    }

    @Test
    fun `which conversation it is can only be said where a word is kept with the session, and the terminal be asked for its number (D201)`() {
        val unlinked = linked.copy(link = Link.NEEDED)
        for (missing in Can.entries) {
            val possible = missing !in setOf(Can.LABEL, Can.WORDS, Can.KEYS)
            assertEquals(possible to if (possible) Link.NEEDED else Link.NOT_HERE, unlinked.within(Can.ALL - missing).run { (LINK in can) to link }, "without $missing")
            assertEquals(possible to Link.DONE, linked.within(Can.ALL - missing).run { (LINK in can) to link }, "said once it stays said, without $missing")
        }
        assertEquals(null, paged.within(emptySet()).link)
    }
}
