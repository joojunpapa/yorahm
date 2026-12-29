package com.yorahm.watch

import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.CodexTranscript.Limit
import com.yorahm.core.transcript.CodexTranscript.UsageReport
import com.yorahm.core.transcript.TranscriptPage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** The rules hold for Codex and for Antigravity alike, on the pages as their machine sends them; then what each has of its own. */
@OptIn(ExperimentalCoroutinesApi::class)
class PagedConversationTest {
    private val sid = "01234567-89ab-7cde-8f01-23456789abcd"
    private val other = "fedcba98-7654-7321-8fed-cba987654321"

    private inner class Rig(make: (String, SessionControl) -> PagedConversation<*>, val command: (known: String?, start: Long, end: Long) -> String) {
        val machine = FakeSsh().Conn("server")
        var up = true
        val talk = make("server/t5", SessionControl({ machine.takeIf { up } }))
        val state get() = talk.state.value
        val words get() = state.view.items.map { (it as ChatItem.Assistant).text }

        /** One page more, answered with [reply], and what was asked for it. */
        suspend fun page(reply: String, older: Boolean = false): String {
            machine.reply = { reply }
            machine.execs.clear()
            talk.update(older)
            return asked()
        }
        /** known, start and end of each page that was asked for: `-` = none known, -1 = from the end. */
        fun asked() = machine.execs.joinToString { it.substringAfter("sys.argv[1])))' ").split(" ").drop(3).joinToString(" ") }
    }
    private val codex get() = Rig({ a, c -> PagedConversation.codex(a, c) }) { known, start, end -> CodexTranscript.page("t5", known, start, end) }
    private val agy get() = Rig({ a, c -> PagedConversation.agy(a, c) }) { known, start, end -> AgyTranscript.page("t5", known, start, end) }
    private fun both(rule: suspend TestScope.(Rig) -> Unit) = runTest { for (rig in listOf(codex, agy)) rule(rig) }

    private fun ready(from: Long, to: Long, vararg rows: String, id: String = sid, more: String = "") =
        """{"state":"ready","id":"$id","from":$from,"to":$to$more,"rows":[${rows.joinToString(",")}]}"""
    private fun says(offset: Long, text: String, more: String = "") = """{"offset":$offset,"kind":"assistant","id":"m$offset","text":"$text"$more}"""
    private val anew = ""","reset":true"""

    @Test
    fun `the newest page, then what has come since, then the one before it`() = both { rig ->
        assertEquals("- -1 -1", rig.page(ready(100, 200, says(100, "two"), says(150, "three"), more = anew)))
        assertEquals(rig.command(null, -1, -1), rig.machine.execs.single(), "its own reader, for the bare terminal")
        assertEquals("$sid 200 -1", rig.page(ready(200, 260, says(200, "four"))))
        assertEquals(true, rig.state.view.hasOlder)
        assertEquals("$sid -1 100", rig.page(ready(0, 100, says(10, "one")), older = true))
        assertEquals(rig.command(sid, -1, 100), rig.machine.execs.single())
        assertEquals(listOf("one", "two", "three", "four") to FeedPhase.LIVE, rig.words to rig.state.view.phase)
        assertEquals("$sid 260 -1", rig.page(ready(260, 260)), "an older page does not move the end")
        assertEquals("" to false, rig.page(ready(0, 0), older = true) to rig.state.view.hasOlder, "nothing before the beginning")
    }

