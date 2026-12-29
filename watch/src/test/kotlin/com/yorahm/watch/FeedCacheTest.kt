package com.yorahm.watch

import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.TranscriptShape
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** D148: a conversation comes back as it was — from memory after a moment away, from disk after a restart. */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedCacheTest {
    private val sidA = "aaaaaaaa-2222-3333-4444-555555555555"
    private val sidB = "bbbbbbbb-2222-3333-4444-555555555555"
    private fun resolved(sid: String) = """{"sct":"resolved","pid":42,"sessionId":"$sid","cwd":"/w","exists":true}"""
    private fun page(from: Long, to: Long, vararg records: String) = (listOf("""{"sct":"page","from":$from,"to":$to,"size":$to}""") + records).joinToString("\n")
    private fun user(offset: Long, text: String) = """{"sctOffset":$offset,"type":"user","message":{"content":"$text"}}"""
    private fun ConversationFeed.texts() = view.value.items.map { (it as ChatItem.User).text }

    /** A machine that answers once [up] says so. */
    private fun machine(session: () -> String, pages: Map<String, String>, up: () -> Boolean): suspend (String) -> com.yorahm.ssh.SshConnection? {
        val conn = FakeSsh().Conn("server")
        conn.reply = { cmd ->
            val args = cmd.substringAfter("sys.argv[1])))' ").split(" ").drop(1)
            when (args[0]) {
                "resolve" -> resolved(session())
                "page" -> pages.getValue("${args[1]} ${args[2]}")
                "subagents" -> """{"sct":"subagents","list":[]}"""
                else -> error(cmd)
            }
        }
        return { host -> conn.takeIf { host == "server" && up() } }
    }

    private fun folder() = Files.createTempDirectory(folders, "feed").toFile()
    private fun disk() = FeedDisk(folder())

    @Test
    fun `disk - a conversation round-trips, keeps only its newest lines and says from where older ones are`() {
        val d = FeedDisk(folder(), perFeedBytes = 200)
        val lines = (0 until 5).map { user(it * 100L, "줄$it") }
        d.save("server/t5#", FeedSnapshot(sidA, "/w", 0, lines), nowMs = 1)
        assertEquals(FeedSnapshot(sidA, "/w", 0, lines), d.load("server/t5#", nowMs = 2))
        assertNull(d.load("server/t6#", nowMs = 2))
    }

    @Test
    fun `disk - past the total size or unopened for a week a file goes, least recently opened first`() {
        val dir = folder()
        val d = FeedDisk(dir, totalBytes = 450, maxAgeMs = 7 * 24 * 3600_000L) // each file ≈ 200 bytes: two fit
        val day = 24 * 3600_000L
        val lines = listOf("x".repeat(150))
        d.save("a#", FeedSnapshot(sidA, null, 0, lines), nowMs = 1 * day)
        d.save("b#", FeedSnapshot(sidA, null, 0, lines), nowMs = 2 * day)
        d.load("a#", nowMs = 3 * day) // opened: newest now
        d.save("c#", FeedSnapshot(sidA, null, 0, lines), nowMs = 4 * day) // three files > 450 bytes: b, least recently opened, goes
        assertTrue(d.load("a#", 5 * day) != null && d.load("c#", 5 * day) != null)
        assertNull(d.load("b#", 5 * day))
        d.trim(nowMs = 20 * day) // a week unopened: all go
        assertEquals(0, dir.listFiles { f -> f.name.endsWith(".feed") }!!.size)
    }

    @Test
    fun `seeded from the cache - the words show before the machine answers, then the last page joins them`() = runTest {
        var up = false
        val pages = mapOf("$sidA -1" to page(100, 300, user(100, "하나"), user(200, "둘")))
        val feed = ConversationFeed("server/t5", machine({ sidA }, pages, { up }), backgroundScope, retryMs = 1_000,
            preload = { FeedSnapshot(sidA, "/w", 0, listOf(user(0, "영"), user(100, "하나"))) })
        feed.start()
        runCurrent()
        assertEquals(listOf("영", "하나"), feed.texts())
        assertEquals(FeedPhase.LOADING, feed.view.value.phase) // the link coming up: fetching, not offline
        up = true
        testScheduler.advanceTimeBy(1_500); runCurrent()
        assertEquals(listOf("영", "하나", "둘"), feed.texts())
        assertEquals(FeedPhase.LIVE, feed.view.value.phase)
    }

    @Test
    fun `seeded from the cache - what came before that is there too once the machine has answered, on a screen with nothing to scroll`() = runTest {
        var up = false
        val pages = mapOf("$sidA -1" to page(100, 300, user(100, "one"), user(200, "two")), "$sidA 100" to page(0, 100, user(0, "zero")))
        val feed = ConversationFeed("server/t5", machine({ sidA }, pages, { up }), backgroundScope, retryMs = 1_000,
            preload = { FeedSnapshot(sidA, "/w", 100, listOf(user(100, "one"))) })
        // Such a screen asks when it hears that there is something older, and not again until that has changed.
        backgroundScope.launch { feed.view.map { it.hasOlder && !it.loadingOlder }.distinctUntilChanged().collect { if (it) feed.loadOlder() } }
        feed.start()
        runCurrent()
        assertEquals(listOf("one"), feed.texts())
        up = true
        testScheduler.advanceTimeBy(1_500); runCurrent()
        assertEquals(listOf("zero", "one", "two") to false, feed.texts() to feed.view.value.hasOlder)
    }

    @Test
    fun `seeded from an old session - a cleared or restarted Claude replaces it`() = runTest {
        val pages = mapOf("$sidB -1" to page(0, 50, user(0, "새 대화")))
        val feed = ConversationFeed("server/t5", machine({ sidB }, pages, { true }), backgroundScope,
            preload = { FeedSnapshot(sidA, "/w", 0, listOf(user(0, "옛 대화"))) })
        feed.start()
        runCurrent()
        assertEquals(listOf("새 대화"), feed.texts())
    }

    @Test
    fun `an unreadable line is kept too - counted again from the cache, read again by a newer parser (2026-12-04)`() = runTest {
        val odd = """{"sctOffset":100,"type":"brand-new"}"""
        val first = ConversationFeed("server/t5", machine({ sidA }, mapOf("$sidA -1" to page(0, 300, user(0, "영"), odd, user(200, "둘"))), { true }), backgroundScope)
        first.start(); runCurrent()
        assertEquals(1, first.view.value.unreadable)
        val kept = first.snapshot(1 shl 20)!!
        assertTrue(odd in kept.lines)
        // Reopened later: the machine's last page starts past that line, so only the cache can still count it.
        val pages = mapOf("$sidA -1" to page(200, 400, user(200, "둘"), user(300, "셋")))
        val again = ConversationFeed("server/t5", machine({ sidA }, pages, { true }), backgroundScope, preload = { kept })
        again.start(); runCurrent()
        assertEquals(listOf("영", "둘", "셋"), again.texts())
        assertEquals(1, again.view.value.unreadable)
    }

    @Test
    fun `odd lines - unreadable, a block left out, words salvaged - counted, listed with why, and back from the cache (D157)`() = runTest {
        val unreadable = """{"sctOffset":100,"type":"brand-new"}"""
        val unknownBlock = """{"sctOffset":200,"type":"user","message":{"content":[{"type":"text","text":"투표"},{"type":"poll"}]}}"""
        val salvaged = """{"sctOffset":300,"type":"user","message":{"content":{"type":"text","text":"살린 말"}}}"""
        val pages = mapOf("$sidA -1" to page(0, 400, user(0, "영"), unreadable, unknownBlock, salvaged))
        val feed = ConversationFeed("server/t5", machine({ sidA }, pages, { true }), backgroundScope)
        feed.start(); runCurrent()
        assertEquals(3, feed.view.value.unreadable)
        assertEquals(listOf("영", "투표", "살린 말"), feed.texts())
        assertTrue((feed.view.value.items.last() as ChatItem.User).changed)
        val why = { f: ConversationFeed -> kotlinx.coroutines.runBlocking { f.oddLines() }.map { (raw, line) -> raw to TranscriptShape.why(line) } }
        val expected = listOf(unreadable to TranscriptShape.OddWhy.Unreadable, unknownBlock to TranscriptShape.OddWhy.Skipped(1), salvaged to TranscriptShape.OddWhy.Salvaged)
        assertEquals(expected, why(feed))
        val again = ConversationFeed("server/t5", machine({ sidA }, pages, { false }), backgroundScope, preload = { feed.snapshot(1 shl 20) })
        again.start(); runCurrent()
        assertEquals(expected, why(again))
    }

    @Test
    fun `disk - a file written with another helper goes, so lines a newer helper drops stop counting (2026-12-05)`() {
        val dir = folder()
        val noise = """{"sctOffset":100,"type":"api-request-route"}"""
        FeedDisk(dir, helper = "old helper").save("server/t5#", FeedSnapshot(sidA, "/w", 0, listOf(user(0, "영"), noise)), nowMs = 1)
        assertTrue(FeedDisk(dir, helper = "old helper").load("server/t5#", nowMs = 2) != null)
        assertNull(FeedDisk(dir, helper = "new helper").load("server/t5#", nowMs = 3))
        assertTrue(dir.listFiles { f -> f.name.endsWith(".feed") }!!.isEmpty())
    }

    @Test
    fun `disk - a file from before unreadable lines were kept goes, so the machine sends those lines again`() {
        val dir = folder()
        val d = FeedDisk(dir)
        d.save("server/t5#", FeedSnapshot(sidA, "/w", 0, listOf(user(0, "영"))), nowMs = 1)
        val file = dir.listFiles { f -> f.name.endsWith(".feed") }!!.single()
        file.writeText(file.readText().replaceFirst("sct-feed-2", "sct-feed-1"))
        assertNull(d.load("server/t5#", nowMs = 2))
        assertTrue(!file.exists())
    }

    @Test
    fun `store - the same reader comes back, the eleventh pushes the oldest to disk, and a restart reads it back`() = runTest {
        val d = disk()
        val pages = mapOf("$sidA -1" to page(0, 100, user(0, "하나")))
        val conn = machine({ sidA }, pages, { true })
        val store = FeedStore(backgroundScope, d, keep = 2, clock = { 1 })
        val first = store.get("server/t5", null, conn)
        first.start(); runCurrent()
        assertSame(first, store.get("server/t5", null, conn))
        store.get("server/t6", null, conn)
        store.get("server/t7", null, conn) // t5 is pushed out: written to disk
        runCurrent()
        val restarted = FeedStore(backgroundScope, d, keep = 2, clock = { 2 })
        val again = restarted.get("server/t5", null, machine({ sidA }, pages, { false }))
        again.start(); runCurrent()
        assertEquals(listOf("하나"), again.texts())
    }

    @Test
    fun `store - leaving a conversation stops it and writes it, opening again carries on from what it held`() = runTest {
        val d = disk()
        val pages = mapOf("$sidA -1" to page(0, 100, user(0, "하나")))
        val store = FeedStore(backgroundScope, d, clock = { 1 })
        val conn = machine({ sidA }, pages, { true })
        val feed = store.get("server/t5", null, conn)
        store.follow(feed, conn); runCurrent()
        store.release(feed, "server/t5", null); runCurrent()
        assertEquals(listOf("하나"), feed.texts()) // still held: shown at once on return
        store.follow(feed, conn); runCurrent()
        assertEquals(listOf("하나"), feed.texts())
        assertTrue(d.load("server/t5#", 3) != null)
    }

    @Test
    fun `store - one that stands in two places is read until both have let it go, and is not pushed out meanwhile`() = runTest {
        // A desk with the same session in two workspaces: the pane that comes asks before the one that goes has let go. It stood still then.
        val ssh = FakeSsh().Conn("server")
        ssh.reply = { command ->
            when (command.substringAfter("sys.argv[1])))' ").split(" ")[1]) {
                "resolve" -> """{"sct":"resolved","pid":42,"sessionId":"$sidA","cwd":"/w","exists":true,"window":{"all":null,"models":{}}}"""
                "page" -> page(0, 100, user(0, "하나"))
                else -> """{"sct":"subagents","list":[]}"""
            }
        }
        val conn: suspend (String) -> com.yorahm.ssh.SshConnection? = { ssh }
        val store = FeedStore(backgroundScope, disk = null, keep = 1, clock = { 1 })
        val feed = store.get("server/t5", null, conn)
        store.follow(feed, conn); store.follow(feed, conn); runCurrent()
        store.release(feed, "server/t5", null); runCurrent()
        ssh.streams.single().say(user(100, "둘")); runCurrent()
        assertEquals(listOf("하나", "둘"), feed.texts(), "the one that stayed still gets what comes")

        store.get("server/t6", null, conn)
        assertSame(feed, store.get("server/t5", null, conn), "only one is kept, but this one is on the screen")
        store.release(feed, "server/t5", null); runCurrent()
        ssh.streams.single().say(user(200, "셋")); runCurrent()
        assertEquals(listOf("하나", "둘"), feed.texts(), "nobody looks at it any more")
        store.get("server/t7", null, conn)
        assertTrue(feed !== store.get("server/t5", null, conn))
    }

    private companion object {
        /** All of a run's, gone when it is over: /tmp is memory on many machines. */
        val folders: Path by lazy { Files.createTempDirectory("sct-feeds").also { root -> Runtime.getRuntime().addShutdownHook(Thread { root.toFile().deleteRecursively() }) } }
    }
}
