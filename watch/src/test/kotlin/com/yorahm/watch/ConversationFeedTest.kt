package com.yorahm.watch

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
    private class Machine(var session: String?, val pages: MutableMap<String, String> = mutableMapOf(), val window: Long? = null)

    private fun TestScope.rig(machine: Machine, up: () -> Boolean = { true }): Pair<FakeSsh.Conn, ConversationFeed> {
        val ssh = FakeSsh()
        val conn = ssh.Conn("server")
        conn.reply = { cmd ->
            val args = cmd.substringAfter("sys.argv[1]))' ").split(" ").drop(1)
            when (args[0]) {
                "resolve" -> machine.session?.let { resolved(it, machine.window) } ?: """{"sct":"none","why":"no-claude"}"""
                "page" -> machine.pages.getValue("${args[1]} ${args[2]}")
                "subagents" -> """{"sct":"subagents","list":[]}"""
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
        assertTrue(" follow 42 $sidA 300 " in follow.command, follow.command)
        follow.say(user(300, "셋"))
        runCurrent()
        assertEquals(listOf("하나", "둘", "셋"), feed.texts())
        assertTrue(feed.view.value.hasOlder)
        assertEquals("/home/user/project/beta", feed.view.value.cwd)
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
        assertTrue(" follow 42 $sidB 50 " in conn.streams.last().command)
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
