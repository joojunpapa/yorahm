package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.AgentScreen
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.state.SessionConversation
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.Prompt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SessionControlTest {
    private val ssh = FakeSsh()
    private val server = ssh.Conn("server").apply { reply = { """{"sct":"done","ok":true,"address":"t1z"}""" } }
    private val scheduler = TestCoroutineScheduler()
    private val control = SessionControl({ host -> server.takeIf { host == "server" } }, scheduler.timeSource, startsIn = { HcSystem })

    /** The pauses and the clock are the test's own: it takes no time that something is waited for. */
    private fun runTest(body: suspend TestScope.() -> Unit) = runTest(scheduler, testBody = body)

    private fun args(cmd: String): List<String> {
        val words = cmd.substringAfter("sys.argv[1])))' ").split(" ").drop(1)
        val target = words.lastOrNull()?.takeIf { it.startsWith("to:") } ?: return words
        assertEquals("keys", words.first())
        assertTrue(Regex("""\{"screen":"[0-9a-f]{64}"}""").matches(plain(target.removePrefix("to:"))), target)
        return words.dropLast(1)
    }

    private val id = "0123456789abcdef.fedcba9876543210"
    private val sid = "01234567-89ab-7cde-8f01-23456789abcd"
    private fun plain(b64: String) = java.util.Base64.getDecoder().decode(b64).decodeToString()

    @Test
    fun `actions run on the owning machine, for the bare terminal`() = runTest {
        assertTrue(control.answer("server/t5", Prompt.Question(7, "Which?"), id, "esc").ok)
        assertEquals(listOf("answer", "t5", "7", "question", id, "esc"), args(server.execs.single()))
    }

    @Test
    fun `a key is for the program that the phone knows in front - and goes by no conversation that it has only read of`() = runTest {
        val claude = Session("server/t5", foreground = "claude", foregroundPid = 4720, foregroundStart = "88")
        for ((conversation, told) in listOf(null to null, SessionConversation(AgentKind.CLAUDE, sid) to sid)) {
            val known = SessionControl({ server }, state = { WatchState(sessions = mapOf("server/t5" to claude.copy(conversation = conversation))) })
            known.stop("server/t5", 3); known.answerText("server/t5", Prompt.Question(7, "Which?"), id, "3", "teal"); known.permit("server/t5", Prompt.Permission(7, "Bash: ls"), allow = true)
            val targets = server.execs.map { plain(it.substringAfterLast(" to:")) }
            assertEquals(List(3) { """{"name":"claude","pid":4720,"start":"88"${told?.let { ",\"conversation\":\"$it\"" }.orEmpty()}}""" }, targets)
            server.execs.clear()
        }
    }

    @Test
    fun `queued text and photos keep the program and conversation seen before delivery`() = runTest {
        val address = "server/t5"
        val shown = Session(address, foreground = "claude", foregroundPid = 4720, foregroundStart = "88",
            conversation = SessionConversation(AgentKind.CLAUDE, sid))
        var current = shown
        val known = SessionControl({ server }, state = { WatchState(sessions = mapOf(address to current)) })
        val text = known.prepareSend(address, "hello")
        val photos = known.prepareFiles(address, "caption")
        current = shown.copy(foreground = "codex", foregroundPid = 4721, conversation = null)
        assertTrue(text().ok)
        assertTrue(photos(listOf("/tmp/photo.png")).ok)
        assertEquals(List(2) { """{"name":"claude","pid":4720,"start":"88","conversation":"$sid"}""" },
            server.execs.map { plain(it.substringAfterLast(" to:")) })
    }

    @Test
    fun `a key goes with the dialog the phone shows, none without one (D253)`() = runTest {
        assertEquals("changed", control.answer("server/t5", Prompt.Other(7, "permission", "permission prompt"), null, "enter").why)
        assertTrue(server.execs.isEmpty())
        control.permit("server/t5", Prompt.Permission(7, "Bash: x"), allow = true)
        control.permit("server/t5", Prompt.Permission(7, "Bash: x"), allow = false)
        val (allow, deny) = server.execs.takeLast(2).map(::args)
        assertEquals(listOf("permit", "t5", "7", "approve Bash: x", "yes"), allow.mapIndexed { i, a -> if (i == 3) plain(a) else a })
        assertEquals("no", deny.last())
        control.choose("server/t5", Prompt.Plan(7), id, "2", words = "3")
        control.choose("server/t5", Prompt.Question(7, null), id, "1", words = null)
        control.answerText("server/t5", Prompt.Plan(7), id, "3", "smaller steps")
        val (choose, review, text) = server.execs.takeLast(3).map(::args)
        assertEquals(listOf("choose", "t5", "7", "permission", id, "2", "3"), choose)
        assertEquals(listOf("choose", "t5", "7", "question", id, "1", "-"), review)
        assertEquals(listOf("answer_text", "t5", "7", "permission", id, "3", "smaller steps"), text.mapIndexed { i, a -> if (i == 6) plain(a) else a })
    }

    @Test
    fun `a stop can have the time as its number - it comes back to the machine as it was, and tells one dialog from the next`() = runTest {
        val turn = 1798004901100
        server.reply = { """{"sct":"done","ok":true,"text":"$ ls","dialog":"$id","menu":false,"turn":$turn,"asks":{"kind":"run","what":"ls"}}""" }
        assertEquals(turn, control.agentScreen("server/t5")?.request?.turn)
        control.permit("server/t5", Prompt.Permission(turn, "Bash: x"), allow = true)
        control.choose("server/t5", Prompt.Question(turn, null), id, "1", words = null)
        control.answerText("server/t5", Prompt.Question(turn, null), id, "3", "teal")
        control.answer("server/t5", Prompt.Question(turn, null), id, "esc")
        assertEquals(List(4) { "$turn" }, server.execs.takeLast(4).map { args(it)[2] })
        assertEquals("""["teal"]""", plain(args(server.execs.last())[6]))
        control.answer("server/t5", Prompt.Question(turn + 1, null), id, "esc")
        assertEquals(6, args(server.execs.last()).size, "another dialog, with nothing typed in it")
    }

    @Test
    fun `cancel takes along what the phone typed in that dialog, and only that (D23)`() = runTest {
        val question = Prompt.Question(7, "Which?")
        fun last() = args(server.execs.last())
        fun typed(at: Int) = last().getOrNull(at)?.let(::plain)
        control.answer("server/t5", question, id, "esc")
        assertEquals(6, last().size, "nothing typed yet")
        // Refused: the words never went in.
        server.reply = { """{"sct":"done","ok":false,"why":"changed"}""" }
        control.answerText("server/t5", question, id, "3", "not in")
        server.reply = { """{"sct":"done","ok":true}""" }
        control.answerText("server/t5", question, id, "3", "teal")
        server.reply = { """{"sct":"done","ok":false,"why":"unconfirmed"}""" }
        control.answerText("server/t5", question, id, "3", "three, \"not\" two")
        server.reply = { """{"sct":"done","ok":true}""" }
        val both = """["teal","three, \"not\" two"]"""
        control.answer("server/t5", question, id, "esc")
        assertEquals(both, typed(6))
        control.choose("server/t5", question, id, "2", words = null)
        assertEquals(both, typed(7))
        // Another session, and the next dialog of this one.
        for ((address, prompt) in listOf("server/t6" to question, "server/t5" to Prompt.Question(8, "Which?"), "server/t5" to Prompt.Plan(8))) {
            control.answer(address, prompt, id, "esc")
            assertEquals(6, last().size, "$address $prompt")
        }
        control.answerText("server/t5", Prompt.Question(8, "Which?"), id, "3", "later")
        control.answer("server/t5", Prompt.Question(8, "Which?"), id, "esc")
        assertEquals("""["later"]""", typed(6))
    }

    @Test
    fun `what stands in front of Codex or Antigravity comes from its machine, and a key goes back with it (D257)`() = runTest {
        server.reply = {
            """{"sct":"done","ok":true,"text":"  Select Model and Effort","dialog":"$id","menu":true,"turn":4,"picker":{"heading":"Select Model and Effort","rows":["GPT-6 (current)  Newest","GPT-5  Older"],"at":1,"above":false,"below":true}}"""
        }
        val seen = control.agentScreen("server/t5")!!
        assertEquals(listOf("look", "t5"), args(server.execs.single()))
        assertEquals(AgentScreen("  Select Model and Effort", id, menu = true, picker = CodexPicker("Select Model and Effort", listOf("GPT-6 (current)  Newest", "GPT-5  Older"), at = 1, below = true)), seen)
        assertEquals(listOf("GPT-6 (current)"), seen.picker!!.options.filter { it.selected }.map { it.label }, "the one in use, wherever the cursor is")
        control.codexKeys("server/t5", seen.dialog, seen.picker!!.further(down = true))
        assertEquals(listOf("codex_keys", "t5", id, "down"), args(server.execs.last()))
        control.agyKeys("server/t5", null, listOf("enter"))
        assertEquals(listOf("agy_keys", "t5", "-", "enter"), args(server.execs.last()))
        server.reply = { """{"sct":"done","ok":true,"text":"$ ls","dialog":"$id","menu":false,"turn":4,"asks":{"kind":"run","what":"ls","folder":"/home/user/demo","reason":"May I look?","who":"/root/reviewer"}}""" }
        val request = control.agentScreen("server/t5")!!.request!!
        assertEquals(Prompt.Request(4, id, Prompt.Request.Act.RUN, "ls", "/home/user/demo", "May I look?", rights = null, who = "/root/reviewer"), request)
        control.codexAnswer("server/t5", request, allow = true)
        assertEquals(listOf("codex_answer", "t5", id, "yes"), args(server.execs.last()))
        control.agyAnswer("server/t5", request, allow = false)
        assertEquals(listOf("agy_answer", "t5", id, "no"), args(server.execs.last()))
        server.reply = { """{"sct":"done","ok":true,"text":"$ ls","dialog":"$id","menu":true,"turn":4,"hidden":true}""" }
        assertEquals(null to true, control.agentScreen("server/t5")!!.let { it.request to it.hidden })
        for (gone in listOf("""{"sct":"done","ok":false,"why":"changed"}""", """{"sct":"done","ok":false,"why":"unavailable"}""", "")) {
            server.reply = { gone }
            assertEquals(null, control.agentScreen("server/t5"))
        }
    }

    @Test
    fun `a dialog hc reports shows whether or not the app knows its hints, with what a key for it needs`() = runTest {
        server.reply = { """{"sct":"done","ok":true,"text":" Enter plan mode?\n ❯ Yes\n   No","dialog":"$id"}""" }
        assertEquals(false to null, control.menuOnScreen("server/t5")!!.let { it.open to it.dialog })
        assertEquals(Triple(true, " Enter plan mode?\n ❯ Yes\n   No", id), control.menuOnScreen("server/t5", waiting = true)!!.let { Triple(it.open, it.text, it.dialog) })
        server.reply = { """{"sct":"done","ok":false,"why":"unavailable"}""" }
        assertEquals(null, control.claudeScreen("server/t5"))
    }

    @Test
    fun `a machine that is not up - offline, nothing sent`() = runTest {
        assertEquals(ActionResult(false, "offline", null, emptyList()), control.send("nas/t8", "안녕"))
        assertTrue(server.execs.isEmpty())
    }

    @Test
    fun `the connection goes before the machine has answered - of words nobody says that they did not arrive (D268)`() = runTest {
        server.reply = { error("connection closed") }
        assertEquals(listOf("unconfirmed", "unconfirmed", "offline"), listOf(control.send("server/t5", "안녕"), control.sendFiles("server/t5", listOf("/a.jpg"), "안녕"), control.keys("server/t5", listOf("esc"))).map { it.why })
    }

    @Test
    fun `skills - settings waits for a machine still reconnecting, then gives up`() = runTest {
        var up = false
        val late = SessionControl({ host -> server.takeIf { host == "server" && up } })
        server.reply = { """{"sct":"done","ok":true,"installed":true,"current":false}""" }
        val asked = async { late.skill("server", "status") }
        advanceTimeBy(3_000)
        up = true
        assertEquals(SessionControl.SkillState(installed = true, current = false), asked.await())
        up = false
        assertEquals(null, late.skill("server", "status")) // never up: null once the wait runs out
    }

    @Test
    fun `the settings skill command uses the systems that keep sessions there`() = runTest {
        val status = """{"sct":"done","ok":true,"installed":true,"current":true}"""
        server.reply = { status }
        for ((systems, own) in listOf(listOf("hc") to false, listOf("yorahm") to true, listOf("hc", "yorahm") to true)) {
            val control = SessionControl({ server }, state = {
                WatchState(systems = mapOf("server" to systems.associateWith { SystemState.THERE }))
            })
            val expected = com.yorahm.core.hc.ActionCommands(com.yorahm.core.system.SessionSystems.KNOWN).skill("status",
                com.yorahm.core.hc.AppSkills.of(hc = "hc" in systems, own = own))
            assertEquals(SessionControl.SkillState(installed = true, current = true), control.skill("server", "status"))
            assertTrue(expected == server.execs.last(), systems.toString())
        }
    }

    @Test
    fun `one that was cut off is opened again once, and says whether its conversation goes on`() = runTest {
        val old = "server/y.aaaaaaaa"
        suspend fun says(reply: String): ActionResult { server.reply = { reply }; return control.reopen(old) }
        val done = says("""{"sct":"done","ok":true,"address":"y.bbbbbbbb","typed":true}""")
        assertEquals(listOf<Any?>(true, null, "server/y.bbbbbbbb", true), listOf(done.ok, done.why, done.address, control.justOpened("server/y.bbbbbbbb")))
        assertEquals(com.yorahm.core.system.OwnCommands.again("y.aaaaaaaa"), server.execs.last())
        assertEquals(true to "not_typed", says("""{"sct":"done","ok":true,"address":"y.bbbbbbbb","typed":false}""").let { it.ok to it.why })
        for ((why, said) in mapOf("exists" to "already_open", "live" to "already_open", "gone" to "not_there", "not_here" to "not_there", "folder" to "folder"))
            assertEquals(false to said, says("""{"sct":"done","ok":false,"why":"$why"}""").let { it.ok to it.why }, why)
        // What it was asked may be done, and what is no name of a session there goes no further.
        for (reply in listOf("", "Killed", """{"sct":"done","ok":true}""", """{"sct":"done","ok":true,"address":"y.x; reboot"}"""))
            assertEquals(Triple(false, "unconfirmed", null), says(reply).let { Triple(it.ok, it.why, it.address) }, reply)
        val sent = server.execs.size
        assertEquals("cannot", control.reopen("server/t5").why, "hc has nothing like it")
        assertEquals("offline", control.reopen("nas/y.aaaaaaaa").why)
        assertEquals(sent, server.execs.size)
        // Two taps, one session.
        server.answerMs = 1_000
        server.reply = { """{"sct":"done","ok":true,"address":"y.cccccccc","typed":true}""" }
        val both = listOf(async { control.reopen(old) }, async { control.reopen(old) }).awaitAll()
        assertEquals(listOf(null, "busy"), both.map { it.why })
        assertEquals(sent + 1, server.execs.size)
    }

    @Test
    fun `new session comes back as a full address, and counts as just opened for 20 s`() = runTest {
        assertEquals("server/t1z", control.create("server", "MyApp", null, "claude").address)
        assertEquals(listOf(true, false), listOf("server/t1z", "desk/t1z").map(control::justOpened))
        advanceTimeBy(20_001)
        assertFalse(control.justOpened("server/t1z"))
        for (reply in listOf("""{"sct":"done","ok":true,"why":"exists","address":"t2"}""", """{"sct":"done","ok":false,"why":"command-timeout","address":"t2"}""")) {
            server.reply = { reply }
            assertEquals("server/t2" to false, control.create("server", "MyApp", null, "claude").address to control.justOpened("server/t2"), reply)
        }
    }

    private val effortPicker = listOf(
        "  Effort", "", "             Faster                Smarter",
        "             ──────────▲───────────────────────────────      Ultracode  off",
        "             low     medium     high     xhigh      max      Tab to toggle",
        "  ←/→ to adjust · s to use this session only · Enter to save · Esc to cancel",
    ).joinToString("\n")

    /** The fake machine answers reads in turn, the last one again once they run out; everything else is ok. */
    private fun scripted(vararg reads: String): MutableList<String> {
        val queue = reads.toMutableList()
        server.reply = { cmd ->
            val words = args(cmd)
            if (words[0] == "read") {
                val text = if (queue.size > 1) queue.removeAt(0) else queue[0]
                val quoted = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
                """{"sct":"done","ok":true,"text":$quoted}"""
            } else """{"sct":"done","ok":true}"""
        }
        return queue
    }

    @Test
    fun `effort - arrows from where the caret stands, then s, confirmed by a new line (D103)`() = runTest {
        scripted("", effortPicker, "⎿  Set effort level to high (this session only): …")
        assertTrue(control.setEffort("server/t5", "high").ok)
        val sent = server.execs.map(::args).filter { it[0] != "read" }
        assertEquals(listOf(listOf("command", "t5", java.util.Base64.getEncoder().encodeToString("/effort".toByteArray())), listOf("keys", "t5", "right", "s")), sent)
    }

    @Test
    fun `effort - no fixed wait - keys go in as soon as the picker is drawn, the change as soon as it is confirmed`() = runTest {
        scripted("", "❯ /effort", effortPicker, "", "⎿  Set effort level to high (this session only): …")
        val start = testScheduler.currentTime
        assertTrue(control.setEffort("server/t5", "high").ok)
        assertEquals(2 * 150L, testScheduler.currentTime - start) // one extra read (150 ms poll) each, nothing more
    }

    @Test
    fun `effort - an old confirmation line does not pass for a new one`() = runTest {
        val old = "⎿  Set effort level to high (this session only): …"
        scripted(old, effortPicker, old)
        assertEquals("unconfirmed", control.setEffort("server/t5", "high").why)
    }

    @Test
    fun `effort and model in a terminal of 45 columns - the one level that shows, and a line of Claude Code's that is wrapped`() = runTest {
        val low = "  Effort\n\n                     low ›\n\n\n                Ultracode  off\n                tab to toggle\n\n  ←/→ to adjust · s to use this session\n  only · enter to save · esc to cancel"
        scripted("❯ ", low, "❯ /effort\n  ⎿  Set effort level to high (this session\n     only): Comprehensive implementation with\n     extensive testing and documentation")
        assertTrue(control.setEffort("server/t5", "high").ok)
        assertEquals(listOf("keys", "t5", "right", "right", "s"), server.execs.map(::args).last { it[0] == "keys" })

        val rows = "  Select model\n\n  ❯ 1. Default           ✔  Use the default\n       (recommended)        model\n                            (currently Opus\n                            5.6)\n" +
            "    2. Opus                 Opus 5.6\n    3. Haiku                Haiku 5.5\n\n  $4/$20 per Mtok"
        scripted("❯ ", rows, "❯ /model\n  ⎿  Set model to Haiku 5.5 for this session\n     only")
        assertTrue(control.setModel("server/t5", "Haiku", "Haiku 5.5").ok)
        assertEquals(listOf("keys", "t5", "down", "down", "s"), server.execs.map(::args).last { it[0] == "keys" })
    }

    @Test
    fun `effort - an old line that scrolls away as the new one comes does not hide it`() = runTest {
        // Two changes there and back fill a low terminal. One such line before and one after was 「No sign that it went through」 (2026-12-24).
        val old = "⎿  Set effort level to high (this session only): …\n❯ /effort\n"
        val between = "⎿  Set effort level to low (this session only): …"
        scripted(old + between, effortPicker, "$between\n❯ /effort\n⎿  Set effort level to high (this session only): …\n❯ ")
        assertTrue(control.setEffort("server/t5", "high").ok)
        scripted(old + between, effortPicker, old + between)
        assertEquals("unconfirmed", control.setEffort("server/t5", "high").why, "nothing new")
    }

    /** The input box with [above] right over it, as Claude Code draws it. */
    private fun box(vararg above: String, name: String = "") = (above.toList() + listOf("─".repeat(20) + name, "❯ ", "─".repeat(24), "  ? for shortcuts")).joinToString("\n")

    private suspend fun ultracode(on: Boolean) = control.setUltracode("server/t5", on, control.reading("server/t5"))

    @Test
    fun `ultracode - by its command, no picker and no Enter in one, and done once it shows`() = runTest {
        val off = box("● All right.", "", "        ◐ medium · /effort")
        scripted(off, off, box("❯ /effort ultracode on", "  ⎿  Ultracode on (this session only): …", "", "   ◐ medium · ultracode · /effort", name = " ultracode ─"))
        assertTrue(ultracode(true).ok)
        val sent = server.execs.map(::args).filter { it[0] != "read" }
        assertEquals(listOf(listOf("send", "t5", java.util.Base64.getEncoder().encodeToString("/effort ultracode on".toByteArray()))), sent)
    }

    @Test
    fun `ultracode - the same words in an answer, or an answer to the command from before, do not pass for it`() = runTest {
        val said = box("❯ what does it say?", "● Ultracode on (this session only): dynamic workflows", "  ⎿  Ultracode on (this session only)", "", "✻ Cooked for 1s", "", "        ◐ medium · /effort")
        scripted(said, said)
        assertEquals("unconfirmed", ultracode(true).why)
        // A session named ultracode, whose input box comes back from under a menu.
        scripted("  Select model\n\n  ❯ 1. Default", box("● Done.", "", name = " ultracode ─"))
        assertEquals("unconfirmed", ultracode(true).why)
        scripted(box("● Done.", ""), box("● Done.", "", name = " ultracode ─"))
        assertTrue(ultracode(true).ok, "it was not there before the command")
        val old = box("❯ /effort ultracode on", "  ⎿  Ultracode on (this session only): …", "", "❯ go", "● Done.", "", "✻ Cooked for 1s", "")
        scripted(old, old)
        assertEquals("unconfirmed", ultracode(true).why)
    }

    @Test
    fun `ultracode - another conversation in its place - nothing goes there, and what stands there is not this one's`() = runTest {
        fun talk(id: String?, pid: Long = 4720) = Session("server/t5", foreground = "claude", foregroundPid = pid, conversation = id?.let { SessionConversation(AgentKind.CLAUDE, it) })
        val on = box("❯ /effort ultracode on", "  ⎿  Ultracode on (this session only): …", "", "   ◐ medium · ultracode · /effort")
        val (a, other) = "0a4f37d4-1111-4222-8333-444455556666" to "0a4f37d4-1111-4222-8333-444455557777"
        var current: Session? = talk(a)
        val known = SessionControl({ server }, scheduler.timeSource, startsIn = { HcSystem }, state = { WatchState(sessions = mapOf("server/t5" to current!!)) })
        scripted(on)
        val screen = server.reply("sys.argv[1])))' x read t5")
        for ((shown, now) in listOf(talk(a) to talk(other), talk(a) to talk(a, 4721), talk(null) to talk(other))) {
            for (atOnce in listOf(true, false)) {
                current = if (atOnce) now else shown; server.execs.clear()
                server.reply = { current = now; screen } // at the latest while the phone looks
                assertEquals("changed", known.setUltracode("server/t5", true, shown).why)
                assertEquals(listOf(true), server.execs.map { " read t5" in it }, "looked, and sent nothing")
            }
        }
        for ((shown, later, ok) in listOf(Triple(talk(a), talk(other), false), Triple(talk(a), talk(a), true), Triple(talk(null), talk(a), true))) {
            current = shown
            server.reply = { cmd -> if (" send t5 " in cmd) { current = later; """{"sct":"done","ok":true}""" } else screen }
            assertEquals(ok, known.setUltracode("server/t5", true, shown).ok, "$shown $later")
        }
    }

    @Test
    fun `ultracode - where it is not to be had the reason comes along, in Claude Code's words`() = runTest {
        val words = "Ultracode needs dynamic workflows turned on (see /config)."
        val once = arrayOf("❯ /effort ultracode on", "  ⎿  $words", "")
        for (screens in listOf(
            listOf(box("● Hi."), box(*once)), listOf(box(*once), box(*once), box(*once, *once)),
            listOf(box("  line"), box("  line", "     $words")), // at work it is a notice
        )) {
            scripted(*screens.toTypedArray())
            val r = ultracode(true)
            assertEquals(Triple(false, "not_taken", words), Triple(r.ok, r.why, r.message), screens.last())
        }
        // A second notice looks just like the first, which may still stand there as the command is on its way.
        val notice = box("  line", "     $words")
        scripted(notice, notice)
        assertEquals("unconfirmed", ultracode(true).why)
        val stood = box(*once)
        scripted(stood, stood, box(*once, "❯ /effort ultracode on", "  ⎿  Ultracode on (this session only): …", ""))
        assertTrue(ultracode(true).ok, "a refusal from before does not pass for this one")
    }

    @Test
    fun `no picker on screen - Esc, nothing else pressed`() = runTest {
        scripted("", "❯ ")
        assertEquals("picker", control.setEffort("server/t5", "high").why)
        assertEquals(listOf("keys", "t5", "esc"), server.execs.map(::args).last())
    }

    @Test
    fun `a picker is waited for by the clock, 8 s, however long a look at the terminal takes on the way`() = runTest {
        // Only the pauses between the looks were counted: a slow link made 32 s of the 4, on a fast one a picker that came late was missed.
        for ((answer, waited) in listOf(0L to 8_100L, 60L to 8_040L, 1_000L to 9_050L)) {
            server.answerMs = answer
            scripted("", "❯ ")
            val start = testScheduler.currentTime
            assertEquals("picker", control.setEffort("server/t5", "high").why)
            // Before the wait: the screen as it was, and the command. After it: Esc.
            assertEquals(waited, testScheduler.currentTime - start - 3 * answer, "$answer ms for an answer")
        }
        server.answerMs = 0
        val shown = scripted("❯ ")
        launch { delay(7_500); shown[0] = modelPicker }
        assertEquals(listOf("Haiku"), control.models("server/t5")?.options?.filter { it.current }?.map { it.label }, "one that takes 7.5 s to come up")
    }

    /**
     * An Antigravity terminal on the fake machine: /model and /effort open a picker there, the arrows move in it, Enter takes
     * what the cursor is on, for every session, and Esc leaves it as it was. [typed] = all that reached it, in order.
     */
    private inner class AgyTerminal(var refuses: String? = null, var draws: Boolean = true, var takesEnter: Boolean = true) {
        val models = listOf("Gemini 4 Neon", "Gemini 4 Carbon", "Claude Opus 5.5")
        val efforts = listOf("low", "medium", "high")
        var model = 1
        var effort = 1
        val typed = mutableListOf<String>()
        /** Whether the app said that it is at a picker, as each of these came. */
        val driven = mutableListOf<Boolean>()
        /** The command whose picker is open. */
        var up: String? = null
        private var at = 0

        private fun effortRow(chosen: Int) = efforts.indices.joinToString("───") { if (it == chosen) "◉" else if (it < chosen) "●" else "○" } + "\n" + efforts.joinToString("   ")
        private val foot = "Keyboard: ↑/↓ Navigate  ←/→ Effort  enter Select  esc Go Back"
        private val screen get() = when (up.takeIf { draws }) {
            "/model" -> "Switch Model\n\n" + models.withIndex().joinToString("\n") { (i, m) -> (if (i == at) "> " else "  ") + m + if (i == model) "   (current)" else "" } + "\n\n  Effort  ◂ ${effortRow(effort)}\n\n$foot"
            "/effort" -> "Set Effort\n\n  ◂ ${effortRow(at)}\n\n$foot"
            else -> "> \n? for shortcuts"
        }

        init {
            server.reply = { cmd ->
                val words = args(cmd)
                fun done(more: String = "") = """{"sct":"done","ok":true$more}"""
                when (words[0]) {
                    "agy_command" -> {
                        type(plain(words[2]))
                        // The helper types nothing where a picker is up already, or the session is at work.
                        val why = refuses ?: "menu".takeIf { up != null }
                        if (why == null) { up = plain(words[2]); at = if (up == "/model") model else effort }
                        why?.let { """{"sct":"done","ok":false,"why":"$it"}""" } ?: done()
                    }
                    "keys" -> { type(words.drop(2).joinToString(" ")); words.drop(2).forEach(::press); done() }
                    "read" -> done(""","text":"${screen.replace("\n", "\\n")}"""")
                    else -> error(cmd)
                }
            }
        }

        private fun type(what: String) { typed += what; driven += control.isAgyPickerRunning() }

        private fun press(key: String) {
            when (key) {
                "up", "left" -> at--
                "down", "right" -> at++
                "esc" -> up = null
                "enter" -> if (takesEnter) { if (up == "/model") model = at else effort = at; up = null }
                else -> error(key)
            }
        }
    }

    @Test
    fun `Antigravity's models are read off its picker, which is closed again (D240)`() = runTest {
        val terminal = AgyTerminal()
        val menu = control.agyModelMenu("server/t5")!!
        assertEquals(terminal.models to listOf(1), menu.options.map { it.label } to menu.options.indices.filter { menu.options[it].current })
        assertEquals(Triple(1, listOf("low", "medium", "high"), 1), Triple(menu.cursor, menu.efforts, menu.effortCursor))
        assertEquals(listOf(listOf("/model", "esc"), null), listOf(terminal.typed, terminal.up))
        // The session shows no menu of a person's while the app is at it.
        assertEquals(listOf(true, true) to false, terminal.driven to control.isAgyPickerRunning())
    }

    @Test
    fun `an Antigravity model or effort is picked from where the cursor stands, with Enter, done once the picker is gone (D240)`() = runTest {
        val terminal = AgyTerminal()
        for ((label, keys) in listOf("Claude Opus 5.5" to "down enter", "Gemini 4 Neon" to "up up enter", "Gemini 4 Neon" to "enter")) {
            terminal.typed.clear()
            assertEquals(ActionResult(true, null, null, emptyList()), control.setAgyModel("server/t5", label))
            assertEquals(listOf(listOf("/model", keys), label, null), listOf(terminal.typed, terminal.models[terminal.model], terminal.up))
        }
        for ((level, keys) in listOf("high" to "right enter", "low" to "left left enter")) {
            terminal.typed.clear()
            assertTrue(control.setAgyEffort("server/t5", level).ok)
            assertEquals(listOf(listOf("/effort", keys), level, null), listOf(terminal.typed, terminal.efforts[terminal.effort], terminal.up))
        }
        assertEquals(0L, testScheduler.currentTime, "no fixed wait")
    }

    @Test
    fun `an Antigravity picker that does not do as expected is left with Esc, and nothing is pressed where none shows (D240)`() = runTest {
        suspend fun check(terminal: AgyTerminal, why: String?, typed: List<String>, ms: Long, act: suspend () -> ActionResult) {
            val start = testScheduler.currentTime
            assertEquals(why, act().why)
            assertEquals(Triple(typed, 1 to 1, false), Triple(terminal.typed.toList(), terminal.model to terminal.effort, control.isAgyPickerRunning()))
            assertEquals(ms, testScheduler.currentTime - start, "$typed")
        }
        val wait = 8_100L // a look every 150 ms, the last once 8 s are over
        check(AgyTerminal(), "picker", listOf("/model", "esc"), wait) { control.setAgyModel("server/t5", "Gemini 5") }
        check(AgyTerminal(), "picker", listOf("/effort", "esc"), wait) { control.setAgyEffort("server/t5", "max") }
        // It took Enter, and nothing says so.
        check(AgyTerminal(takesEnter = false), "unconfirmed", listOf("/model", "down enter", "esc"), wait) { control.setAgyModel("server/t5", "Claude Opus 5.5") }
        check(AgyTerminal(takesEnter = false), "unconfirmed", listOf("/effort", "left enter", "esc"), wait) { control.setAgyEffort("server/t5", "low") }
        // Never seen, not in the 3 s before Esc either. Odd: what may still come up then stays.
        val unseen = AgyTerminal(draws = false)
        check(unseen, "picker", listOf("/model"), wait + 3_000) { control.setAgyModel("server/t5", "Claude Opus 5.5") }
        assertEquals("/model", unseen.up)
        // Someone has opened one at the terminal, or the session is at work: not ours to close.
        for (why in listOf("menu", "input")) {
            check(AgyTerminal(refuses = why), why, listOf("/model"), 0) { control.setAgyModel("server/t5", "Claude Opus 5.5") }
            check(AgyTerminal(refuses = why), why, listOf("/effort"), 0) { control.setAgyEffort("server/t5", "low") }
            assertEquals(listOf(null, listOf("/model")), AgyTerminal(refuses = why).let { listOf(control.agyModelMenu("server/t5"), it.typed) })
        }
    }

    @Test
    fun `one Antigravity picker at a time - the next opens once the last is seen gone (D240)`() = runTest {
        val terminal = AgyTerminal()
        server.answerMs = 30
        val asked = listOf(async { control.agyModelMenu("server/t5") != null }, async { control.setAgyEffort("server/t5", "high").ok }, async { control.agyModelMenu("server/t6") != null })
        assertEquals(listOf(true, true, true), asked.map { it.await() })
        // For all sessions together, on whatever machine they are.
        assertEquals(listOf("/model", "esc", "/effort", "right enter", "/model", "esc"), terminal.typed)
        assertEquals(null, terminal.up)
    }

    @Test
    fun `an Antigravity picker is closed though the one who asked for it has gone (D240)`() = runTest {
        // While the command is still under way, with the picker up, and between the look at it and Esc.
        for (after in listOf(10L, 40L, 70L)) {
            val terminal = AgyTerminal()
            server.answerMs = 30
            val read = async { control.agyModelMenu("server/t5") }
            advanceTimeBy(after)
            read.cancelAndJoin()
            assertEquals(listOf(listOf("/model", "esc"), null, false), listOf(terminal.typed, terminal.up, control.isAgyPickerRunning()), "$after ms")
        }
    }

    @Test
    fun `the machine goes away with an Antigravity picker open - it is told as no picker, and stays open there (D240)`() = runTest {
        val terminal = AgyTerminal()
        var up = true
        val control = SessionControl({ server.takeIf { up } }, scheduler.timeSource)
        val opening = server.reply
        server.reply = { cmd -> opening(cmd).also { up = false } }
        // Odd: neither 「offline」, nor closed once the machine is back.
        assertEquals("picker", control.setAgyModel("server/t5", "Claude Opus 5.5").why)
        up = true
        assertEquals(listOf(listOf("/model"), "/model", false), listOf(terminal.typed, terminal.up, control.isAgyPickerRunning()))
    }

    @Test
    fun `a page of Codex's or Antigravity's that does not come is none, which keeps what the phone shows`() = runTest {
        val ready = """{"state":"ready","id":"$sid","from":0,"to":9}"""
        server.reply = { ready }
        assertEquals(listOf(9L, 9L), listOf(control.codexPage("server/t5", null, -1)?.to, control.agyPage("server/t5", sid, 9, 20)?.to))
        assertEquals(listOf(listOf("page", "t5", "-", "-1", "-1"), listOf("page", "t5", sid, "9", "20")), server.execs.map(::args))
        for (reply in listOf<(String) -> String>({ "" }, { "Traceback (most recent call last):" }, { error("connection reset") })) {
            server.reply = reply
            assertEquals(listOf(null, null), listOf(control.codexPage("server/t5", null, -1), control.agyPage("server/t5", null, -1)))
        }
        assertEquals(listOf(null, null), listOf(control.codexPage("nas/t5", null, -1), control.agyPage("nas/t5", null, -1)))
        server.reply = { """{"state":"unavailable"}""" }
        assertEquals("unavailable" to "unavailable", control.codexPage("server/t5", null, -1)?.state to control.agyPage("server/t5", null, -1)?.state)
    }

    @Test
    fun `a quota that takes too long is none, and what asks for it ends with its stream`() = runTest {
        val asks = listOf<Triple<String, Long, suspend () -> Any?>>(
            Triple(CodexTranscript.accountUsage(listOf("t5", "t6")), 18_000L) { control.codexUsage("server", listOf("t5", "t6")) },
            Triple(AgyTranscript.accountUsage(listOf("t5", "t6")), 20_000L) { control.agyUsage("server", listOf("t5", "t6")) },
        )
        for ((asked, ms, ask) in asks) {
            val agent = args(asked).joinToString(" ")
            val start = testScheduler.currentTime
            assertEquals(listOf(null, ms), listOf(ask(), testScheduler.currentTime - start), agent)
            assertEquals(RemoteCommand.untilStdinCloses(asked), server.streams.last().command)
            // The first line is the answer, the stream is not waited for.
            val answered = async { ask() }
            advanceTimeBy(1_000)
            server.streams.last().say("""{"defaultProfile":"p","profiles":{"p":{"status":"retry"}},"terminals":{"t5":"p"}}""")
            assertEquals(true, answered.await().toString().contains("defaultProfile=p"), agent)
            for (broken in listOf<(FakeSsh.Stream) -> Unit>({ it.say("Traceback (most recent call last):") }, { it.drop() })) {
                val gone = async { ask() }
                advanceTimeBy(1_000)
                broken(server.streams.last())
                assertEquals(null, gone.await(), agent)
            }
        }
        assertEquals(listOf(null, null), listOf(control.codexUsage("nas", emptyList()), control.agyUsage("nas", emptyList())))
    }

    @Test
    fun `last answer - read on its own machine when linked, else through the watching machine by name (D124)`() = runTest {
        server.reply = { """{"sct":"last","text":"D86 넣었어"}""" }
        assertEquals("D86 넣었어", control.lastAnswer("server/t5", relay = "server"))
        assertTrue(server.execs.last().contains("sys.argv[1])))' ") && !server.execs.last().startsWith("ssh "))

        assertEquals("D86 넣었어", control.lastAnswer("desk/t11", relay = "server")) // desk not linked: via server
        assertTrue(server.execs.last().startsWith("ssh -o BatchMode=yes -o ConnectTimeout=5 -o StrictHostKeyChecking=yes desk '"))
        assertEquals(null, control.lastAnswer("desk/t11", relay = null))

        server.reply = { error("ssh: connect to host desk: timed out") }
        assertEquals(null, control.lastAnswer("desk/t11", relay = "server"))
    }

    private val modelPicker = listOf(
        "  Select model", "    1. Default (recommended)  Sonnet 5.5 · Efficient for routine tasks",
        "    2. Sonnet                 Sonnet 5.5 · Efficient for routine tasks",
        "  ❯ 3. Haiku ✔                Haiku 5.5 · Fastest for quick answers",
        "  ◐ Medium effort (default) ←/→ to adjust", "  s to use this session only · Enter to save · Esc to cancel",
    ).joinToString("\n")
    private val switchWarning = "  Switch model?\n  Your next response will be slower\n\n  ❯ 1. Yes, switch to Sonnet 5.5\n    2. No, go back\n  Enter to confirm · Esc to cancel"

    @Test
    fun `model - Claude Code's switch warning stops the change and is answered from the app (2026-12-03)`() = runTest {
        scripted("", modelPicker, switchWarning)
        val asked = control.setModel("server/t5", "Sonnet", "Sonnet 5.5")
        assertEquals("confirm" to "Your next response will be slower", asked.why to asked.text)

        scripted(switchWarning, "⎿  Set model to Sonnet 5.5 for this session only")
        assertTrue(control.confirmSwitch("server/t5", "Sonnet 5.5", yes = true).ok)
        assertEquals(listOf("keys", "t5", "1"), server.execs.map(::args).last { it[0] == "keys" })

        server.execs.clear()
        scripted(switchWarning, modelPicker)
        assertTrue(control.confirmSwitch("server/t5", "Sonnet 5.5", yes = false).ok)
        assertEquals(listOf(listOf("keys", "t5", "esc"), listOf("keys", "t5", "esc")), server.execs.map(::args).filter { it[0] == "keys" })

        scripted("❯ ") // the warning is gone meanwhile: nothing pressed
        server.execs.clear()
        assertEquals("changed", control.confirmSwitch("server/t5", "Sonnet 5.5", yes = true).why)
        assertTrue(server.execs.map(::args).none { it[0] == "keys" })
    }

    @Test
    fun `files go to ~ yorahm-files session, names kept but made path-safe (D14 D245)`() = runTest {
        val path = control.upload("server/t5", "chat/bot", "../사진 \"1\".jpg", "x".byteInputStream())!!
        // ../ cannot climb out: slashes become _, leading dots go. So does a blank: Codex takes no path with one for a picture (0.179).
        assertTrue(Regex("/home/u/yorahm-files/chat_bot/\\d{8}-\\d{6}-_사진__1_\\.jpg").matches(path), path)
        val out = java.io.ByteArrayOutputStream()
        assertEquals(1L, control.download("server/t5", path, out))
        assertEquals(null, control.upload("nas/t8", null, "a", "x".byteInputStream())) // waits, then gives up
    }

    @Test
    fun `the session on screen does not ring, others do (D99)`() {
        val alert = Alert("server/t5", DisplayState.DONE, 3)
        assertFalse(NotificationPlan.shouldAlert(alert, viewing = setOf("server/t5")))
        assertFalse(NotificationPlan.shouldAlert(alert, viewing = setOf("nas/t8", "server/t5"))) // two panes on a wide screen
        assertTrue(NotificationPlan.shouldAlert(alert, viewing = setOf("server/t6")))
        assertTrue(NotificationPlan.shouldAlert(alert, viewing = emptySet()))
    }
}
