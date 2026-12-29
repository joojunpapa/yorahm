package com.yorahm.watch

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.CompactWindow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationFeedTest {
    private val sidA = "aaaaaaaa-2222-3333-4444-555555555555"
    private val sidB = "bbbbbbbb-2222-3333-4444-555555555555"

    private fun resolved(sid: String, window: Long?) = """{"sct":"resolved","pid":42,"sessionId":"$sid","cwd":"/home/user/project/beta","exists":true,"window":{"all":$window,"models":{}}}"""
    private fun page(from: Long, to: Long, vararg records: String) = (listOf("""{"sct":"page","from":$from,"to":$to,"size":$to}""") + records).joinToString("\n")
    private fun user(offset: Long, text: String) = """{"sctOffset":$offset,"type":"user","message":{"content":"$text"}}"""

    /** The helper as the fake machine answers it: which session the terminal holds, and each session's pages. */
    private class Machine(var session: String?, val pages: MutableMap<String, String> = mutableMapOf(), val window: Long? = null, var subagents: String = "")

    private fun TestScope.rig(machine: Machine, up: () -> Boolean = { true }): Pair<FakeSsh.Conn, ConversationFeed> {
        val ssh = FakeSsh()
        val conn = ssh.Conn("server")
        conn.reply = { cmd ->
            val args = cmd.substringAfter("sys.argv[1])))' ").split(" ").drop(1)
            when (args[0]) {
                "resolve" -> machine.session?.let { resolved(it, machine.window) } ?: """{"sct":"none","why":"no-claude"}"""
                "page" -> machine.pages.getValue("${args[1]} ${args[2]}")
                "subagents" -> """{"sct":"subagents","list":[${machine.subagents}]}"""
                else -> error(cmd)
            }
        }
        val feed = ConversationFeed("server/t5", { host -> conn.takeIf { host == "server" && up() } }, backgroundScope)
        feed.start()
        runCurrent()
        return conn to feed
    }

    private fun ConversationFeed.texts() = view.value.items.map { (it as ChatItem.User).text }

    @Test
    fun `last page, then new records as written - on the owning machine, for the bare terminal`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(100, 300, user(100, "하나"), user(200, "둘"))))
        val (conn, feed) = rig(m)
        assertEquals(FeedPhase.LIVE, feed.view.value.phase)
        assertTrue(conn.execs.first().endsWith(" resolve t5"))
        val follow = conn.streams.single()
        assertTrue(" follow 42 $sidA 300;" in follow.command, follow.command)
        follow.say(user(300, "셋"))
        runCurrent()
        assertEquals(listOf("하나", "둘", "셋"), feed.texts())
        assertTrue(feed.view.value.hasOlder)
        assertEquals("/home/user/project/beta", feed.view.value.cwd)
    }

    @Test
    fun `a session of any system that the phone knows has its conversation read (D264)`() = runTest {
        val conn = FakeSsh().Conn("server").apply { reply = { if (" resolve " in it) resolved(sidA, null) else if (" page " in it) page(0, 90, user(0, "하나")) else """{"sct":"subagents","list":[]}""" } }
        fun FeedStore.read() = get("server/o.1", null) { conn }.also { it.start(); runCurrent() }
        val knows = FeedStore(backgroundScope, disk = null, systems = SessionSystems(listOf(HcSystem, WholeRecords("other", "o"))))
        assertEquals(FeedPhase.LIVE to listOf("하나"), knows.read().let { it.view.value.phase to it.texts() })
        assertTrue(conn.execs.first().endsWith(" resolve o.1"))
        conn.execs.clear()
        assertEquals(FeedPhase.OFFLINE to 0, FeedStore(backgroundScope, disk = null).read().view.value.phase to conn.execs.size, "nobody knows how to ask there")
    }

    @Test
    fun `a subagent that begins or ends while the conversation is open shows, without asking for the list at every line`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "하나"))))
        val (conn, feed) = rig(m)
        fun asked() = conn.execs.count { " subagents " in it }
        fun shown() = feed.view.value.subagents.map { it.agentId to it.finished }
        fun call(offset: Long, id: String, tool: String) = """{"sctOffset":$offset,"type":"assistant","message":{"id":"m$offset","content":[{"type":"tool_use","id":"$id","name":"$tool","input":{"description":"look"}}]}}"""
        fun result(offset: Long, id: String) = """{"sctOffset":$offset,"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"$id","content":"done"}]}}"""
        fun agent(id: String, finished: Boolean) = """{"agentId":"$id","description":"look","agentType":"Explore","finished":$finished}"""
        val follow = conn.streams.single()
        assertEquals(1 to emptyList(), asked() to shown())

        follow.say(call(100, "toolu_1", "Agent")); runCurrent()
        assertEquals(1, asked(), "its file is not there yet")
        m.subagents = agent("a1", finished = false)
        advanceTimeBy(1_001); runCurrent()
        assertEquals(2 to listOf("a1" to false), asked() to shown())

        follow.say(call(200, "toolu_2", "Bash")); follow.say(result(300, "toolu_2")); follow.say(user(400, "둘"))
        advanceTimeBy(5_000); runCurrent()
        assertEquals(2, asked(), "nothing about a subagent")

        m.subagents = agent("a1", finished = true)
        follow.say(result(500, "toolu_1")); advanceTimeBy(1_001); runCurrent()
        assertEquals(3 to listOf("a1" to true), asked() to shown())

        // One that ran beside the conversation: a notice tells of its end.
        m.subagents = agent("a1", finished = true) + "," + agent("a2", finished = true)
        follow.say(user(600, "<task-notification>\\n<status>completed</status>\\n<summary>Agent done</summary>\\n</task-notification>")); advanceTimeBy(1_001); runCurrent()
        assertEquals(4 to listOf("a1" to true, "a2" to true), asked() to shown())
    }

    @Test
    fun `the auto-compact window - what the machine sets, or nothing set (D191)`() = runTest {
        val set = rig(Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "하나"))), window = 1_000_000)).second
        assertEquals(CompactWindow(1_000_000), set.view.value.compactWindow)
        val unset = rig(Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "하나"))))).second
        assertEquals(CompactWindow(), unset.view.value.compactWindow)
    }

    @Test
    fun `older pages join in front, and there are no more at offset 0`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(100, 200, user(100, "둘")), "$sidA 100" to page(0, 100, user(0, "하나"))))
        val (_, feed) = rig(m)
        feed.loadOlder()
        runCurrent()
        assertEquals(listOf("하나", "둘"), feed.texts())
        assertFalse(feed.view.value.hasOlder)
    }

    @Test
    fun `a last page of only tool calls goes back by itself until words show (2026-12-03)`() = runTest {
        fun tool(offset: Long) = """{"sctOffset":$offset,"type":"assistant","message":{"id":"m$offset","content":[{"type":"tool_use","id":"u$offset","name":"Read","input":{}}]}}"""
        val m = Machine(sidA, mutableMapOf(
            "$sidA -1" to page(200, 300, tool(200)),
            "$sidA 200" to page(100, 200, tool(100)),
            "$sidA 100" to page(0, 100, user(0, "기획서 검사해 줘")),
        ))
        val (_, feed) = rig(m)
        val items = feed.view.value.items
        assertEquals("기획서 검사해 줘", (items.first() as ChatItem.User).text)
        assertFalse(feed.view.value.hasOlder)
    }

    @Test
    fun `clear - the follower reports a move, the new transcript replaces the old at once`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "옛 대화")), "$sidB -1" to page(0, 50, user(0, "새 대화"))))
        val (conn, feed) = rig(m)
        m.session = sidB
        conn.streams.single().say("""{"sct":"switch","why":"session"}""")
        runCurrent()
        assertEquals(listOf("새 대화"), feed.texts())
        assertTrue(" follow 42 $sidB 50;" in conn.streams.last().command)
    }

    @Test
    fun `a dropped stream - reconnect keeps what joins, counts unreadable lines once`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "하나"))))
        val (conn, feed) = rig(m)
        conn.streams.single().say("""{"sctOffset":100,"type":"brand-new"}""", user(150, "둘"))
        runCurrent()
        conn.streams.single().drop()
        m.pages["$sidA -1"] = page(100, 250, """{"sctOffset":100,"type":"brand-new"}""", user(150, "둘"), user(200, "셋"))
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(listOf("하나", "둘", "셋"), feed.texts())
        assertEquals(1, feed.view.value.unreadable)
    }

    @Test
    fun `no claude in the terminal - says so and looks again later`() = runTest {
        val m = Machine(null, mutableMapOf("$sidA -1" to page(0, 10, user(0, "왔다"))))
        val (conn, feed) = rig(m)
        assertEquals(FeedPhase.NO_CONVERSATION, feed.view.value.phase)
        assertEquals("no-claude", feed.view.value.why)
        m.session = sidA
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(listOf("왔다"), feed.texts())
        assertEquals(2, conn.execs.count { it.endsWith(" resolve t5") })
    }

    @Test
    fun `the machine cannot tell which conversation it is - what is shown stays, and it is asked again soon`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "하나"))))
        val (conn, feed) = rig(m)
        val knows = conn.reply
        conn.reply = { cmd -> if (cmd.endsWith(" resolve t5")) """{"state":"unavailable"}""" else knows(cmd) }
        conn.streams.single().say("""{"sct":"switch","why":"session"}""")
        runCurrent()
        assertEquals(FeedPhase.OFFLINE to listOf("하나"), feed.view.value.phase to feed.texts())
        conn.reply = knows
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(FeedPhase.LIVE to listOf("하나"), feed.view.value.phase to feed.texts())
    }

    @Test
    fun `a conversation that is about to begin - says so, and is looked for every second and at each step of the session`() = runTest {
        val m = Machine(null, mutableMapOf("$sidA -1" to page(0, 10, user(0, "왔다"))))
        val (conn, feed) = rig(m)
        fun looks() = conn.execs.count { it.endsWith(" resolve t5") }
        fun shown() = feed.view.value.phase to feed.view.value.why
        assertEquals(1 to (FeedPhase.NO_CONVERSATION to "no-claude"), looks() to shown())
        assertFalse(feed.began)

        var starts = true
        feed.moved { ConversationFeed.STARTING.takeIf { starts } }
        runCurrent()
        assertEquals(2 to (FeedPhase.NO_CONVERSATION to ConversationFeed.STARTING), looks() to shown(), "at once, not after ten seconds")
        advanceTimeBy(5_001); runCurrent()
        assertEquals(7, looks())
        // Nothing has come of it: then the machine's own word holds, and the looks are rare again.
        starts = false
        advanceTimeBy(1_000); runCurrent()
        assertEquals(8 to (FeedPhase.NO_CONVERSATION to "no-claude"), looks() to shown())
        advanceTimeBy(9_000); runCurrent()
        assertEquals(8, looks())

        m.session = sidA
        feed.moved { null }
        runCurrent()
        assertEquals(9 to listOf("왔다"), looks() to feed.texts())
        assertTrue(feed.began)
        // What the session does while its conversation is read asks for nothing.
        feed.moved { null }
        advanceTimeBy(20_000); runCurrent()
        assertEquals(9, looks())
    }

    @Test
    fun `the machine cannot tell for a while when one is about to begin - that is still said, and it is looked for as often`() = runTest {
        val (conn, feed) = rig(Machine(null))
        fun looks() = conn.execs.count { it.endsWith(" resolve t5") }
        fun shown() = feed.view.value.phase to feed.view.value.why
        feed.moved { ConversationFeed.STARTING }
        runCurrent()
        assertEquals(2 to (FeedPhase.NO_CONVERSATION to ConversationFeed.STARTING), looks() to shown())
        conn.reply = { """{"state":"unavailable"}""" }
        advanceTimeBy(3_001); runCurrent()
        assertEquals(5 to (FeedPhase.NO_CONVERSATION to ConversationFeed.STARTING), looks() to shown())
        feed.moved { ConversationFeed.STARTING }
        runCurrent()
        assertEquals(6, looks(), "at each step")
        feed.moved { null } // the phone knows no better any more
        runCurrent()
        assertEquals(7 to FeedPhase.OFFLINE, looks() to feed.view.value.phase)
    }

    @Test
    fun `one that waits for a login goes on starting, but is not looked for every second for hours`() = runTest {
        val (conn, feed) = rig(Machine(null))
        fun looks() = conn.execs.count { it.endsWith(" resolve t5") }
        feed.moved { ConversationFeed.STARTING }
        advanceTimeBy(20_001); runCurrent()
        assertEquals(22, looks())
        advanceTimeBy(60_000); runCurrent()
        assertEquals(28, looks())
        assertEquals(ConversationFeed.STARTING, feed.view.value.why)
        feed.moved { ConversationFeed.STARTING } // it has taken a step: often again
        advanceTimeBy(5_001); runCurrent()
        assertEquals(34, looks())
    }

    @Test
    fun `Claude has ended - looked for a second later, when the phone has heard of it too`() = runTest {
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(0, 100, user(0, "하나"))))
        val (conn, feed) = rig(m)
        var inFront = true
        feed.moved { ConversationFeed.STARTING.takeIf { inFront } }
        m.session = null
        conn.streams.single().say("""{"sct":"gone"}""")
        advanceTimeBy(500)
        inFront = false
        advanceTimeBy(501); runCurrent()
        assertEquals(FeedPhase.NO_CONVERSATION to "no-claude", feed.view.value.phase to feed.view.value.why)
        assertEquals(2, conn.execs.count { it.endsWith(" resolve t5") })
    }

    @Test
    fun `machine down - fetching while the link comes up, offline after a while, live once it is back`() = runTest {
        var up = false
        val m = Machine(sidA, mutableMapOf("$sidA -1" to page(0, 10, user(0, "하나"))))
        val (_, feed) = rig(m) { up }
        assertEquals(FeedPhase.LOADING, feed.view.value.phase) // back from the background: the link takes a moment
        advanceTimeBy(12_001)
        runCurrent()
        assertEquals(FeedPhase.OFFLINE, feed.view.value.phase)
        up = true
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(FeedPhase.LIVE, feed.view.value.phase)
    }
}