    @Test
    fun `when nobody knows the words stay, when there is no conversation they go (D261)`() = both { rig ->
        rig.page(ready(100, 200, says(100, "one"), more = anew))
        for (silent in listOf("""{"state":"unavailable"}""", "", "Traceback (most recent call last):")) {
            assertEquals("$sid 200 -1", rig.page(silent))
            assertEquals(Triple(FeedPhase.OFFLINE, listOf("one"), true), Triple(rig.state.view.phase, rig.words, rig.state.view.hasOlder), silent)
            rig.page(ready(200, 200))
            assertEquals(FeedPhase.LIVE to listOf("one"), rig.state.view.phase to rig.words, "back, with nothing new")
        }
        rig.up = false
        assertEquals("", rig.page(""), "the machine is not connected")
        assertEquals(FeedPhase.OFFLINE to listOf("one"), rig.state.view.phase to rig.words)
        rig.page("", older = true)
        assertEquals(false, rig.state.view.loadingOlder)
        rig.up = true
        assertEquals("$sid -1 100", rig.page("""{"state":"unavailable"}""", older = true))
        assertEquals(listOf("one") to false, rig.words to rig.state.view.loadingOlder)
        rig.page("""{"state":"empty"}""")
        assertEquals(PagedConversation.State(ConversationView(phase = FeedPhase.LIVE)), rig.state)
        assertEquals("", rig.page(ready(0, 9), older = true), "nothing before a conversation that is not there")
        assertEquals("- -1 -1", rig.page(ready(0, 9, says(0, "new"), more = anew)), "read from the beginning")
    }

    @Test
    fun `before the first answer it is loading, not an empty conversation`() = both { rig ->
        assertEquals(FeedPhase.LOADING, rig.state.view.phase)
        assertEquals("" to FeedPhase.LOADING, rig.page(ready(0, 9), older = true) to rig.state.view.phase)
        rig.page("")
        assertEquals(FeedPhase.OFFLINE, rig.state.view.phase)
    }

    @Test
    fun `another conversation, or the same one begun anew, takes the place of what was there`() = both { rig ->
        rig.page(ready(100, 200, says(100, "one"), more = anew))
        rig.page(ready(40, 60, says(40, "two"), id = other, more = anew))
        assertEquals(listOf("two"), rig.words)
        assertEquals("$other -1 40", rig.page(ready(0, 40, says(5, "before two"), id = other), older = true))
        rig.page(ready(0, 30, says(0, "three"), id = other, more = anew))
        assertEquals(listOf("three") to false, rig.words to rig.state.view.hasOlder)
        rig.page(ready(0, 0, id = other, more = anew))
        assertEquals(emptyList<String>() to "$other 0 -1", rig.words to rig.page(ready(0, 0, id = other)), "emptied, and gone on from there")
        assertEquals("$other 0 -1", rig.page(ready(20, 90, says(20, "four"))), "without being told that it is another one")
        assertEquals(listOf("four") to "$sid 90 -1", rig.words to rig.page(ready(90, 90)))
    }

    @Test
    fun `nothing new, or nothing to show, leaves the list the very same one - it would be drawn again every time`() = both { rig ->
        val seen = mutableListOf<PagedConversation.State>()
        backgroundScope.launch { rig.talk.state.collect { seen += it } }
        rig.page(ready(0, 200, says(100, "one"), more = anew)); runCurrent()
        val shown = rig.state
        seen.clear()
        repeat(3) { rig.page(ready(200, 200)); runCurrent() }
        assertSame(shown, rig.state)
        assertEquals(emptyList(), seen)
        rig.page(ready(200, 300, """{"offset":200,"kind":"usage","tokens":25,"window":100}""")); runCurrent()
        assertSame(shown.view, rig.state.view)
        assertEquals("$sid 300 -1", rig.page(ready(300, 300)), "it goes on behind them all the same")
        rig.page(ready(300, 400, says(300, "two")))
        assertEquals(listOf("one", "two"), rig.words)
    }

    @Test
    fun `a page without anything new is not worked through again`() = runTest {
        val pages = ArrayDeque(listOf(TranscriptPage(state = "ready", id = sid, to = 9, reset = true, rows = listOf(4)), TranscriptPage(state = "ready", id = sid, from = 9, to = 9), TranscriptPage("unavailable"), TranscriptPage(state = "ready", id = sid, from = 9, to = 9)))
        var drawn = 0
        val talk = PagedConversation<Int>({ _, _, _ -> pages.removeFirst() }, naturalOrder()) { drawn++; PagedConversation.State() }
        val counts = List(4) { talk.update(); drawn to talk.state.value.view.phase }
        assertEquals(listOf(1 to FeedPhase.LIVE, 1 to FeedPhase.LIVE, 1 to FeedPhase.OFFLINE, 2 to FeedPhase.LIVE), counts)
    }

