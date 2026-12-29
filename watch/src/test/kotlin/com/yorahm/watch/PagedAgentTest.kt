package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.state.Session
import com.yorahm.core.transcript.AgyTranscript.Bucket
import com.yorahm.core.transcript.AgyTranscript.QuotaGroup
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.CodexTranscript.Limit
import com.yorahm.core.transcript.CodexTranscript.UsageReport
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What reaches the machine of Codex or Antigravity for each thing the screen wants of them, and what does not: the rules for both, then what each has of its own. */
@OptIn(ExperimentalCoroutinesApi::class)
class PagedAgentTest {
    private val scheduler = TestCoroutineScheduler()

    /** A list that is waited for is waited for by the test's own clock. */
    private fun runTest(body: suspend TestScope.() -> Unit) = runTest(scheduler, testBody = body)

    /** [program] = how the helpers call the agent. */
    private inner class Rig(val program: String, make: (String, SessionControl) -> AgentConversation) {
        val machine = FakeSsh().Conn("server")
        var page = """{"state":"empty"}"""
        var front = DONE
        /** To everything else. */
        var said = DONE
        val control = SessionControl({ machine }, scheduler.timeSource)
        val agent = make("server/t5", control)

        init {
            machine.reply = { command ->
                when (command.substringAfter("sys.argv[1])))' ").split(" ")[1]) { "page" -> page; "look" -> front; else -> said }
            }
        }

        /** What the phone has of the terminal while this stands there. */
        suspend fun seen(front: String): Menu {
            this.front = front
            return agent.menu { waiting() }!!.also { assertEquals(listOf(listOf("look", "t5")), machine.asked()) }
        }
    }
    private val codex get() = Rig("codex", ::CodexConversation)
    private val agy get() = Rig("agy", ::AgyConversation)
    private fun each(rule: suspend TestScope.(Rig) -> Unit) = runTest { for (rig in listOf(codex, agy)) rule(rig) }

    private fun waiting(turn: Long = 4) = Session("server/t5", status = AgentStatus(null, "blocked", "approve", "permission"), turn = turn)
    private val idle = Session("server/t5", status = AgentStatus(null, "idle"), turn = 4)

    /** The machine's word on what stands there, [more] = what is only there for some of it. */
    private fun front(menu: Boolean, more: String = "", text: String = "$ ls") = """{"sct":"done","ok":true,"text":"$text","dialog":"$ID","menu":$menu,"turn":4$more}"""
    private val asks = front(menu = false, ""","asks":{"kind":"run","what":"ls","folder":"/home/u/demo","reason":"May I look?"}""")
    private val request = Prompt.Request(4, ID, Prompt.Request.Act.RUN, "ls", "/home/u/demo", "May I look?")
    private fun refused(why: String) = """{"sct":"done","ok":false,"why":"$why"}"""

    @Test
    fun `what it asks gets a card, and Allow and Deny go back for that very one (D257)`() = each { rig ->
        val menu = rig.seen(asks)
        assertEquals(request, rig.agent.asks(waiting(), menu))
        assertFalse(KeyPadRule.needed(waiting().state, request, menu.open), "no pad under it")
        for ((allow, word) in listOf(true to "yes", false to "no")) {
            assertTrue(rig.agent.decide(request, allow).ok)
            assertEquals(listOf(listOf("${rig.program}_answer", "t5", ID, word)), rig.machine.asked())
        }
        rig.said = refused("stale")
        assertEquals("stale", rig.agent.decide(request, allow = true).why, "something else stands there by now")
        // Answered at the desk: hc says so first, by its state or by the turn of the next request.
        for (since in listOf(idle, waiting(turn = 5), null)) assertNull(rig.agent.asks(since, menu), "$since")
    }

