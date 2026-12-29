package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SlashCommands
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.state.Session
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What reaches Claude Code's machine for each thing the screen wants of it, and what does not. */
@OptIn(ExperimentalCoroutinesApi::class)
class ClaudeConversationTest {
    private val sid = "aaaaaaaa-2222-3333-4444-555555555555"
    private val machine = FakeSsh().Conn("server")

    /** The records of its transcript, the terminal's screen, and what the machine says to everything else. */
    private var records = listOf(user("hello"))
    private var screen = TerminalScreen("❯ ", ID)
    private var said = """{"sct":"done","ok":true}"""

    init {
        machine.reply = { command ->
            val words = args(command)
            when (words[0]) {
                "resolve" -> """{"sct":"resolved","pid":42,"sessionId":"$sid","cwd":"/w","exists":true,"window":{"all":100000,"models":{}}}"""
                "page" -> (listOf("""{"sct":"page","from":${if (words[2] == "-1") 50 else 0},"to":90,"size":90}""") + records).joinToString("\n")
                "subagents" -> """{"sct":"subagents","list":[]}"""
                "read" -> """{"sct":"done","ok":true,"text":${json(screen.text)},"dialog":"${screen.dialog}"}"""
                else -> said
            }
        }
    }

    private fun json(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    private fun user(text: String, at: Int = 50) = """{"sctOffset":$at,"type":"user","message":{"content":${json(text)}}}"""
    private fun args(command: String) = command.substringAfter("sys.argv[1])))' ").split(" ").drop(1)
    private fun plain(b64: String) = java.util.Base64.getDecoder().decode(b64).decodeToString()

    /** What was asked since the last time, the word at [text] made readable. */
    private fun asked(text: Int? = null) = machine.execs.map { args(it).mapIndexed { i, word -> if (i == text) plain(word) else word } }.also { machine.execs.clear() }

    private fun TestScope.claude(agentId: String? = null, disk: FeedDisk? = null, feeds: FeedStore = FeedStore(backgroundScope, disk, clock = { 1 })) =
        ClaudeConversation("server/t5", agentId, SessionControl({ machine }), feeds, { machine })

    /** [this] as it is while somebody looks at the conversation. */
    private fun ClaudeConversation.followed(scope: CoroutineScope): Job = scope.launch { follow() }

    private fun waiting(kind: String, msg: String, turn: Long = 4) = Session("server/t5", status = AgentStatus("claude-code", "blocked", msg, kind), turn = turn)
    private val idle = Session("server/t5", status = AgentStatus("claude-code", "idle"), turn = 4)

    /** What the card of [prompt] shows while this real screen (core test resources) stands on the terminal, read as the card reads it. */
    private suspend fun ClaudeConversation.card(prompt: Prompt, name: String): DialogView {
        screen = TerminalScreen(kept(name), ID)
        return DialogReads(prompt).read(screen()).also { assertEquals(listOf(listOf("read", "t5")), asked()) }
    }
    private fun kept(name: String) = File("../core/src/test/resources/hc/dialogs/2.1.355-120.txt").readText().substringAfter("=== $name\n").substringBefore("\n=== ")

    @Test
    fun `where a command goes - to the app's own window, nowhere, in as keys, or as words (D103, D119)`() = runTest {
        val claude = claude()
        for (text in listOf("/model", " /effort high", "/Model")) assertSame(Sending.ModelWindow, claude.send(text), text)
        for ((text, name) in listOf("/logout" to "logout", " /LOGIN now" to "login")) assertEquals(Sending.Refused(name), claude.send(text))
        val sent = listOf(
            "/clear" to listOf("command", "t5", "/clear"), " /add-dir\n" to listOf("command", "t5", "/add-dir"),
            "/compact keep the plan" to listOf("send", "t5", "/compact keep the plan"), "/caveman:caveman" to listOf("send", "t5", "/caveman:caveman"),
            " two\nlines " to listOf("send", "t5", " two\nlines "), "see /model" to listOf("send", "t5", "see /model"),
        )
        for ((text, command) in sent) {
            val sending = assertIs<Sending.ToSession>(claude.send(text), text)
            assertEquals(emptyList(), asked(), "nothing goes before the pane is free for it")
            assertTrue(sending.go().ok)
            assertEquals(listOf(command), asked(text = 2))
        }
        assertTrue(claude.sendFiles(listOf("/home/u/a.png", "/home/u/b.txt"), "look").ok)
        val (files, words) = machine.execs.single().let(::args).drop(2).map(::plain)
        assertEquals("""["/home/u/a.png","/home/u/b.txt"]""" to "look", files to words)
    }

    @Test
    fun `Allow and Deny are for a tool alone, by hc's own line for it (D18, D253)`() = runTest {
        val claude = claude()
        for ((allow, word) in listOf(true to "yes", false to "no")) {
            claude.decide(Prompt.Permission(4, "Bash: ls"), allow)
            assertEquals(listOf(listOf("permit", "t5", "4", "approve Bash: ls", word)), asked(text = 3))
        }
        said = """{"sct":"done","ok":false,"why":"not-yes","text":"1. Yes, run it","dialog":"$ID"}"""
        assertEquals(TerminalScreen("1. Yes, run it", ID), claude.decide(Prompt.Permission(4, "Workflow"), allow = true).screen, "what stands there comes back, for its own choices")
        asked()
        for (other in listOf(Prompt.Plan(4), Prompt.Question(4, null), Prompt.Other(4, "permission", "trust"), Prompt.Request(4, ID, Prompt.Request.Act.RUN, "ls"))) {
            assertEquals("changed" to false, claude.decide(other, allow = true).let { it.why to it.ok })
        }
        assertEquals(emptyList(), asked())
    }

    @Test
    fun `a question, its last page and a plan are answered with what the card shows - which dialog, and which row takes words`() = runTest {
        val claude = claude()
        val question = Prompt.Question(4, "Which color do you prefer?")
        val asks = claude.card(question, "single")
        claude.choose(question, asks, "2")
        assertEquals(listOf(listOf("choose", "t5", "4", "question", ID, "2", "3")), asked())
        val review = claude.card(question, "pair-review")
        claude.choose(question, review, "1")
        assertEquals(listOf(listOf("choose", "t5", "4", "question", ID, "1", "-")), asked(), "no row there takes words")

        // A plan is a permission to hc. Its first choice turns auto mode on, so it is never allowed, only chosen.
        val plan = Prompt.Plan(5)
        val shown = claude.card(plan, "plan")
        claude.choose(plan, shown, "2")
        assertEquals(listOf(listOf("choose", "t5", "5", "permission", ID, "2", "3")), asked())
        claude.answerText(plan, shown, " smaller\n steps ")
        assertEquals(listOf(listOf("answer_text", "t5", "5", "permission", ID, "3", "smaller steps")), asked(text = 6))
        // Cancel takes along what the phone has typed there: Claude Code puts it into its input box (D23).
        claude.keys(listOf("esc"), shown.dialog, plan)
        assertEquals(listOf(listOf("answer", "t5", "5", "permission", ID, "esc", """[" smaller\n steps "]""")), asked(text = 6))
    }

    @Test
    fun `where the card shows no dialog, or no row for words, nothing is pressed`() = runTest {
        val claude = claude()
        val question = Prompt.Question(4, null)
        assertEquals("changed", claude.choose(question, DialogView.Reading, "1").why)
        assertEquals("changed", claude.answerText(question, DialogView.Reading, "blue").why)
        assertEquals("changed", claude.answerText(question, claude.card(question, "pair-review"), "blue").why)
        assertEquals("changed", claude.keys(listOf("enter"), null, Prompt.Other(4, "permission", "trust")).why)
        assertEquals(emptyList(), asked())
    }

    @Test
    fun `a key of the pad goes to the dialog that waits by its turn and kind, over a menu to that menu`() = runTest {
        val claude = claude()
        claude.keys(listOf("enter"), ID, Prompt.Other(4, "permission", "trust this folder"))
        assertEquals(listOf(listOf("answer", "t5", "4", "permission", ID, "enter")), asked())
        claude.keys(listOf("down"), ID, prompt = null)
        claude.keys(listOf("esc"), null, prompt = null)
        assertEquals(listOf(listOf("menu_key", "t5", ID, "down"), listOf("menu_key", "t5", "-", "esc")), asked(), "a menu is no turn, and Esc closes one the phone has not read yet")
    }

    @Test
    fun `stopping takes back as many lines as the stopped message had, and two more (D23)`() = runTest {
        suspend fun cleared(vararg messages: String): String {
            records = messages.mapIndexed { i, text -> user(text, 50 + i) } + """{"sctOffset":80,"type":"assistant","message":{"id":"m","content":[{"type":"text","text":"a\nb\nc\nd\ne\nf"}]}}"""
            val claude = claude()
            val looking = claude.followed(this)
            runCurrent(); asked()
            claude.stop()
            looking.cancel(); runCurrent()
            return asked().single().also { assertEquals(listOf("stop", "t5"), it.take(2)) }[2]
        }
        assertEquals("3", cleared("one\ntwo\nthree\nfour", "last"), "of the last message, not of what came after it")
        assertEquals("6", cleared("one", "1\n2\n3\n4"))
        assertEquals("200", cleared("x\n".repeat(500)), "hc takes no more")
        assertEquals("12", cleared(), "where nobody knows how many it had")
    }

    @Test
    fun `a dialog with a card of its own is not read for the pad, and none that comes meanwhile is kept (D173)`() = runTest {
        val claude = claude()
        screen = TerminalScreen(kept("single"), ID)
        for (own in listOf(waiting("permission", "approve Bash: ls"), waiting("permission", "approve plan"), waiting("question", "answer: Which?"))) {
            assertEquals(Menu(open = false, sideways = false), claude.menu { own })
        }
        assertEquals(emptyList(), asked())
        // Its own hints read as a menu's: kept from before it was reported, the pad would stand under the card.
        var now = idle
        machine.answerMs = 300
        launch { delay(100); now = waiting("question", "answer: Which?") }
        assertEquals(false, claude.menu { now }!!.open)
        assertTrue(claude.menu { idle }!!.open, "with nothing waiting it is a menu to the phone")
    }

    @Test
    fun `any other dialog hc reports is shown over the pad, whether or not the app knows its hints, and a menu by its hints`() = runTest {
        val claude = claude()
        val trust = waiting("permission", "trust this folder")
        screen = TerminalScreen(" Enter plan mode?\n ❯ Yes\n   No", ID)
        assertEquals(Triple(true, " Enter plan mode?\n ❯ Yes\n   No", ID), claude.menu { trust }!!.let { Triple(it.open, it.text, it.dialog) })
        assertEquals(Triple(false, null, null), claude.menu { idle }!!.let { Triple(it.open, it.text, it.dialog) })
        assertEquals(listOf(listOf("read", "t5"), listOf("read", "t5")), asked())
        screen = TerminalScreen(kept("help"), ID)
        val help = claude.menu { idle }!!
        assertEquals(Triple(true, true, ID), Triple(help.open, help.sideways, help.dialog))
        machine.reply = { """{"sct":"done","ok":false,"why":"unavailable"}""" }
        assertEquals(null to null, claude.menu { idle } to claude.screen())
        // hc's kind and turn say what waits, never the menu: Claude Code's machine does not tell a request from one.
        assertEquals(Prompt.Other(4, "permission", "trust this folder"), claude.asks(trust, help))
        assertEquals(listOf(null, null), listOf(claude.asks(idle, help), claude.asks(null, help)))
        assertFalse(claude.undrawn(trust, Menu(open = false, sideways = false)))
    }

    @Test
    fun `a session just opened says that it starts, until Claude Code is there or for 20 s`() = runTest {
        var there = false
        val found = machine.reply
        machine.reply = { command ->
            when (args(command)[0]) {
                "resolve" -> if (there) found(command) else """{"sct":"none","why":"no-claude"}"""
                "new" -> """{"sct":"done","ok":true,"address":"t5"}"""
                else -> found(command)
            }
        }
        val control = SessionControl({ machine }, testScheduler.timeSource, startsIn = { HcSystem })
        fun opened() = ClaudeConversation("server/t5", null, control, FeedStore(backgroundScope, null, clock = { 1 }), { machine }).also { it.followed(backgroundScope) }
        fun ClaudeConversation.says() = state.view.let { it.why.takeIf { _ -> state.view.phase == FeedPhase.NO_CONVERSATION } ?: it.phase.name }
        fun shell(program: String = "bash", state: String? = null, msg: String? = null, kind: String? = null, alive: Boolean = true) =
            Session("server/t5", foreground = program, alive = alive, status = state?.let { AgentStatus("claude-code", it, msg, kind) }, turn = 1)
        suspend fun ClaudeConversation.sees(session: Session?): String { moved(session); runCurrent(); return says() }

        // One that somebody opened at the desk: what the phone sees of it decides.
        val claude = opened()
        runCurrent()
        assertEquals("no-claude", claude.sees(shell()), "a shell")
        assertEquals("no-claude", claude.sees(null))
        assertEquals("starting", claude.sees(shell("claude")), "in front, and has not said a word yet")
        advanceTimeBy(60_000); runCurrent()
        assertEquals("starting", claude.says(), "however long that takes")
        assertEquals("starting", claude.sees(shell("claude", "blocked", "trust this folder", "permission")), "it asks before it begins")
        advanceTimeBy(60_000); runCurrent()
        assertEquals("starting", claude.says())
        assertEquals("no-claude", claude.sees(shell("claude", "idle")), "it has long been there, and its record is somewhere else")
        assertEquals("no-claude", claude.sees(shell("claude", "blocked", "approve Bash: ls", "permission")))
        assertEquals("no-claude", claude.sees(shell("claude", alive = false)))
        // It has reported, and hc still has the shell in front. In a shell within a shell that can stay so after it has ended.
        assertEquals("no-claude", claude.sees(shell()))
        assertEquals("starting", claude.sees(shell("bash", "idle")))
        advanceTimeBy(2_000); runCurrent()
        assertEquals("starting", claude.sees(shell("bash", "working")))
        advanceTimeBy(2_000); runCurrent()
        assertEquals("no-claude", claude.says())
        assertEquals("no-claude", claude.sees(shell("bash", "idle")), "seen before")

        // One that the phone has opened: hc has the shell in front for a while yet, or has nothing of it at all.
        control.create("server", "demo", null, "claude")
        val mine = opened()
        assertEquals("starting", mine.sees(null))
        assertEquals("starting", mine.sees(shell()))
        advanceTimeBy(19_000); runCurrent()
        assertEquals("starting", mine.says())
        advanceTimeBy(2_000); runCurrent()
        assertEquals("no-claude", mine.says(), "the command was none, or has ended")

        control.create("server", "demo", null, "claude")
        val again = opened()
        assertEquals("starting", again.sees(shell()))
        there = true
        advanceTimeBy(1_001); runCurrent()
        assertEquals("LIVE", again.says())
        // Ended a moment later, and the shell is back: that one does not start any more.
        there = false
        machine.streams.last().say("""{"sct":"gone"}""")
        advanceTimeBy(1_001); runCurrent()
        assertEquals("no-claude", again.says())
    }

    @Test
    fun `after the settings have been applied, one that was open before asks the new connections`() = runTest {
        val feeds = FeedStore(backgroundScope, disk = null, clock = { 1 })
        val before = claude(feeds = feeds).followed(this)
        runCurrent()
        before.cancel()
        runCurrent()
        asked()
        val other = FakeSsh().Conn("server").also { it.reply = machine.reply }
        val after = ClaudeConversation("server/t5", null, SessionControl({ other }), feeds, { other }).followed(this)
        runCurrent()
        assertEquals(0 to listOf("resolve", "page", "subagents"), machine.execs.size to other.execs.map { args(it)[0] })
        after.cancel()
    }

    @Test
    fun `the transcript is read for as long as it is followed, then kept - in memory and on the phone (D97, D148)`() = runTest {
        val folder = Files.createTempDirectory("sct-claude").toFile()
        try {
            val disk = FeedDisk(folder)
            val feeds = FeedStore(backgroundScope, disk, clock = { 1 })
            val claude = claude(feeds = feeds)
            val drawn = mutableListOf<AgentConversation.State>()
            backgroundScope.launch { claude.states.collect { drawn += it } }
            runCurrent()
            assertEquals(FeedPhase.LOADING to emptyList(), claude.state.view.phase to asked(), "nobody looks at it yet")
            val looking = claude.followed(this)
            runCurrent()
            assertEquals(listOf("resolve", "page", "subagents"), asked().map { it[0] })
            assertEquals(FeedPhase.LIVE to listOf("hello"), claude.state.view.let { it.phase to it.items.map { m -> (m as ChatItem.User).text } })
            machine.streams.single().say(user("and more", 90))
            runCurrent()
            assertEquals(2, claude.state.view.items.size)
            assertEquals(listOf(0, 1, 2), drawn.map { it.view.items.size }.distinct())
            assertEquals(claude.state, drawn.last())
            claude.older()
            runCurrent()
            assertEquals(listOf(listOf("page", sid, "50")), asked().map { it.take(3) })
            assertNull(disk.load("server/t5#", 2))
            looking.cancel()
            runCurrent()
            assertTrue(disk.load("server/t5#", 2) != null)
            machine.streams.single().say(user("unseen", 95))
            runCurrent()
            assertEquals(2, claude.state.view.items.size)

            // Opened again, as after a look at another conversation: at once what was there, and on from it.
            val again = claude(feeds = feeds)
            assertEquals(claude.state.view, again.state.view)
            again.followed(backgroundScope)
            runCurrent()
            assertEquals("resolve" to FeedPhase.LIVE, asked().first()[0] to again.state.view.phase)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `the room that is left comes from the last reply, once the machine has said how much there is (D83, D191)`() = runTest {
        fun reply(at: Int, tokens: Int) = """{"sctOffset":$at,"type":"assistant","message":{"id":"m$at","model":"claude-opus-5-5","content":[],"usage":{"input_tokens":$tokens}}}"""
        records = listOf(reply(50, 60_000), reply(60, 47_000))
        val claude = claude()
        assertNull(claude.state.contextLeft)
        claude.followed(backgroundScope)
        runCurrent()
        assertEquals(20, claude.state.contextLeft)
        assertEquals("Opus 5.5", claude.modelName(claude.state.view.model!!))
        val week = WeekUsage(96, resetsAtSec = 9000, asOfSec = 8000)
        fun shown(week: WeekUsage?, nowMs: Long = 8_500_000, of: ClaudeConversation = claude) = of.usage(AccountLimits(CodexQuotaView(emptyMap()), AgyQuotaView(emptyMap()), week), nowMs)
        assertEquals(ClaudeWeekReading(week), shown(week), "the week that the list has too")
        assertEquals(listOf(null, null, null), listOf(shown(null), shown(week, nowMs = 9_000_000), shown(week, of = claude())), "nobody knows it, it is over, no Claude Code has answered there")
    }

    @Test
    fun `a subagent's conversation is there to be read, from its own transcript (D22)`() = runTest {
        val sub = claude(agentId = "a1234567")
        assertEquals(emptySet(), sub.state.can)
        sub.followed(backgroundScope)
        runCurrent()
        assertEquals(listOf("page", "$sid/a1234567", "-1"), asked().first { it[0] == "page" }.take(3))
        assertEquals(setOf(Ability.TALK, Ability.TALK_OVER_MENU, Ability.KEYS, Ability.MODEL, Ability.END), claude().state.can, "the app has no view of its terminal")
    }

    @Test
    fun `the names behind the slash - a few at once, then those of the machine and the folder (D119)`() = runTest {
        val claude = claude()
        assertEquals(SlashCommands.SUGGESTED, claude.names)
        said = """{"sct":"done","ok":true,"files":["deploy","plugin:tidy"]}"""
        assertEquals(listOf("deploy", "plugin:tidy"), claude.namesIn("/home/u/demo"))
        assertEquals(listOf(listOf("commands", "/home/u/demo")), asked(text = 1))
        said = ""
        assertEquals(emptyList(), claude.namesIn(null))
    }

    @Test
    fun `lines that were not wholly understood can be looked at, and the subagents are asked for again (D157, D22)`() = runTest {
        val odd = """{"sctOffset":60,"type":"brand-new"}"""
        records = listOf(user("hello"), odd)
        val claude = claude()
        claude.followed(backgroundScope)
        runCurrent()
        assertEquals(1 to listOf(odd), claude.state.view.unreadable to claude.oddLines().map { it.first })
        asked()
        claude.refreshSubagents()
        runCurrent()
        assertEquals(listOf(listOf("subagents", sid)), asked())
    }

    private companion object {
        const val ID = "0123456789abcdef.fedcba9876543210"
    }
}