    @Test
    fun `a row that comes again takes the place of the one before`() = both { rig ->
        rig.page(ready(0, 200, says(100, "one"), says(150, "tw"), more = anew))
        rig.page(ready(150, 300, says(150, "two")))
        assertEquals(listOf("one", "two"), rig.words)
    }

    @Test
    fun `a line wider than a page gives no rows and a place to go on from, or none at all`() = both { rig ->
        rig.page(ready(500, 600, says(500, "end"), more = anew))
        assertEquals("$sid -1 500", rig.page(ready(300, 500), older = true))
        assertEquals("$sid -1 300" to false, rig.page(ready(300, 300), older = true) to rig.state.view.hasOlder)
        assertEquals("", rig.page(ready(0, 9), older = true))
    }

    @Test
    fun `an older page waits for the one that is on its way, and shows that it is coming`() = both { rig ->
        rig.machine.answerMs = 400
        rig.machine.reply = { if (rig.machine.execs.size == 1) ready(100, 200, says(100, "two"), more = anew) else ready(0, 100, says(0, "one")) }
        launch { rig.talk.update() }
        runCurrent()
        launch { rig.talk.update(older = true) }
        advanceTimeBy(399)
        assertEquals("- -1 -1", rig.asked())
        advanceTimeBy(2)
        assertEquals("- -1 -1, $sid -1 100", rig.asked())
        assertEquals(listOf("two") to true, rig.words to rig.state.view.loadingOlder)
        advanceTimeBy(400)
        assertEquals(listOf("one", "two") to false, rig.words to rig.state.view.loadingOlder)
    }

    @Test
    fun `followed every second and a half, on through a silence, until it is cancelled`() = both { rig ->
        val start = currentTime
        val asked = mutableListOf<Long>()
        rig.machine.reply = { asked += currentTime - start; if (asked.size == 2) "" else ready(100, 200, says(100, "one"), more = anew) }
        val reading = launch { rig.talk.follow() }
        advanceTimeBy(1_501)
        assertEquals(FeedPhase.OFFLINE, rig.state.view.phase)
        advanceTimeBy(3_000)
        assertEquals(listOf(0L, 1_500, 3_000, 4_500) to FeedPhase.LIVE, asked to rig.state.view.phase)
        assertEquals(true, rig.state.view.hasOlder, "there is more before it, which nobody has asked for")
        reading.cancel()
        advanceTimeBy(60_000)
        assertEquals(4, asked.size)
    }

    @Test
    fun `a newest page with nothing to show brings the one before it along`() = both { rig ->
        rig.machine.reply = { if (it.endsWith(" -1 100")) ready(0, 100, says(0, "one")) else ready(100, 200, """{"offset":100,"kind":"settings","model":"m"}""", more = anew) }
        val reading = launch { rig.talk.follow() }
        runCurrent()
        assertEquals("- -1 -1, $sid -1 100", rig.asked())
        assertEquals(listOf("one") to "m", rig.words to rig.state.view.model)
        reading.cancel()
    }

    @Test
    fun `Codex - the model, the room in the context and the limits are the last ones it wrote down`() = runTest {
        val rig = codex
        val five = """[{"used_percent":12.5,"window_minutes":300,"resets_at":9000}]"""
        rig.page(ready(0, 100,
            """{"offset":0,"kind":"settings","model":"gpt-6","effort":"low"}""", says(1, "one"),
            """{"offset":2,"kind":"usage","tokens":250,"window":1000,"at":"2026-12-24T00:00:00Z","limits":$five}""", more = anew))
        val limits = UsageReport("2026-12-24T00:00:00Z", listOf(Limit(12.5, 300, 9000)))
        assertEquals(listOf<Any?>("gpt-6", "low", 75, limits), rig.state.run { listOf(view.model, view.effort, contextLeft, usage) })
        rig.page(ready(100, 200, """{"offset":100,"kind":"settings","effort":"high"}""", """{"offset":101,"kind":"usage","tokens":600,"window":1000}""", """{"offset":102,"kind":"usage","tokens":9,"window":0}""", """{"offset":103,"kind":"usage","window":10}"""))
        assertEquals(listOf<Any?>("gpt-6", "high", 40, limits), rig.state.run { listOf(view.model, view.effort, contextLeft, usage) }, "a count needs its room, and the room its count")
        rig.page(ready(200, 300, """{"offset":200,"kind":"usage","tokens":2000,"window":1000}"""))
        assertEquals(0, rig.state.contextLeft, "more than there is room for")
        rig.page("""{"state":"unavailable"}""")
        assertEquals(0 to limits, rig.state.contextLeft to rig.state.usage)
        rig.page("""{"state":"empty"}""")
        assertEquals(null to null, rig.state.contextLeft to rig.state.usage)
    }