    @Test
    fun `a request of which a part may be missing has no Allow - the pad stands there, and its terminal can be looked at (D181)`() = each { rig ->
        val menu = rig.seen(front(menu = true, ""","hidden":true""", text = "[… 34 lines]"))
        assertEquals(listOf(true, true, "[… 34 lines]", ID), listOf(menu.open, menu.hidden, menu.text, menu.dialog))
        assertNull(rig.agent.asks(waiting(), menu))
        assertTrue(KeyPadRule.needed(waiting().state, null, menu.open))
        assertFalse(rig.agent.undrawn(waiting(), menu))
        assertTrue(Ability.TERMINAL in rig.agent.state.can)
        rig.said = refused("hidden")
        assertEquals("hidden", rig.agent.keys(listOf("enter"), menu.dialog, prompt = null).why, "and its machine presses no OK over it either")
        assertEquals(listOf(listOf("${rig.program}_keys", "t5", ID, "enter")), rig.machine.asked())
    }

    @Test
    fun `it is looked at until what it waits for is drawn, and its machine is asked once for each look`() = each { rig ->
        val menu = rig.seen(front(menu = false))
        assertTrue(rig.agent.undrawn(waiting(), menu), "reported, and not to be seen yet")
        assertEquals(listOf(false, false, false), listOf(rig.agent.undrawn(idle, menu), rig.agent.undrawn(null, menu), rig.agent.undrawn(waiting(), rig.seen(asks))))
        for (silent in listOf(refused("unavailable"), refused("changed"), "")) {
            rig.front = silent
            assertNull(rig.agent.menu { waiting() }, "what was seen last stays: $silent")
        }
    }

    @Test
    fun `keys of the pad go with the menu they were pressed under, Esc and arrows also without one`() = each { rig ->
        rig.agent.keys(listOf("enter"), ID, prompt = null)
        rig.agent.keys(listOf("down", "down"), ID, request)
        rig.agent.keys(listOf("esc"), null, prompt = null)
        val keys = "${rig.program}_keys"
        assertEquals(listOf(listOf(keys, "t5", ID, "enter"), listOf(keys, "t5", ID, "down", "down"), listOf(keys, "t5", "-", "esc")), rig.machine.asked())
    }

    @Test
    fun `words and files go to the session, and one without a sign that it arrived is told as that (D257)`() = each { rig ->
        for (text in listOf("hello", " two\nlines ", "see /model", "/compact keep the plan")) {
            val sending = assertIs<Sending.ToSession>(rig.agent.send(text), text)
            assertEquals(emptyList(), rig.machine.asked(), "nothing goes before the pane is free for it")
            assertTrue(sending.go().ok)
            assertEquals(listOf(listOf("send", "t5", text)), rig.machine.asked(2))
        }
        assertTrue(rig.agent.sendFiles(listOf("/home/u/a.png", "/home/u/b.txt"), "look").ok)
        rig.agent.sendFiles(listOf("/home/u/a.png"), "")
        assertEquals(listOf(listOf("send_files", "t5", """["/home/u/a.png","/home/u/b.txt"]""", "look"), listOf("send_files", "t5", """["/home/u/a.png"]""", "-")), rig.machine.asked(2, 3))
        for (why in listOf("unconfirmed", "menu", "blocked")) {
            rig.said = refused(why)
            assertEquals(List(2) { false to why }, listOf((rig.agent.send("hello") as Sending.ToSession).go(), rig.agent.sendFiles(listOf("/home/u/a.png"), "")).map { it.ok to it.why })
        }
    }

    @Test
    fun `a command for the account of the whole machine is not for the phone, another one of that name is`() = each { rig ->
        for (command in listOf("/logout", " /login now")) {
            assertEquals(Sending.Refused(command.trim().drop(1).substringBefore(' ')), rig.agent.send(command))
        }
        for (words in listOf("/mcp login", "how does /logout work?")) assertTrue(rig.agent.send(words) is Sending.ToSession, words)
        assertEquals(emptyList(), rig.machine.asked())
    }

