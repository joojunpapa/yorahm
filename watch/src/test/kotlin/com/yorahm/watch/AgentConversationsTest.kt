package com.yorahm.watch

import com.yorahm.core.hc.AgentScreen
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.state.AgentKind
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Which conversation is on the screen, as agents and subagents come and go in one terminal. */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentConversationsTest {
    private val machine = FakeSsh().Conn("server")
    private fun page(row: String) = """{"state":"ready","id":"01234567-89ab-7cde-8f01-23456789abcd","from":0,"to":9,"reset":true,"rows":[$row]}"""
    private val says = """{"offset":0,"kind":"assistant","id":"m","text":"one"}"""

    private fun TestScope.store(keep: Int = 10) = FeedStore(backgroundScope, disk = null, keep, clock = { 1 })
    private fun TestScope.talks(feeds: FeedStore = store()) = AgentConversations("server/t5", SessionControl({ machine }), feeds, { machine })

    /** The agents with a class of their own that the pane keeps. */
    private val kept = mapOf(AgentKind.CODEX to CodexConversation::class, AgentKind.ANTIGRAVITY to AgyConversation::class)

    @Test
    fun `each agent has its own, and Claude Code's stands where none runs that the app knows`() = runTest {
        val talks = talks()
        for ((agent, own) in kept) assertEquals(own to agent, talks.of(agent, null).let { it::class to it.agent })
        assertEquals(listOf("Codex", "Antigravity", null), listOf(AgentKind.CODEX, AgentKind.ANTIGRAVITY, AgentKind.CLAUDE).map { talks.of(it, null).name })
        val claude = assertIs<ClaudeConversation>(talks.of(AgentKind.CLAUDE, null))
        assertEquals(AgentKind.CLAUDE, claude.agent)
        for (other in listOf(AgentKind.OTHER, AgentKind.NONE, null)) assertSame<AgentConversation>(claude, talks.of(other, null), "$other")
    }

    @Test
    fun `with its agent back, its words are there at once - until they are let go`() = runTest {
        for (agent in kept.keys) {
            val talks = talks()
            val first = talks.of(agent, null)
            machine.reply = { page(says) }
            first.refresh()
            for (between in AgentKind.entries - agent) talks.of(between, null)
            assertSame(first, talks.of(agent, null), "$agent")
            assertEquals(1, talks.of(agent, null).state.view.items.size)
            talks.forget()
            assertEquals(FeedPhase.LOADING to 0, talks.of(agent, null).state.view.let { it.phase to it.items.size })
        }
    }

    @Test
    fun `a subagent's is another one, and the way back to its session's too (D22)`() = runTest {
        val talks = talks()
        val session = talks.of(AgentKind.CLAUDE, null)
        val sub = talks.of(null, "a1234567")
        assertEquals(listOf(true, false), listOf(session, sub).map { Ability.TALK in it.state.can })
        assertSame(sub, talks.of(null, "a1234567"))
        assertNotSame(sub, talks.of(null, "b1234567"))
        assertEquals(true, Ability.TALK in talks.of(AgentKind.CLAUDE, null).state.can)
    }

    @Test
    fun `one of Claude Code's that the store has let go meanwhile is not started again - nobody could stop it`() = runTest {
        machine.reply = { """{"sct":"none","why":"no-claude"}""" }
        val feeds = store(keep = 2)
        val talks = talks(feeds)
        suspend fun looked(ms: Long): Int {
            val looking = launch { talks.of(AgentKind.CLAUDE, null).follow() }
            advanceTimeBy(ms)
            looking.cancel()
            runCurrent()
            return machine.asked().size
        }
        assertEquals(3, looked(25_000), "at once, then every 10 s")
        talks.of(AgentKind.CODEX, null)
        for (other in listOf("server/t6", "server/t7")) feeds.get(other, null) { machine }
        assertEquals(3, looked(25_000))
        advanceTimeBy(60_000)
        assertEquals(emptyList(), machine.asked())
    }

    @Test
    fun `a list that Codex left behind gets no buttons with the next agent`() = runTest {
        val talks = talks()
        val left = Menu.of(AgentScreen("Select Model and Effort", ID, menu = true, picker = CodexPicker("Select Model and Effort", listOf("GPT-6  Newest"), at = 0)))
        assertEquals(left.picker, talks.of(AgentKind.CODEX, null).list(left))
        for (next in AgentKind.entries - AgentKind.CODEX) assertNull(talks.of(next, null).list(left), "$next")
    }

    private companion object {
        const val ID = "0123456789abcdef.fedcba9876543210"
    }
}