    @Test
    fun `Codex behind a shared server - the person says which conversation it is, and that is kept (D201)`() = runTest {
        val rig = codex
        fun link() = rig.state.needsLink to rig.state.linked
        rig.page("""{"state":"unlinked"}""")
        assertEquals((true to false) to FeedPhase.LIVE, link() to rig.state.view.phase)
        rig.page(ready(0, 9, says(0, "one"), more = """$anew,"linked":true"""))
        assertEquals(false to true, link())
        rig.page(ready(9, 9))
        assertEquals((false to false) to listOf("one"), link() to rig.words, "told with every page, also one without rows")
        rig.page(ready(9, 9, more = ""","linked":true"""))
        rig.page("""{"state":"unavailable"}""")
        assertEquals((false to true) to listOf("one"), link() to rig.words)
        rig.page("""{"state":"unlinked"}""")
        assertEquals((true to false) to emptyList<String>(), link() to rig.words)
        rig.page(ready(9, 9))
        assertEquals(false to false, link(), "found all the same, with nothing in it yet")
        rig.page("""{"state":"unlinked"}""")
        rig.page("""{"state":"empty"}""")
        assertEquals(false to false, link())
    }

    @Test
    fun `Antigravity - one line of its record is several rows, which stay apart and in their order`() = runTest {
        val rig = agy
        rig.page(ready(0, 100, says(7, "second", ""","part":1,"model":"gemini-4-neon-high","effort":"high","tokens":900"""), """{"offset":7,"part":0,"kind":"thinking","id":"7","text":"first","model":"gemini-4-carbon-low","effort":"low"}""", more = anew))
        rig.page(ready(100, 200, """{"offset":7,"part":2,"kind":"assistant","id":"third","text":"third"}"""))
        assertEquals(listOf("second", "third"), rig.state.view.items.filterIsInstance<ChatItem.Assistant>().map { it.text })
        assertEquals(listOf("tools", "answer", "answer"), rig.state.view.items.map { if (it is ChatItem.Tools) "tools" else "answer" })
        assertEquals(3, rig.state.view.items.distinctBy { it.key }.size, "two rows of the list with one key end the app (D236)")
        assertEquals(listOf<Any?>("gemini-4-neon-high", "high", null, null), rig.state.run { listOf(view.model, view.effort, contextLeft, usage) }, "the sizes of its rows do not say how much room there is")
    }

    @Test
    fun `Antigravity - the room that is left is the page's, also of one with nothing new, and it stays over an older page`() = runTest {
        val rig = agy
        rig.page(ready(100, 200, says(100, "two"), more = """$anew,"left":57"""))
        assertEquals(57, rig.state.contextLeft)
        rig.page(ready(200, 200, more = ""","left":41"""))
        assertEquals(41, rig.state.contextLeft)
        rig.page(ready(0, 100, says(0, "one")), older = true)
        assertEquals(listOf("one", "two") to 41, rig.words to rig.state.contextLeft)
        rig.page(ready(200, 300, says(200, "three")))
        assertEquals(41, rig.state.contextLeft, "it did not say, which is no news")
        rig.page(ready(0, 50, says(0, "another conversation"), more = anew))
        assertEquals(null, rig.state.contextLeft)
    }
}