    @Test
    fun `it is stopped with Esc alone`() = each { rig ->
        assertTrue(rig.agent.stop().ok)
        assertEquals(listOf(listOf("stop", "t5", "0")), rig.machine.asked(), "and no box is emptied")
    }

    @Test
    fun `what only Claude Code has is not there, and nothing is asked for it`() = each { rig ->
        val other = listOf(
            rig.agent.decide(Prompt.Permission(4, "Bash: ls"), allow = true), rig.agent.choose(Prompt.Question(4, "Which?"), DialogView.Reading, "1"),
            rig.agent.answerText(Prompt.Plan(4), DialogView.Reading, "blue"),
        )
        assertEquals(List(3) { false to "changed" }, other.map { it.ok to it.why })
        assertEquals(null to emptyList(), rig.agent.screen() to rig.agent.namesIn("/home/u/demo") + rig.agent.oddLines())
        rig.agent.refreshSubagents()
        assertFalse(Ability.TALK_OVER_MENU in rig.agent.state.can)
        assertEquals(emptyList(), rig.machine.asked())
    }

    private fun ready(from: Long, to: Long, row: String, more: String = ""","reset":true""") = """{"state":"ready","id":"$SID","from":$from,"to":$to$more,"rows":[$row]}"""
    private fun says(offset: Long, text: String) = """{"offset":$offset,"kind":"assistant","id":"m$offset","text":"$text","model":"a-model","effort":"high"}"""
    private val AgentConversation.words get() = state.view.items.map { (it as ChatItem.Assistant).text }

    @Test
    fun `its record is read for as long as it is followed, and drawn as it changes`() = each { rig ->
        val drawn = mutableListOf<AgentConversation.State>()
        val drawing = launch { rig.agent.states.collect { drawn += it } }
        runCurrent()
        assertEquals(FeedPhase.LOADING to emptyList(), rig.agent.state.view.phase to rig.machine.asked(), "nobody looks at it yet")
        rig.page = ready(100, 200, says(100, "two"))
        val looking = launch { rig.agent.follow() }
        runCurrent()
        assertEquals(FeedPhase.LIVE to listOf("two"), rig.agent.state.view.phase to rig.agent.words)
        assertEquals(Triple("a-model", "high", true), rig.agent.state.view.run { Triple(model, effort, hasOlder) })
        assertEquals(listOf(listOf("page", "t5", "-", "-1", "-1")), rig.machine.asked())
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(listOf(listOf("page", "t5", SID, "200", "-1")), rig.machine.asked(), "asked again for as long as somebody looks")
        rig.page = ready(0, 100, says(10, "one"), more = "")
        rig.agent.older()
        runCurrent()
        assertEquals(listOf("one", "two") to listOf(listOf("page", "t5", SID, "-1", "100")), rig.agent.words to rig.machine.asked())
        rig.page = ready(200, 300, says(200, "three"), more = "")
        rig.agent.refresh()
        assertEquals(listOf("one", "two", "three") to listOf(listOf("page", "t5", SID, "200", "-1")), rig.agent.words to rig.machine.asked())
        runCurrent()
        assertEquals(rig.agent.state, drawn.last())
        assertEquals(listOf(0, 1, 2, 3), drawn.map { it.view.items.size }.distinct())
        looking.cancel()
        advanceTimeBy(60_000)
        assertEquals(emptyList(), rig.machine.asked())
        assertEquals(3, rig.agent.words.size, "held for when somebody looks again")
        drawing.cancel()
    }

    // ---- Codex

    @Test
    fun `Codex - three commands open a list of its own and are typed in as keys, any other goes as words`() = runTest {
        val rig = codex
        assertEquals(listOf("model", "status", "permissions"), rig.agent.names)
        for (text in listOf("/model", " /status\n", "/permissions")) {
            val sending = assertIs<Sending.ToSession>(rig.agent.send(text), text)
            assertEquals(emptyList(), rig.machine.asked())
            sending.go()
            assertEquals(listOf(listOf("codex_command", "t5", text.trim())), rig.machine.asked(2))
        }
        for (text in listOf("/model gpt-6", "/Model", "/statusline", "model")) {
            assertIs<Sending.ToSession>(rig.agent.send(text)).go()
            assertEquals(listOf(listOf("send", "t5", text)), rig.machine.asked(2))
        }
    }

    @Test
    fun `Codex - its models get buttons, then the efforts of one, and a button picks the row as it stands there (D199)`() = runTest {
        val rig = codex
        val rows = """["GPT-6 (current)  Newest","GPT-5  Older"]"""
        val menu = rig.seen(front(menu = true, ""","picker":{"heading":"Select Model and Effort","rows":$rows,"at":1,"above":false,"below":true}"""))
        val list = rig.agent.list(menu)!!
        assertEquals(CodexPicker("Select Model and Effort", listOf("GPT-6 (current)  Newest", "GPT-5  Older"), at = 1, below = true), list)
        assertTrue(rig.agent.pick(list, list.options[1]).ok)
        assertEquals(listOf(listOf("codex_pick", "t5", "Select Model and Effort", "GPT-5  Older")), rig.machine.asked(2, 3))
        rig.agent.keys(list.further(down = true), menu.dialog, prompt = null)
        assertEquals(listOf(listOf("codex_keys", "t5", ID, "down")), rig.machine.asked())
        rig.said = refused("changed")
        assertEquals("changed" to 1, rig.agent.pick(list, list.options[0]).why to rig.machine.asked().size)
        assertNull(rig.agent.list(rig.seen(front(menu = true))), "a menu that is no such list gets the pad")
    }

    @Test
    fun `Codex - the limits are its account's, and what its own record says while nobody knows those (D208)`() = runTest {
        val rig = codex
        rig.page = ready(0, 100, """{"offset":0,"kind":"usage","tokens":250,"window":1000,"at":"2026-12-24T00:00:00Z","limits":[{"used_percent":12.5,"window_minutes":300,"resets_at":9000}]}""")
        rig.agent.refresh()
        val own = CodexQuotaReading("server/t5", UsageReport("2026-12-24T00:00:00Z", listOf(Limit(12.5, 300, 9000))), checkedAtMs = null, stale = true)
        assertEquals(75 to own, rig.agent.state.contextLeft to rig.agent.state.limits)
        fun accounts(codex: Map<String, CodexQuotaHost>) = AccountLimits(CodexQuotaView(codex), AgyQuotaView(emptyMap()))
        assertNull(rig.agent.usage(accounts(emptyMap()), nowMs = 5))
        val asked = CodexQuotaReading("server", UsageReport(limits = listOf(Limit(40.0, 300, 9000))), checkedAtMs = 5)
        val host = CodexQuotaHost(mapOf("p" to asked), mapOf("t5" to "p"))
        assertEquals(asked, rig.agent.usage(accounts(mapOf("server" to host)), nowMs = 5))
        assertNull(rig.agent.usage(accounts(mapOf("nas" to host)), nowMs = 5), "another machine's account may be somebody else's")
    }

    @Test
    fun `Codex behind a shared server is only read here - first the person says which conversation it is, once it rests (D201)`() = runTest {
        val rig = codex
        assertEquals(null to setOf(Ability.TERMINAL, Ability.TALK, Ability.KEYS, Ability.MODEL, Ability.END), rig.agent.state.run { link to can })
        rig.page = """{"state":"unlinked"}"""
        rig.agent.refresh()
        assertEquals(AgentConversation.Link.NEEDED to setOf(Ability.TERMINAL, Ability.LINK), rig.agent.state.run { link to can })
        rig.machine.asked()
        assertTrue(rig.agent.link().ok)
        assertEquals(listOf(listOf("link", "t5")), rig.machine.asked())
        rig.page = ready(0, 9, says(0, "one"), more = ""","reset":true,"linked":true""")
        rig.agent.refresh()
        assertEquals(Triple(AgentConversation.Link.DONE, setOf(Ability.TERMINAL, Ability.LINK), listOf("one")), rig.agent.state.run { Triple(link, can, rig.agent.words) })
        rig.said = refused("codex-link-failed")
        assertEquals("codex-link-failed", rig.agent.link().why)
    }

    // ---- Antigravity

    @Test
    fun `Antigravity - model and effort have a window of the app's own, which says that they hold for every session (D236, D240)`() = runTest {
        val rig = agy
        for (text in listOf("/model", " /model gemini-4-neon ", "/effort", "/effort high\nnow")) assertEquals(Sending.ModelWindow, rig.agent.send(text), text)
        assertEquals(emptyList(), rig.machine.asked())
        assertEquals(listOf("usage", "clear", "compact", "help"), rig.agent.names)
        for (text in listOf("/usage", "/models", "/Model", "/model\nx", "see /effort")) {
            assertIs<Sending.ToSession>(rig.agent.send(text), text).go()
            assertEquals(listOf(listOf("send", "t5", text)), rig.machine.asked(2))
        }
    }

    @Test
    fun `Antigravity - while the app is at a list there itself, that is no menu of the person's (D240)`() = runTest {
        val rig = agy
        rig.front = front(menu = true, text = "Switch Model")
        rig.machine.answerMs = 300
        val reads = MenuReads(backgroundScope, look = { rig.agent.menu { idle } }, picking = { rig.agent.picking }, inFront = {})
        val picking = launch { rig.control.setAgyEffort("server/t6", "high") } // in any session: there is one such list at a time
        runCurrent()
        assertTrue(rig.agent.picking)
        reads.again(0)
        advanceTimeBy(1_000)
        assertFalse(rig.machine.asked().any { it[0] == "look" })
        picking.cancel()
        advanceTimeBy(20_000)
        assertFalse(rig.agent.picking)
        reads.again(0)
        advanceTimeBy(1_000)
        assertEquals(true to "Switch Model", reads.state.value.menu.run { open to text })
        assertFalse(codex.agent.picking)
    }

    @Test
    fun `Antigravity - its models have names, its record says nothing of the room that is left, its account has the limits`() = runTest {
        val rig = agy
        assertEquals(setOf(Ability.TERMINAL, Ability.TALK, Ability.KEYS, Ability.MODEL, Ability.END), rig.agent.state.can)
        rig.page = ready(0, 100, """{"offset":0,"part":0,"kind":"assistant","id":"0","text":"one","model":"gemini-4-neon-high","tokens":900}""")
        rig.agent.refresh()
        assertEquals(listOf("Gemini 4 Neon", null, null, null), rig.agent.state.run { listOf(rig.agent.modelName(view.model!!), contextLeft, limits, link) })
        val asked = AgyQuotaReading("server", listOf(QuotaGroup("Gemini", listOf(Bucket("a", "Weekly", "weekly", 30.0)))), checkedAtMs = 5)
        val accounts = AccountLimits(CodexQuotaView(emptyMap()), AgyQuotaView(mapOf("server" to AgyQuotaHost(mapOf("p" to asked), mapOf("t5" to "p")))))
        assertEquals(asked to null, rig.agent.usage(accounts, nowMs = 5) to codex.agent.usage(accounts, nowMs = 5))
        rig.page = """{"state":"unlinked"}""" // Codex's word: with no server between, nobody has to say which conversation it is
        rig.agent.refresh()
        assertEquals(null to true, rig.agent.state.link to (Ability.TALK in rig.agent.state.can))
        assertEquals("changed", rig.agent.link().why)
    }

    private companion object {
        const val ID = "0123456789abcdef.fedcba9876543210"
        const val SID = "01234567-89ab-7cde-8f01-23456789abcd"
        const val DONE = """{"sct":"done","ok":true}"""
    }
}
