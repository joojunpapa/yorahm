package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.Prompt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the machine makes of the screens of Codex and Antigravity (D257), and what it presses there: through real python3, against a fake hc. */
class AgentActionsTest {
    /** The fake terminal shows [screen]; [later] = what it shows at its second, third… read. [size] = columns and rows. */
    private fun terminal(
        screen: String, agent: String = "codex", state: String = "idle", kind: String? = null, later: List<String> = emptyList(), size: Pair<Int, Int> = 120 to 40, slow: Map<String, List<Double>> = emptyMap(),
        sends: List<String> = emptyList(),
    ) = FakeHome().apply {
        val app = if (agent == "agy") "antigravity" else agent
        fun read(text: String) = "{\"text\":" + JsonPrimitive(text) + "}"
        recordingHc(
            mapOf(
                "read" to read(screen),
                "get" to """{"address":"t5","state":"live","turn":4,"cols":${size.first},"rows":${size.second},"foreground":{"name":"$agent","pid":1},"status":{"app":"$app","state":"$state"${kind?.let { ""","kind":"$it"""" }.orEmpty()}}}""",
            ) + listOfNotNull(sends.firstOrNull()?.let { "send" to it }),
            later = mapOf("read" to later.map(::read), "send" to sends.drop(1)).filterValues { it.isNotEmpty() }, slow = slow,
        )
    }

    /** The terminal of a program that ran, with what hc said then. */
    private fun ran(moment: AgentScreens.Moment, screen: String = moment.screen) = FakeHome().apply { recordingHc(mapOf("read" to "{\"text\":" + JsonPrimitive(screen) + "}", "get" to moment.hc.toString())) }
    private fun FakeHome.result(command: String) = ActionResult.parse(run(command).joinToString("\n"))
    private val FakeHome.argvs get() = hcCalls.map { line -> (Json.parseToJsonElement(line) as JsonArray).map { (it as JsonPrimitive).content } }
    /** What reached the terminal: the keys pressed, and words pasted+entered (or sent) as 「> words」. */
    private val FakeHome.typed get(): List<String> {
        val calls = argvs.filter { "--if" !in it && it[0] in setOf("paste", "keys", "send") }
        val out = mutableListOf<String>()
        var i = 0
        while (i < calls.size) {
            val a = calls[i]
            when {
                a[0] == "paste" && i + 1 < calls.size && calls[i + 1][0] == "keys" && calls[i + 1].subList(2, calls[i + 1].size - 1) == listOf("enter") -> {
                    out.add("> " + a[2]); i += 2
                }
                a[0] == "keys" -> { out.add(a.subList(2, a.size - 1).joinToString(" ")); i++ }
                a[0] == "send" -> { out.add("> " + a[a.size - 2]); i++ }
                else -> i++
            }
        }
        return out
    }
    private val nothing = emptyList<String>()
    private fun sideBySide(cases: MutableList<() -> Unit>.() -> Unit) = buildList(cases).parallelStream().forEach { it() }

    private fun size(name: String) = Regex("(\\d+)x(\\d+)$").find(name)?.destructured?.let { (cols, rows) -> cols.toInt() to rows.toInt() } ?: (120 to 40)
    private fun screen(agent: String, name: String) = if (agent == "codex") AgentScreens.codex(name) else AgentScreens.agy(name)
    /** What the phone gets of a terminal that shows [text]. */
    private fun look(text: String, agent: String = "codex", state: String = "idle", kind: String? = null, size: Pair<Int, Int> = 120 to 40) =
        terminal(text, agent, state, kind, size = size).result(ActionCommands.look("t5")).agent!!
    private fun asked(text: String, agent: String = "codex", kind: String = "permission", size: Pair<Int, Int> = 120 to 40) = look(text, agent, "blocked", kind, size)
    private fun ok(agent: String, dialog: String?, vararg keys: String) =
        if (agent == "codex") ActionCommands.codexKeys("t5", dialog, keys.toList()) else ActionCommands.agyKeys("t5", dialog, keys.toList())

    @Test
    fun `a message goes to Codex and Antigravity while they talk, at work too, never into what stands in place of the input box (D118)`() {
        if (!FakeHome.available) return
        val send = ActionCommands.send("t5", "please also run the tests")
        sideBySide {
            val drafts = setOf(
                "working", "working-32", "working-scrolled", "working-queued", "scrolled-up", "scrolled-up-warning",
                "draft-between-rules", "typed-command", "suggestions", "suggestions-skill", "experimental-saving",
                "selected-text", "side-pane",
            )
            for ((agent, names) in listOf("codex" to AgentScreens.CODEX_TALKS, "agy" to AgentScreens.AGY_TALKS)) for (name in names) for (state in listOf("idle", "working")) add {
                val home = terminal(screen(agent, name), agent, state)
                val r = home.result(send)
                val hasDraft = (agent == "codex" && name in drafts) || (agent == "agy" && name == "draft")
                if (hasDraft) {
                    assertEquals("draft" to nothing, r.why to home.typed, "$agent $name")
                } else {
                    assertTrue(r.ok, "$agent $name (why=${r.why})")
                    assertEquals(listOf("> please also run the tests"), home.typed, "$agent $name")
                }
            }
            for ((agent, names) in listOf("codex" to AgentScreens.CODEX_MENUS, "agy" to AgentScreens.AGY_MENUS)) for (name in names) add {
                val home = terminal(screen(agent, name), agent, size = size(name))
                val refused = home.result(send)
                assertEquals("menu" to nothing, refused.why to home.typed, "$agent $name")
                // What stood there comes back, for the phone to show with its keys.
                assertTrue(refused.agent!!.let { it.menu && it.text.isNotBlank() }, "$agent $name")
                assertEquals("menu", home.result(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")).why, "$agent $name")
            }
        }
    }

    @Test
    fun `a numbered list someone left in Codex's input box is words, never a menu`() {
        if (!FakeHome.available) return
        val list = listOf("1. Give the password field a label", "2. Add a test for it.")
        val ticks = listOf("[ ] the label", "[ ] the test")
        // So long that no foot is left under it: two thirds of the terminal, less the empty row over and under it.
        val low = AgentScreens.TALK + "› " + (1..8).joinToString("\n  ") { "$it. Look at module $it." }
        val long = AgentScreens.TALK + "› " + (1..12).joinToString("\n  ") { "$it. Look at module $it." } + "\n\n  Run everything before you commit."
        // The status line as someone has set it: one thing in it, or nothing.
        val foot = AgentScreens.codex("idle").lines().takeLast(2).joinToString("\n")
        val own = listOf("  GPT-6.3-Astra", " ".repeat(26) + "100% context left").map { AgentScreens.draft(list).replace(foot, it).also { t -> check(t.endsWith(it)) } }
        val cases = listOf(
            AgentScreens.draft(list) to (120 to 40), AgentScreens.draft(ticks) to (120 to 40), AgentScreens.draft(list + "" + "Run everything before you commit.") to (120 to 40),
            AgentScreens.draft(list, "working") to (120 to 40), AgentScreens.draft(list, "scrolled-up") to (120 to 40), low to (120 to 16), long to (120 to 24),
        ) + own.map { it to (120 to 40) }
        sideBySide {
            for ((text, size) in cases) for (state in listOf("idle", "working")) add {
                val seen = look(text, state = state, size = size)
                assertFalse(seen.menu, text)
                val home = terminal(text, state = state, size = size)
                for (key in listOf("enter", "space", "esc")) assertEquals("changed", home.result(ok("codex", seen.dialog, key)).why, text)
                assertEquals("draft" to nothing, home.result(ActionCommands.send("t5", "hello")).why to home.typed, text)
            }
            // A list of Codex's own without hints it is known by: nothing under it or a sentence, or the cursor is not on its first row.
            val first = AgentScreens.codex("cannot-start").replace("› 2. Cancel", "  2. Cancel").replace("  1. Run", "› 1. Run").also { check("› 1. Run" in it) }
            for (text in listOf("slow-answer", "stopped", "cannot-start").map(AgentScreens::codex) + first) for (rows in listOf(16, 24, 40, 120)) add {
                assertTrue(look(text, size = 120 to rows).menu, "$rows rows\n$text")
                val home = terminal(text, state = "working", size = 120 to rows)
                assertEquals("menu" to nothing, home.result(ActionCommands.send("t5", "hello")).why to home.typed, "$rows rows\n$text")
            }
        }
        assertEquals("input", terminal(AgentScreens.draft(list)).result(ActionCommands.codexCommand("t5", "/model")).why)
    }

    @Test
    fun `whole terminals of a Codex that ran - a message goes where it reached the model, and nowhere else`() {
        if (!FakeHome.available) return
        sideBySide {
            for ((name, moment) in AgentScreens.CODEX_RAN) add {
                val home = ran(moment)
                val r = home.result(ActionCommands.send("t5", "please also run the tests"))
                val takes = name.startsWith("takes-")
                val hasDraft = name.startsWith("takes-draft-")
                val want = when {
                    hasDraft -> "draft" to nothing
                    takes -> null to listOf("> please also run the tests")
                    else -> "menu" to nothing
                }
                assertEquals(want, r.why to home.typed, name)
                if (!takes) assertTrue(r.agent!!.menu, name)
            }
            // A question in the middle of the terminal comes with its first line, and alone.
            for ((name, title) in listOf("full-access" to "Enable full access?", "full-access-queued-45x40" to "Enable full access?", "stop-and-retry-45x40" to "Stop this attempt and retry?")) add {
                val seen = ran(AgentScreens.CODEX_RAN.getValue(name)).result(ActionCommands.look("t5")).agent!!
                assertTrue(seen.menu && seen.text.trim().startsWith(title) && "Module" !in seen.text && seen.text.lines().any { it.startsWith("› 1. ") }, "$name\n${seen.text}")
            }
            // The person sends the model something else, or picks another one: after an error too.
            add {
                val home = ran(AgentScreens.CODEX_RAN.getValue("takes-after-an-error"))
                assertEquals(null to listOf("/ m o d e l enter"), home.result(ActionCommands.codexCommand("t5", "/model")).why to home.typed)
            }
        }
    }

    @Test
    fun `the name of the talk is no hint, a menu under it is one all the same`() {
        if (!FakeHome.available) return
        val moment = AgentScreens.CODEX_RAN.getValue("takes-draft-in-a-talk-named-like-a-hint")
        val status = "  GPT-6.3-Astra default · ~/demo · Make enter or esc close the dialog"
        val wrapped = moment.screen.replace(status, "  GPT-6.3-Astra default · ~/demo · Make enter\n  or esc close the dialog").also { check(it != moment.screen) }
        for (screen in listOf(moment.screen, wrapped)) {
            assertEquals("draft", ran(moment, screen).result(ActionCommands.send("t5", "hello")).why, screen)
            // Someone's words stand in the box: OK would send them.
            val home = ran(moment, screen)
            assertEquals("changed" to nothing, home.result(ok("codex", home.result(ActionCommands.look("t5")).agent!!.dialog, "enter")).why to home.typed)
        }
        // Where hc knows no name, the line is taken for a hint: the message is refused, not lost.
        val unnamed = AgentScreens.Moment(Json.parseToJsonElement(moment.hc.toString().replace("Make enter or esc close the dialog | ", "")) as JsonObject, emptyList(), moment.screen)
        assertEquals("menu", ran(unnamed).result(ActionCommands.send("t5", "hello")).why)
    }

    @Test
    fun `sent, and the pasted words do not appear in the box - Enter is never pressed`() {
        if (!FakeHome.available) return
        for ((agent, screen) in listOf("codex" to AgentScreens.codex("idle"), "agy" to AgentScreens.agy("idle"))) {
            // If the terminal never echoes the pasted text into the input box (e.g. a search swallowed it), Enter is not pressed.
            val stuck = terminal(screen, agent, later = listOf(screen))
            val r = stuck.result(ActionCommands.send("t5", "hello"))
            assertEquals(false to "changed", r.ok to r.why, agent)
            assertEquals(nothing, stuck.typed, agent)
            val okHome = terminal(screen, agent)
            assertEquals((true to null) to listOf("> hello"), okHome.result(ActionCommands.send("t5", "hello")).run { ok to why } to okHome.typed, agent)
        }
    }

    @Test
    fun `a message to a Codex that has just started waits for its input box and refuses a menu`() {
        if (!FakeHome.available) return
        val starting = "\n  >_ OpenAI Codex (v0.179.0)\n"
        val stars = AgentScreens.codex("stars")
        val ready = terminal(starting, later = listOf(stars, stars, stars.replace("Ask Codex to do anything", "hello"))).apply { recordingHc(afterKeys = mapOf("read" to listOf("{\"text\":${JsonPrimitive(stars)}}"))) }
        assertEquals(null, ready.result(ActionCommands.send("t5", "hello")).why)
        val menu = terminal(starting, later = listOf(AgentScreens.codex("models")))
        assertEquals("menu" to nothing, menu.result(ActionCommands.send("t5", "hello")).why to menu.typed, "someone has opened a menu meanwhile")
    }

    @Test
    fun `text selected with the mouse in Codex keeps no message out, a selection made with keys does`() {
        if (!FakeHome.available) return
        fun foot(text: String) = AgentScreens.codex("idle").let { t -> t.replace("  ? for shortcuts", "  $text").also { check(it != t) } }
        sideBySide {
            // Codex keeps the text selected once it is copied; what is pasted ends that.
            for (hint in listOf("⌃c copy · enter copy & follow · esc clear", "enter copy & follow · esc clear", "Earlier messages available.  ⌃c copy · enter copy & follow · esc clear")) {
                for (state in listOf("idle", "working")) add {
                    assertFalse(look(foot(hint), state = state).menu, hint)
                    val home = terminal(foot(hint), state = state)
                    assertTrue(home.result(ActionCommands.send("t5", "hello")).ok, hint)
                    assertEquals(listOf("> hello"), home.typed)
                }
                add { assertTrue(terminal(foot(hint)).result(ActionCommands.codexCommand("t5", "/model")).ok, hint) }
            }
            // Those are lost: the keys go to the selection, or into a search.
            for (hint in listOf("y/⌃c copy · enter copy & latest · esc clear", "y copy · esc clear", "Find: needle\n  ⌃c copy · enter copy & follow · esc clear")) add {
                assertTrue(look(foot(hint)).menu, hint)
                val home = terminal(foot(hint))
                assertEquals("menu" to nothing, home.result(ActionCommands.send("t5", "hello")).why to home.typed, hint)
            }
        }
    }

    @Test
    fun `the phone shows a menu or dialog with its keys, and nothing while the conversation has them`() {
        if (!FakeHome.available) return
        sideBySide {
            for ((agent, names) in listOf("codex" to AgentScreens.CODEX_TALKS + "shell-mode", "agy" to AgentScreens.AGY_TALKS + "bash-mode")) for (name in names) for (state in listOf("idle", "blocked")) add {
                // A request can be reported before it is drawn: the input box is still there, with what Codex writes under it.
                val text = screen(agent, name)
                val waits = agent == "codex" && state == "blocked" && Regex(" for shortcuts| to queue").find(text.trimEnd().lines().last()) == null
                val seen = look(text, agent, state)
                assertEquals(listOf(waits, null, waits), listOf(seen.menu, seen.request, seen.hidden), "$agent $name $state")
            }
            for ((agent, names) in listOf("codex" to AgentScreens.CODEX_MENUS, "agy" to AgentScreens.AGY_MENUS)) for (name in names) add {
                assertTrue(look(screen(agent, name), agent, size = size(name)).menu, "$agent $name")
            }
            // Codex is starting, or its page has no keys to name: nothing to press.
            for (text in listOf("demo$ codex", "")) add { assertFalse(look(text).menu, text) }
        }
        val text = look(AgentScreens.codex("statusline")).text
        assertTrue("  Configure Status Line" in text && text.endsWith("space toggle · ←/→ reorder · enter save · esc cancel"), text)
        // A page as long as the terminal: the row with the cursor is among what shows.
        val long = "  Resume a previous session\n\n" + (1..70).joinToString("\n") { (if (it == 3) "› " else "  ") + "● conversation $it" } + "\n\n enter resume   esc start new   ⌃c quit"
        assertTrue("› ● conversation 3" in look(long).text)
    }

    @Test
    fun `a question in the middle of the terminal has the keys, though the input box shows below it`() {
        if (!FakeHome.available) return
        val moment = AgentScreens.CODEX_RAN.getValue("full-access")
        fun seen(screen: String = moment.screen) = ran(moment, screen).result(ActionCommands.look("t5")).agent!!
        val korean = moment.screen.replace(Regex("(?m)^  Module (\\d+) has \\d+ tests and"), "  모듈 $1에 시험이 있어요").also { check(it != moment.screen) }
        assertTrue(seen(korean).menu, "letters of two columns stand beside it")
        val home = ran(moment)
        assertEquals("menu" to nothing, home.result(ActionCommands.codexCommand("t5", "/model")).why to home.typed)
        assertEquals(null to listOf("enter"), home.result(ok("codex", seen().dialog, "enter")).why to home.typed)
        // Not there where Codex would draw it, it is only talk about one.
        val talk = AgentScreens.codex("scrolled-up").replace("\n\n", "\n\n     Enable full access?\n\n     › 1. Yes, continue anyway\n       2. Cancel\n\n").also { check("Enable" in it) }
        assertFalse(look(talk).menu)
    }

    @Test
    fun `a pane beside the conversation is not read as its foot, and has the keys when it says so`() {
        if (!FakeHome.available) return
        val plan = AgentScreens.codex("idle").lines().let { rows -> rows.mapIndexed { i, row -> row.padEnd(100) + "│" + when (i) { 0 -> " PLAN.md    ×"; 1 -> " Snapshot"; rows.lastIndex -> " ⌃x s focus sidebar"; else -> "" } } }.joinToString("\n")
        assertFalse(look(plan).menu)
        assertTrue(terminal(plan).result(ActionCommands.send("t5", "hello")).ok)
        assertTrue(look(AgentScreens.codex("side-pane-new")).menu)
        // The list of agents on the left names its keys only while it has them. The conversation stands a blank behind the rule.
        val beside = AgentScreens.codex("agents-beside")
        assertTrue(look(beside).let { it.menu && "Investigate retry" in it.text && "Response row" !in it.text })
        val away = beside.replace("? help · esc back · ↑/↓ move …", " ".repeat(30)).also { check(it != beside) }
        assertFalse(look(away).menu)
        assertEquals("draft", terminal(away).result(ActionCommands.send("t5", "hello")).why)
        terminal(away.replace("Keep this draft", "Ask Codex to do anything")).result(ActionCommands.send("t5", "hello")).let { assertEquals(true to null, it.ok to it.why) }
        val exec = AgentScreens.codex("exec").lines()
        val right = away.lines().map { it.substringBefore('│') }.let { list -> List(exec.size) { i -> list.getOrElse(i) { "" }.padEnd(36) + "│ " + exec[i] } }
        for (request in listOf(exec.map { it.padEnd(100) + "│ notes.md" }, right)) {
            val text = asked(request.joinToString("\n")).text
            assertTrue("$ cat /tmp/readme.txt" in text && "│" !in text && "Investigate" !in text && "notes.md" !in text, text)
        }
    }

    @Test
    fun `a pane beside the conversation that takes no words has the keys, though the input box shows on its other side`() {
        if (!FakeHome.available) return
        val watched = AgentScreens.codex("watched-agent")
        // With text selected in it, the heading names no key.
        val selecting = watched.replace("esc close · Watch only", "           Watch only").replace("↑/↓ read · f3 find · ⌃x [ select", "⌃c copy · enter copy & follow · esc clear").also { check(it != watched) }
        val resizing = listOf("Resize · ←/h →/l · Shift+←/→ 10 cols · Enter/Esc done", "←/→ resize · Enter/Esc done").map { AgentScreens.codex("side-pane").replace(Regex("│  GPT-6.3-Astra default$"), "│  GPT-6.3-Astra default\n${" ".repeat(63)}│  $it") }
        for (text in listOf(watched, selecting) + resizing) {
            val home = terminal(text)
            assertEquals("menu" to nothing, home.result(ActionCommands.send("t5", "hello")).why to home.typed, text)
            assertTrue(look(text).menu, text)
        }
        val closing = AgentScreens.codex("close-side-chat")
        val seen = look(closing)
        assertTrue("Close “Fix cache”?" in seen.text && "parent-24" !in seen.text, seen.text)
        val home = terminal(closing)
        assertTrue(home.result(ok("codex", seen.dialog, "enter")).ok)
        assertEquals(listOf("enter"), home.typed)
        // Another chat than the one the phone asks about.
        val other = terminal(closing.replace("Fix cache", "Fix login"))
        assertEquals("changed" to nothing, other.result(ok("codex", seen.dialog, "enter")).why to other.typed)
        val narrow = closing.lines().mapIndexed { i, row -> row.substringBefore('│') + "│" + if (i == 0) " Resize to review · Esc to cancel" else "" }.joinToString("\n")
        assertTrue(look(narrow).menu)
    }

    @Test
    fun `a command of Antigravity's comes whole, and Allow and Deny answer that one (D181)`() {
        if (!FakeHome.available) return
        assertEquals("cd app\ngo vet ./...\ngo test ./..." to "check the module after the change", asked(AgentScreens.agy("command-lines"), "agy").request?.run { what to reason })
        assertEquals("go test ./..." to null, asked(AgentScreens.agy("command"), "agy").request?.run { what to reason })
        // The bar at the foot is the last thing there: a line of the talk that reads like it cuts nothing off.
        for (line in listOf("? for shortcuts", "esc to cancel  is what it says at the foot")) {
            val seen = asked(AgentScreens.agy("command").replace("All of them pass.", "$line\nAll of them pass."), "agy")
            assertEquals("go test ./..." to false, seen.request?.what to seen.hidden, line)
        }
        for (name in listOf("command", "command-45", "command-lines")) {
            val t = AgentScreens.agy(name)
            val seen = asked(t, "agy")
            assertEquals(Triple(seen.dialog, Prompt.Request.Act.RUN, false), Triple(seen.request?.dialog, seen.request?.act, seen.menu), "$name: a card with two buttons takes the place of the pad")
            for ((command, sent) in listOf(ActionCommands.agyAnswer("t5", seen.dialog, true) to "1", ActionCommands.agyAnswer("t5", seen.dialog, false) to "esc", ActionCommands.agyAnswer("t5", asked(AgentScreens.agy("file"), "agy").dialog, true) to null)) {
                val home = terminal(t, "agy", "blocked", "permission")
                assertEquals((if (sent == null) "stale" else null) to listOfNotNull(sent), home.result(command).why to home.typed, name)
                assertEquals("connect", home.argvs.first()[0], "hc's wait for a quiet terminal comes before the look")
            }
        }
        // One that was asked: its reason over it, the command in two rows, four choices. The bar at the foot goes on by itself.
        val moment = AgentScreens.AGY_RAN.getValue("command-188x50")
        val seen = ran(moment).result(ActionCommands.look("t5")).agent!!
        assertTrue(seen.request!!.run { reason!!.startsWith("The command uses `deploy send`") && "sleep 2" in what && "Run this command?" !in what && "Requesting" !in what }, "$seen")
        val home = ran(moment, moment.screen.replace("Neon · medium", "Neon · high").also { check(it != moment.screen) })
        assertEquals(null to listOf("1"), home.result(ActionCommands.agyAnswer("t5", seen.dialog, true)).why to home.typed)
        val next = ran(AgentScreens.Moment(Json.parseToJsonElement(moment.hc.toString().replace("\"turn\":9", "\"turn\":10")) as JsonObject, emptyList(), moment.screen))
        assertEquals("stale" to nothing, next.result(ActionCommands.agyAnswer("t5", seen.dialog, true)).why to next.typed, "the same words in the next turn")
        // Its own choices (D279): a rule that is kept for good says so.
        val git = "'git -C /home/user/demo status --short'"
        val other = ran(AgentScreens.AGY_RAN.entries.first { "status --short" in it.value.screen && "3. Yes" in it.value.screen }.value)
        val asks = other.result(ActionCommands.look("t5")).agent!!
        assertEquals(listOf("Yes, run command", "Yes, and always allow in this conversation for commands that start with $git", "Yes, and always allow for commands that start with $git (Persist to settings.json)", "No, cancel"), asks.request!!.choices)
        assertEquals(null to listOf("2"), other.result(ActionCommands.agyAnswer("t5", asks.dialog, asks.request.choices[1])).why to other.typed)
    }

    @Test
    fun `whole terminals of an Antigravity that ran - the bar at the foot is no part of a menu over it`() {
        if (!FakeHome.available) return
        for ((name, moment) in AgentScreens.AGY_RAN) {
            val home = ran(moment)
            val r = home.result(ActionCommands.send("t5", "hello"))
            assertEquals(if (name == "idle-45x40") null to listOf("> hello") else "menu" to nothing, r.why to home.typed, name)
        }
        val moment = AgentScreens.AGY_RAN.getValue("model-45x40")
        val seen = ran(moment).result(ActionCommands.look("t5")).agent!!
        assertTrue(seen.menu && "Switch Model" in seen.text && "used · reset" !in seen.text, seen.text)
        val later = ran(moment, moment.screen.replace("5h 0% used · reset 17:47", "5h 3% used · reset 18:05").also { check(it != moment.screen) })
        assertEquals(null to listOf("enter"), later.result(ok("agy", seen.dialog, "enter")).why to later.typed)
    }

    @Test
    fun `what was sent before stands under a rule too, and is no input box of Antigravity's - a request has its card, a menu the pad`() {
        if (!FakeHome.available) return
        // From the second message of a conversation on, in 1.6.4, over each of them, and in a wide terminal shorter than those of the box.
        fun sent(wide: Int = 60) = "─".repeat(wide) + "\n> go on\n\n● Edited 1 file (demo.py)\n\n"
        val script = "python3 /home/user/demo/check.py"
        // Its window in 1.6.4: a title over the rule, and the hints name neither Enter nor Esc.
        val window = "Command\n" + "─".repeat(188) + "\n\nReason: The script starts another program outside the folder\nand does not clean up behind it.\n\nRequesting permission for:\n\n   $script\n\nRun this command?\n" +
            "> 1. Yes, run command\n  2. Yes, and always allow in this conversation for commands that start with '$script'\n  3. Yes, and always allow for commands that start with '$script' (Persist to settings.json)\n  4. No, cancel\n\n" +
            "  ↑/↓ Navigate · tab Amend · ctrl+g edit/expand command · ctrl+r Review\nesc to cancel" + " ".repeat(120) + "auto · Gemini 4 Neon · medium"
        for (earlier in listOf(sent(), sent() + sent())) {
            val seen = asked(earlier + window, "agy", size = 188 to 71)
            assertEquals(listOf(script, "The script starts another program outside the folder and does not clean up behind it.", 4, false, false), listOf(seen.request?.what, seen.request?.reason, seen.request?.choices?.size, seen.hidden, seen.menu))
            assertEquals("go test ./..." to false, asked(earlier + AgentScreens.agy("command"), "agy").run { request?.what to hidden })
            assertEquals(true, look(earlier + AgentScreens.agy("model"), "agy").menu)
            // Its own box is one all the same.
            assertEquals(false, look(earlier + AgentScreens.agy("idle"), "agy").menu)
            assertEquals(null to listOf("> hello"), terminal(earlier + AgentScreens.agy("idle"), "agy").run { result(ActionCommands.send("t5", "hello")).why to typed })
        }
        // Of a request nothing stands there but its last choices: what it asks nobody has seen, so no OK.
        val foot = AgentScreens.agy("command").substringAfter("1. Yes, run command\n").replaceFirst("  2.", "> 2.").also { check(it.startsWith("> 2.")) }
        val rest = asked(foot, "agy", size = 120 to 6)
        assertEquals(listOf(null, true, true), listOf(rest.request, rest.hidden, rest.menu))
        assertEquals("hidden" to nothing, terminal(foot, "agy", "blocked", "permission", size = 120 to 6).run { result(ok("agy", rest.dialog, "enter")).why to typed })
        assertEquals("go test ./..." to false, asked(sent(45) + AgentScreens.agy("command-45"), "agy", size = 45 to 40).run { request?.what to hidden }, "where all rules are of one length")
    }

    @Test
    fun `lines the terminal hides - no Allow and no OK, a note instead, and the pad (D181)`() {
        if (!FakeHome.available) return
        sideBySide {
            val cut = listOf("exec-cut-80x14", "exec-cut-40x10", "exec-cut-40x8", "exec-cut-40x7", "exec-cut-no-key-80x14", "tool-long-value").map { "codex" to it } + listOf("agy" to "command-hidden", "agy" to "command-cut", "agy" to "command-editor-120x24")
            for ((agent, name) in cut) add {
                // The key is named as the terminal's system writes it.
                val t = screen(agent, name).replace("⌃g view all", "^a view all")
                val seen = asked(t, agent, size = size(name))
                assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu), name)
                val shown = t.lines().filter { "lines" in it || it.endsWith("...") }
                assertTrue(shown.isNotEmpty() && shown.all { it in seen.text }, "$name: the phone shows what the terminal does")
                val home = terminal(t, agent, "blocked", "permission", size = size(name))
                val allow = if (agent == "codex") ActionCommands.codexAnswer("t5", seen.dialog, true) else ActionCommands.agyAnswer("t5", seen.dialog, true)
                assertEquals("stale" to nothing, home.result(allow).why to home.typed, name)
                for (key in listOf("enter", "space")) assertEquals("hidden" to nothing, home.result(ok(agent, seen.dialog, key)).why to home.typed, name)
                assertEquals(null to listOf("esc"), home.result(ok(agent, seen.dialog, "esc")).why to home.typed, name)
            }
            // Too low even for the question: only the choices are left, or a command without its beginning.
            for ((agent, text) in listOf("codex" to AgentScreens.codex("exec-cut-40x7").removePrefix(AgentScreens.TALK).lines().drop(2).joinToString("\n"), "agy" to AgentScreens.agy("command").substringAfter("Requesting permission for:\n"))) add {
                val seen = asked(text, agent, size = 40 to 5)
                assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu), "$agent\n$text")
            }
            // 「...」 of the command's own, on terminals of every height; in a low one it cannot be told apart from what was cut.
            for (rows in listOf(24, 40, 60, 120)) add { assertFalse(asked(AgentScreens.agy("command-lines"), "agy", size = 120 to rows).hidden, "$rows rows") }
            add { assertTrue(asked(AgentScreens.agy("command-lines"), "agy", size = 120 to 15).hidden) }
            // A line of Korean is longer in bytes, which Antigravity counts: cut before the preview is full.
            add {
                val korean = AgentScreens.agy("command").replace("   go test ./...", ("   echo " + "가나다라 ".repeat(120)).chunked(80).joinToString("\n") + "...")
                assertTrue(asked(korean, "agy").hidden)
            }
            // Its editor for the whole command: no card, 1 would be a letter there, and no note where every line shows.
            for (command in listOf("go test ./...", "1. Yes, run command")) add {
                val seen = asked(AgentScreens.agy("command-editor-whole-120x24").replace("go test ./...", command), "agy", size = 120 to 24)
                assertEquals(listOf(null, false, true), listOf(seen.request, seen.hidden, seen.menu), command)
            }
        }
    }

    @Test
    fun `a command of Antigravity's cannot hide what it does behind lines that read like the dialog's own`() {
        if (!FakeHome.available) return
        val text = AgentScreens.agy("command").replace("   go test ./...", "   rm -r ~/work; cat <<EOF\n   Requesting permission for:\n   ls > 1. Yes, run command\n   EOF")
        val what = assertNotNull(asked(text, "agy").request).what
        for (part in listOf("rm -r ~/work", "EOF")) assertTrue(part in what, what)
    }

    @Test
    fun `OK is Enter in every dialog of Codex and Antigravity, whatever its text says`() {
        if (!FakeHome.available) return
        // 「for this session」 stands in the choices of some, and a narrow terminal wraps the foot of others.
        val asking = listOf(
            "permissions", "network", "patch", "tool", "tool-long-value", "form-narrow", "question", "question-timed", "question-words", "question-unanswered", "question-narrow",
            "trust", "trust-40x13", "folder-of-session", "folder-of-session-40x16", "update", "update-28x12", "new-model", "usage-limit", "plan-ready", "slow-answer",
            "stopped", "watched-agent", "close-side-chat",
        )
        // Esc picks there too: the new model, for every session from then on, or the folder of the session.
        val escPicks = setOf("new-model", "folder-of-session", "folder-of-session-40x16")
        sideBySide {
            // One of Codex's that hc calls a request needs its record for that (CodexRequestTest).
            for ((agent, names) in listOf("codex" to asking, "agy" to listOf("file", "question", "quota"))) for (name in names) for ((state, kind) in listOf("blocked" to "question", "blocked" to "permission", "idle" to null)) if (agent == "agy" || kind == null) add {
                val t = screen(agent, name)
                val dialog = look(t, agent, state, kind, size(name)).dialog
                for (key in listOf("down", "enter", "esc")) {
                    val home = terminal(t, agent, state, kind, size = size(name))
                    val refused = key == "esc" && name in escPicks
                    assertEquals(if (refused) "no-cancel" else null, home.result(ok(agent, dialog, key)).why, "$agent $name $state $key")
                    assertEquals(if (refused) nothing else listOf(key), home.typed, "$agent $name $state")
                }
            }
        }
    }

    @Test
    fun `a request without hints the app knows has the keys all the same`() {
        if (!FakeHome.available) return
        // Without a row to pick, what was sent last stands lowest with Codex's mark: the answer under it tells it from the input box. That
        // it asks at all is hc's word: without that a message would go in, as it does wherever nothing says otherwise.
        for ((agent, t) in listOf(
            "codex" to "  Something new is asked for here.\n\n› 1. Go ahead\n  2. Stop", "agy" to "  Something new is asked for here.\n\n> 1. Go ahead\n  2. Stop",
            "codex" to AgentScreens.TALK + "  Something new is asked for here.\n\n  y yes   n no",
        )) {
            val seen = asked(t, agent)
            assertTrue(seen.menu && "Something new" in seen.text, agent)
            for (key in listOf("enter", "esc")) {
                val home = terminal(t, agent, "blocked", "permission")
                val unknown = agent == "codex" && key == "enter"
                assertEquals((if (unknown) "hidden" else null) to (if (unknown) nothing else listOf(key)), home.result(ok(agent, seen.dialog, key)).why to home.typed, "$agent $key")
            }
        }
        // Enter and Esc given to other keys: what it asks stands over the choices.
        fun otherKeys(name: String) = AgentScreens.codex(name).let { t -> t.replace("Press enter to confirm or esc to cancel", "Press ⌃j to confirm or ⌃g to cancel").also { check(it != t) } }
        assertTrue(asked(otherKeys("permissions")).menu)
        assertTrue(asked(otherKeys("exec")).menu)
        // Reported, not drawn yet: what someone is typing is still there.
        assertFalse(asked(AgentScreens.draft(listOf("1. Give the password field a label", "2. Add a test for it."))).menu)
    }

    @Test
    fun `what Codex asks before its first word is a page with keys - all of it is on the terminal, and nothing on a record of Codex's`() {
        if (!FakeHome.available) return
        val trust = AgentScreens.codex("trust").removePrefix(AgentScreens.TALK)
        // It has said nothing of itself yet, or that it is idle: a piece of its work reports what is asked.
        for (own in listOf("null", """{"app":"codex","state":"idle"}""")) {
            fun home() = terminal(trust).apply {
                recordingHc(mapOf("get" to """{"address":"t5","state":"live","turn":1,"foreground":{"name":"codex","pid":1},"status":$own,"records":{"startup/trust":{"app":"codex","kind":"permission","state":"blocked"}}}"""))
            }
            val seen = home().result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(true, false, null), listOf(seen.menu, seen.hidden, seen.request), own)
            home().run { assertEquals(null to listOf("enter"), result(ok("codex", seen.dialog, "enter")).why to typed, own) }
            home().run { assertEquals("menu" to nothing, result(ActionCommands.send("t5", "hello")).why to typed, own) }
            home().run { assertEquals("menu" to "", result(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")).why to attached, own) }
        }
        // The same page in the middle of a talk would be a request that the phone cannot show whole.
        assertEquals(true, asked(trust).hidden)
    }

    @Test
    fun `OK is s only where the foot of a model list offers it for this session (D199)`() {
        if (!FakeHome.available) return
        val scope = AgentScreens.codex("efforts").replace("enter default · s session", "enter scope · s session")
        val wrapped = AgentScreens.codex("efforts").replace("enter default · s session · esc back", "enter default · s\n  session · esc back")
        val cases = listOf("efforts" to "s", "efforts-advanced" to "s", "models-one-effort" to "s", "models" to "enter", "models-end" to "enter", "models-this-session" to "enter", "efforts-more" to "enter")
            .map { (name, key) -> AgentScreens.codex(name) to key } + listOf(scope to "s", wrapped to "s")
        for ((t, key) in cases) {
            val home = terminal(t)
            assertTrue(home.result(ok("codex", look(t).dialog, "enter")).ok)
            assertEquals(listOf(key), home.typed, t.lines().takeLast(12).joinToString("\n"))
        }
        assertTrue("OK · session · esc back" in look(AgentScreens.codex("efforts")).text)
    }

    @Test
    fun `Cancel is q on a page that only q closes, and nothing where Esc makes a choice`() {
        if (!FakeHome.available) return
        fun cancel(text: String) = terminal(text).let { it.result(ok("codex", look(text).dialog, "esc")).why to it.typed }
        for (name in listOf("transcript", "pager")) assertEquals(null to listOf("q"), cancel(AgentScreens.codex(name)), name)
        val model = AgentScreens.codex("new-model")
        for (foot in listOf("enter/esc confirm · ⌃c quit", "enter/esc continue · ⌃c quit", "↑/↓ choose · enter select · esc LM Studio · ⌃c exit")) assertEquals("no-cancel" to nothing, cancel(model.replace("enter/esc confirm · ⌃c quit", foot)), foot)
        assertEquals(null to listOf("esc"), cancel(AgentScreens.codex("usage-limit")), "「esc to continue working」 only leaves")
    }

    @Test
    fun `the pad - OK and Pick only on what the phone shows, every key of a request only for that one, nothing into the input box`() {
        if (!FakeHome.available) return
        fun pad(there: String, dialog: String?, key: String, state: String = "blocked", agent: String = "codex") =
            terminal(there, agent, state, "permission").let { it.result(ok(agent, dialog, key)).why to it.typed }
        val permissions = AgentScreens.codex("permissions")
        val shown = asked(permissions).dialog
        val moved = permissions.replace("› 1. Yes, grant", "  1. Yes, grant").replace("  2. Yes, grant", "› 2. Yes, grant").also { check(it != permissions) }
        for (key in listOf("enter", "space")) assertEquals("changed" to nothing, pad(moved, shown, key), "the cursor stands elsewhere than on the phone")
        for (key in listOf("down", "up", "esc")) assertEquals(null to listOf(key), pad(moved, shown, key))
        val network = AgentScreens.codex("network")
        for (key in listOf("enter", "down", "esc")) assertEquals("changed" to nothing, pad(network, shown, key), "another request")
        // What would be done stands in a block of its own, over the last three.
        val tool = AgentScreens.codex("tool-long-value")
        val other = tool.replace("Allow Calendar to create an event", "Allow Calendar to delete every event").also { check(it != tool) }
        assertEquals("changed" to nothing, pad(other, asked(tool).dialog, "enter"))
        // Another folder to trust: only the first of five blocks tells, for hc a request or not.
        val trust = AgentScreens.codex("trust")
        val folder = trust.replace("  /srv/remote/project/nested", "  /srv/remote/another/nested").also { check(it != trust) }
        for (state in listOf("blocked", "idle")) assertEquals("changed" to nothing, pad(folder, look(trust, state = state, kind = "permission").dialog, "enter", state))
        // The phone shows nothing of it yet.
        for (key in listOf("enter", "esc")) assertEquals("changed" to nothing, pad(permissions, null, key))
        // Reported, not drawn: the input box is still there, and someone's words in it.
        for (state in listOf("blocked", "idle", "working")) for (key in listOf("enter", "esc", "down")) {
            assertEquals("changed" to nothing, pad(AgentScreens.codex("working"), shown, key, state))
            assertEquals("changed" to nothing, pad(AgentScreens.agy("draft"), shown, key, state, "agy"))
        }
        // Over a menu keys that only move go as long as one is open; OK meant for one never picks in another.
        val (experimental, models) = listOf("experimental", "models").map(AgentScreens::codex)
        assertEquals("changed" to nothing, pad(models, look(experimental).dialog, "enter", "idle"))
        assertEquals(null to listOf("esc"), pad(models, look(experimental).dialog, "esc", "idle"))
        assertEquals("changed" to nothing, pad(AgentScreens.agy("model"), look(AgentScreens.agy("help"), "agy").dialog, "enter", "idle", "agy"))
        // A countdown and an age run on by themselves, and so may the talk over a menu.
        val timed = AgentScreens.codex("question-timed")
        assertEquals(null to listOf("enter"), pad(timed.replace("1m 00s", "48s"), look(timed).dialog, "enter", "idle"))
        val agents = AgentScreens.codex("agents")
        assertEquals(null to listOf("enter"), pad(agents.replace("42s ago", "43s ago"), look(agents).dialog, "enter", "idle"))
        val running = "• Running the tests (12s)\n\n"
        for (name in listOf("experimental", "models", "trust-40x13", "slow-answer", "rename")) for (state in listOf("idle", "blocked")) {
            val shows = running + AgentScreens.codex(name).removePrefix(AgentScreens.TALK)
            assertEquals(if (state == "idle") null to listOf("enter") else "hidden" to nothing, pad(shows.replace("12s", "13s"), look(shows, state = state, kind = "permission").dialog, "enter", state), name)
        }
        val grows = experimental.replace("  Would you like to run the tests next?", "  There is more in the form: would you").also { check(it != experimental) }
        assertEquals(null to listOf("enter"), pad(grows, look(experimental, state = "working").dialog, "enter", "working"), "an answer still being written")
        val help = AgentScreens.agy("permissions")
        assertEquals(null to listOf("enter"), pad(help.replace("0.41s", "0.42s"), look(help, "agy").dialog, "enter", "idle", "agy"))
        // Someone types at the terminal at that very moment: where the key went is not known.
        val held = terminal(permissions, state = "blocked", kind = "permission", slow = mapOf("keys" to listOf(2.8)))
        assertEquals("unconfirmed", held.result(ok("codex", shown, "esc")).why)
    }

    @Test
    fun `Codex's lists come as buttons, with whether there is more`() {
        if (!FakeHome.available) return
        val models = look(AgentScreens.codex("models")).picker!!
        assertEquals(listOf("Select Model and Effort", 8, 0, false, true, false), listOf(models.heading, models.options.size, models.at, models.above, models.below, models.reasoning))
        assertEquals(CodexPicker.Option("GPT-6.3 Astra (current)  Our most capable and intuitive model.", "GPT-6.3 Astra (current)", "Our most capable and intuitive model.", true), models.options[0])
        assertEquals(List(8) { "down" }, models.further(down = true))
        val end = look(AgentScreens.codex("models-end")).picker!!
        assertEquals(listOf("GPT-6.1-Sol", "GPT-6-Astra", "GPT-6-Sol", "GPT-6-Luna", "GPT-5.6-Sol", "GPT-5.6-Terra", "GPT-5.6-Luna", "GPT-5.5 (current)"), end.options.map { it.label })
        assertEquals(listOf(true, false, 7, List(8) { "up" }), listOf(end.above, end.below, end.options.indexOfFirst { it.selected }, end.further(down = false)))
        val efforts = look(AgentScreens.codex("efforts")).picker!!
        assertEquals(listOf(true, 6, "High (current)"), listOf(efforts.reasoning, efforts.options.size, efforts.options.single { it.selected }.label))
        // Codex 0.178 on: the effort in use, in a conversation that has begun.
        assertEquals(efforts, look(AgentScreens.codex("efforts").replace("enter default · s session", "enter session")).picker)
        assertEquals(listOf("Max", "Ultra (current)"), look(AgentScreens.codex("efforts-advanced")).picker!!.options.map { it.label })
        for (name in listOf("permissions-menu", "experimental", "exec", "idle", "update", "folder-of-session")) assertNull(look(AgentScreens.codex(name)).picker, name)
        // Another model's efforts mark none in use: the one Codex begins on. Scrolled, the cursor is only on its way.
        val other = CodexPicker("Select Reasoning Level for GPT-6-Astra", listOf("Low (default)  Fast", "High  Deep"), at = 0)
        assertEquals(listOf(true, false), other.options.map { it.selected })
        assertEquals(listOf(false, false), other.copy(at = 1, above = true).options.map { it.selected })
    }

    @Test
    fun `a row of the list is picked for this session alone, by what the foot says once the cursor is there (D199)`() {
        if (!FakeHome.available) return
        fun at(text: String, row: Int, foot: String) = text.lines().joinToString("\n") { line ->
            when { line.startsWith("› ") && ". " in line -> "  " + line.drop(2); else -> line }.let { if (it.startsWith("  $row. ")) "› " + it.drop(2) else if (it.startsWith("  enter ")) "  $foot" else it }
        }
        val efforts = AgentScreens.codex("efforts")
        val head = "Select Reasoning Level for GPT-5.5"
        // In a conversation that has begun, Enter on the effort in use is for the session, on another one it is the default.
        val began = at(efforts, 3, "enter session · esc back")
        fun raw(text: String, row: Int) = look(text).picker!!.rows[row - 1]
        data class Case(val shown: String, val heading: String, val row: Int, val foot: String, val keys: List<String>)
        val models = AgentScreens.codex("models")
        val cases = listOf(
            Case(began, head, 1, "enter default · s session · esc back", listOf("up up", "s")),
            Case(efforts, head, 4, "enter default · s session · esc back", listOf("down", "s")),
            Case(began, head, 6, "enter select · esc back", listOf("down down down", "enter")),
            Case(models, "Select Model and Effort", 5, "enter select · esc back", listOf("down down down down", "enter")),
            Case(models, "Select Model and Effort", 8, "enter default · s session · esc back", listOf("down down down down down down down", "s")), // one effort only: Enter would keep it
        )
        sideBySide {
            for (c in cases) add {
                val home = terminal(c.shown, later = listOf(c.shown, at(c.shown, c.row, c.foot)))
                assertTrue(home.result(ActionCommands.codexPick("t5", c.heading, raw(c.shown, c.row))).ok, "${c.keys}")
                assertEquals(c.keys, home.typed)
            }
            add {
                val home = terminal(began)
                assertTrue(home.result(ActionCommands.codexPick("t5", head, raw(began, 3))).ok, "the effort in use")
                assertEquals(listOf("enter"), home.typed)
            }
            // Enter would keep it as the default, and nothing else is offered: the person decides, with the pad.
            add {
                val only = at(efforts, 3, "enter default · esc back")
                val home = terminal(only)
                val refused = home.result(ActionCommands.codexPick("t5", head, raw(only, 3)))
                assertEquals("menu" to nothing, refused.why to home.typed)
                assertTrue(refused.agent!!.menu)
            }
            // The cursor never came to stand on the row.
            add {
                val home = terminal(efforts)
                assertEquals("changed" to listOf("up up"), home.result(ActionCommands.codexPick("t5", head, raw(efforts, 1))).why to home.typed)
            }
            // Another list by now, the efforts of another model with the same names, or none.
            for (there in listOf(models, efforts.replace("for GPT-5.5", "for GPT-6 Sol"), AgentScreens.codex("experimental"), AgentScreens.codex("idle"))) add {
                val home = terminal(there)
                assertEquals("changed" to nothing, home.result(ActionCommands.codexPick("t5", head, raw(efforts, 1))).why to home.typed)
            }
        }
    }

    @Test
    fun `Codex's commands go into its empty input box, at Ultra and under the stars of a new conversation too`() {
        if (!FakeHome.available) return
        fun typed(text: String, state: String = "idle") = terminal(text, state = state).let { it.result(ActionCommands.codexCommand("t5", "/model")).why to it.typed }
        val idle = AgentScreens.codex("idle")
        val model = null to listOf("/ m o d e l enter")
        for (t in listOf(idle, idle.replace("› Ask", "» Ask"), idle.replace("› Ask Codex to do anything", "»"), AgentScreens.codex("stars"), AgentScreens.codex("stars").replace("›⠁", "»⠁"), AgentScreens.codex("esc-again"))) assertEquals(model, typed(t))
        assertEquals(model, typed(idle, "done"))
        assertEquals("input" to nothing, typed(idle, "working"))
        for (t in listOf(idle.replace("Ask Codex to do anything", "fix the login page"), idle.replace("› Ask Codex to do anything", "» 1. fix the login page"), AgentScreens.codex("shell-mode"))) assertEquals("input" to nothing, typed(t))
        val open = terminal(AgentScreens.codex("experimental"))
        val refused = open.result(ActionCommands.codexCommand("t5", "/model"))
        assertEquals(Triple("menu", true, nothing), Triple(refused.why, refused.agent?.menu, open.typed))
        assertEquals("input", terminal(idle).result(ActionCommands.codexCommand("t5", "/logout")).why)
    }

    @Test
    fun `what is meant for one agent goes to no other, and to no shell`() {
        if (!FakeHome.available) return
        val id = "0123456789abcdef.0123456789abcdef"
        val codex = Triple(AgentScreens.codex("models"), "codex", "codex")
        val agy = Triple(AgentScreens.agy("model"), "agy", "antigravity")
        val others = listOf(Triple("demo$ ", "bash", "codex"), Triple(Dialogs.screen("2.1.355-120", "idle"), "claude", "claude-code"))
        FakeHome().shell { pid -> sideBySide {
            // The status is what was last reported at that terminal, whoever runs there now.
            fun at(screen: String, program: String, app: String) = FakeHome().apply {
                recordingHc(mapOf("read" to "{\"text\":" + JsonPrimitive(screen) + "}", "get" to """{"state":"live","turn":4,"pid":${pid.takeIf { program == "bash" }},"foreground":{"name":"$program"},"status":{"app":"$app","state":"idle"}}"""))
            }
            for ((screen, program, app) in others + agy.copy(first = AgentScreens.agy("idle"))) add { at(screen, program, app).run { assertEquals("input" to nothing, result(ActionCommands.codexCommand("t5", "/model")).why to typed, program) } }
            // Pasted there, a path would be a command.
            add { at("demo$ ", "bash", "codex").run { assertEquals("input" to "", result(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")).why to attached) } }
            val forCodex = listOf(ActionCommands.codexPick("t5", "Select Model and Effort", "GPT-6"), ok("codex", id, "down"), ActionCommands.codexAnswer("t5", id, allow = false))
            val forAgy = listOf(ok("agy", id, "down"), ActionCommands.agyAnswer("t5", id, allow = false))
            for ((commands, terminals) in listOf(forCodex to others + agy, forAgy to others + codex)) for (command in commands) for ((screen, program, app) in terminals) add {
                at(screen, program, app).run { assertEquals("changed" to nothing, result(command).why to typed, program) }
            }
        } }
    }

    @Test
    fun `pictures go to Codex at Ultra, and never behind words that stand in the box (D233)`() {
        if (!FakeHome.available) return
        val idle = AgentScreens.codex("idle").replace("› Ask", "» Ask")
        val first = idle.replace("Ask Codex to do anything", "[Image #1]")
        fun after(vararg screens: String) = terminal(idle).apply {
            recordingHc(afterPastes = screens.map { """{"text":${JsonPrimitive(it)}}""" })
        }
        fun FakeHome.input() = argvs.filter { it[0] in setOf("paste", "keys") }.map { it[2] }
        val home = after(first, first.replace("[Image #1]", "[Image #1] look"))
        val result = home.result(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look"))
        assertTrue(result.ok, result.toString())
        assertEquals(listOf("/h/a.jpg", "look", "enter"), home.input())
        // Someone's words in the box, or a question that came up over it in the meantime: Enter would answer that.
        val access = AgentScreens.CODEX_RAN.getValue("full-access").screen.let { t -> t.replace("Ask Codex to do anything", "[Image #1]").also { check(it != t) } }
        for (after in listOf(idle.replace("Ask Codex to do anything", "hello [Image #1]"), access)) {
            val held = after(after)
            val reason = if (after == access) "menu" else "input"
            assertEquals(reason, held.result(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")).why)
            assertEquals(listOf("/h/a.jpg"), held.input())
        }
    }

    @Test
    fun `a new Codex session is ready at Ultra too, not before its input box is there`() {
        if (!FakeHome.available) return
        val ticket = "a".repeat(32)
        fun startup(text: String) = terminal("Yorahm Codex launch $ticket\n$text").let { home ->
            home.result(ActionCommands.codexStartup("t5", ticket)).startup.also { ready -> assertEquals(ready != "ready", home.argvs.any { "--lines" in it }, "hc is slow to give more than the screen while the logo moves") }
        }
        val box = "\n  >_ OpenAI Codex (v0.179.0)\n\n» Ask Codex to do anything\n\n  gpt-6.3-astra ultra · ~/demo\n  ? for shortcuts"
        for (t in listOf(box, box.replace("»", "›"), box.replace("» Ask", "»⠁Ask").replace("\n\n»", "\n   ⠈     ⢀     ⠁\n»"))) assertEquals("ready", startup(t))
        for (t in listOf("\n  >_ OpenAI Codex (v0.179.0)", AgentScreens.codex("trust").removePrefix(AgentScreens.TALK))) assertEquals("starting", startup(t))
        // The alternate screen is empty before the first thing is drawn on it.
        assertEquals("starting", terminal("").result(ActionCommands.codexStartup("t5", ticket)).startup)
    }

    @Test
    fun `a message is no command - neither Codex's shell mode nor Antigravity's gets one`() {
        if (!FakeHome.available) return
        for ((agent, name) in listOf("codex" to "shell-mode", "agy" to "bash-mode")) {
            val home = terminal(screen(agent, name), agent)
            assertEquals("input" to nothing, home.result(ActionCommands.send("t5", "please list the files")).why to home.typed)
            assertEquals("input" to "", home.result(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")).why to home.attached)
        }
        val watched = AgentScreens.codex("idle").replace("Ask Codex to do anything", "Viewing sub-agent — direct input is disabled")
        val home = terminal(watched)
        assertEquals("menu" to nothing, home.result(ActionCommands.send("t5", "hello")).why to home.typed)
        assertTrue(look(watched).menu, "Cancel leads back to the talk")
    }

    @Test
    fun `a menu opened while hc waited for someone's draft is seen before the words go in`() {
        if (!FakeHome.available) return
        for ((agent, menu) in listOf("codex" to "models", "agy" to "model")) {
            val home = terminal(screen(agent, "idle"), agent, later = listOf(screen(agent, menu)), slow = mapOf("send" to listOf(0.4)))
            assertEquals("menu" to nothing, home.result(ActionCommands.send("t5", "hello")).why to home.typed)
        }
    }

    @Test
    fun `another program in the terminal is no agent, whatever was reported before`() {
        if (!FakeHome.available) return
        FakeHome().shell { pid ->
            val shell = FakeHome().apply { recordingHc(mapOf("read" to """{"text":"demo$ "}""", "get" to """{"state":"live","turn":4,"pid":$pid,"foreground":{"name":"bash"},"status":{"app":"codex","state":"idle"}}""")) }
            assertEquals("changed" to null, shell.result(ActionCommands.look("t5")).let { it.why to it.agent })
            assertTrue(shell.result(ActionCommands.send("t5", "ls")).ok)
        }
        val gone = terminal(AgentScreens.codex("idle")).apply { recordingHc(mapOf("read" to """{"error":{"kind":"unavailable"}}"""), mapOf("read" to 1)) }
        assertEquals("unavailable" to null, gone.result(ActionCommands.look("t5")).let { it.why to it.agent })
        val claude = terminal(Dialogs.screen("2.1.355-120", "idle"), "claude")
        assertEquals("changed" to null, claude.result(ActionCommands.look("t5")).let { it.why to it.agent }, "that one is read as it is")
        // Started through another program, which hc may name instead: Codex reports for itself.
        val node = FakeHome().apply { recordingHc(mapOf("read" to """{"text":"  Select a model\n  enter select · esc back"}""", "get" to """{"state":"live","turn":4,"foreground":{"name":"node"},"status":{"app":"codex","state":"idle"}}""")) }
        assertTrue(node.result(ActionCommands.look("t5")).agent!!.menu)
    }

    /** Creates an Antigravity SQLite conversation DB holding [steps] (status, callId, toolName, commandLine) with real protobuf metadata. */
    private fun agyDb(home: FakeHome, cid: String, steps: List<List<Any>>): java.io.File {
        val db = home.file(".gemini/antigravity-cli/conversations/$cid.db", "")
        val payload = JsonArray(steps.map { s -> JsonArray(listOf(JsonPrimitive(s[0] as Int), JsonPrimitive(s[1] as String), JsonPrimitive(s[2] as String), JsonPrimitive(s[3] as String))) }).toString()
        val script = """
import json, sqlite3, sys
def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7f; n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n: return bytes(out)
def field(num, data):
    return varint((num << 3) | 2) + varint(len(data)) + data
db = sqlite3.connect(sys.argv[1])
db.execute("CREATE TABLE steps (idx integer PRIMARY KEY, step_type integer, status integer, metadata blob)")
for i, (status, call_id, tool, cmd) in enumerate(json.loads(sys.argv[2])):
    args = json.dumps({"CommandLine": cmd}).encode("utf-8")
    f4 = field(1, call_id.encode()) + field(2, tool.encode()) + field(3, args)
    db.execute("INSERT INTO steps VALUES (?, 132, ?, ?)", (i, status, field(4, f4)))
db.commit(); db.close()
        """.trimIndent()
        val p = ProcessBuilder("python3", "-c", script, db.absolutePath, payload).redirectErrorStream(true).start()
        assertEquals(0, p.waitFor(), p.inputStream.bufferedReader().readText())
        return db
    }

    @Test
    fun `a cut command of Antigravity's comes whole from its open record when the visible prefix matches uniquely (D181)`() {
        if (!FakeHome.available) return
        val cid = "11111111-2222-3333-4444-555555555555"
        fun <T> withDb(screen: String, steps: List<List<Any>>, size: Pair<Int, Int> = 120 to 40, unread: Boolean = false, block: FakeHome.() -> T): T {
            val home = FakeHome()
            val db = agyDb(home, cid, steps)
            return home.holding(listOf(db) + listOfNotNull(if (unread) home.file(".gemini/antigravity-cli/conversations/22222222-2222-3333-4444-555555555555.db", "no database") else null)) { pid ->
                home.recordingHc(mapOf(
                    "read" to "{\"text\":" + JsonPrimitive(screen) + "}",
                    "get" to """{"address":"t5","state":"live","turn":4,"cols":${size.first},"rows":${size.second},"foreground":{"name":"agy","pid":$pid},"status":{"app":"antigravity","state":"blocked","kind":"permission"}}""",
                ))
                home.block()
            }
        }
        // 1. Multi-line hidden (⋯ (4 lines hidden)): full 8-line command is recovered and Allow sends 1.
        val fullHidden = "cat > /tmp/clean.sh <<EOF\necho step 1\necho step 2\necho step 3\necho step 4\necho step 5\nEOF\nrm -rf /tmp/out"
        withDb(AgentScreens.agy("command-hidden"), listOf(listOf(9, "call_1", "run_command", fullHidden))) {
            val seen = result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(false, false, fullHidden), listOf(seen.hidden, seen.menu, seen.request?.what))
            assertEquals(null to listOf("1"), result(ActionCommands.agyAnswer("t5", seen.dialog, true)).why to typed)
        }
        // 1b. Wrapped logical line on a 45-col terminal: agy counts logical lines (4 shown + 4 hidden = 8).
        val wrappedCmd = "echo very_long_first_line_that_definitely_wraps_across_two_terminal_rows_easily\n" + (2..8).joinToString("\n") { "echo line $it" }
        val wrappedScreen = AgentScreens.agy("command-hidden").replace(
            "   cat > /tmp/clean.sh <<EOF\n   echo step 1\n   echo step 2\n   echo step 3",
            "   echo\nvery_long_first_line_that_definitely_wr\naps_across_two_terminal_rows_easily\n   echo line 2\n   echo line 3\n   echo line 4",
        ).also { check(it != AgentScreens.agy("command-hidden")) }
        withDb(wrappedScreen, listOf(listOf(9, "call_w", "run_command", wrappedCmd)), size = 45 to 40) {
            val seen = result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(false, false, wrappedCmd), listOf(seen.hidden, seen.menu, seen.request?.what))
        }
        // 1c. Wrong total logical line count (9 lines when screen says 4 shown + 4 hidden): stays hidden.
        withDb(AgentScreens.agy("command-hidden"), listOf(listOf(9, "call_9", "run_command", "$fullHidden\necho extra"))) {
            val seen = result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu))
        }
        // 2. Single-line truncated with ...: full command is recovered and Allow sends 1.
        val fullCut = "python3 -c \"" + (1..22).joinToString("; ") { "print('part %02d of the work is done and the next one can begin now')".format(it) } + "\""
        withDb(AgentScreens.agy("command-cut"), listOf(listOf(9, "call_2", "run_command", fullCut))) {
            val seen = result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(false, false, fullCut), listOf(seen.hidden, seen.menu, seen.request?.what))
            assertEquals(null to listOf("1"), result(ActionCommands.agyAnswer("t5", seen.dialog, true)).why to typed)
        }
        // 3. Mismatched prefix, finished (status=3), or canceled (status=6) step: stays hidden, Allow refused.
        for (bad in listOf(
            listOf(listOf(9, "call_3", "run_command", "echo something else\necho step 1")),
            listOf(listOf(3, "call_3", "run_command", fullHidden)),
            listOf(listOf(6, "call_3", "run_command", fullHidden)),
        )) {
            withDb(AgentScreens.agy("command-hidden"), bad) {
                val seen = result(ActionCommands.look("t5")).agent!!
                assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu))
                assertEquals("stale" to nothing, result(ActionCommands.agyAnswer("t5", seen.dialog, true)).why to typed)
            }
        }
        // 4. Two distinct pending commands matching the same visible prefix: ambiguous, stays hidden.
        val otherHidden = fullHidden.replace("rm -rf /tmp/out", "echo safe")
        withDb(AgentScreens.agy("command-hidden"), listOf(listOf(9, "call_a", "run_command", fullHidden), listOf(9, "call_b", "run_command", otherHidden))) {
            val seen = result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu))
        }
        // 5. A record that cannot be read could hold the one that waits, and a call without a name of its own cannot be told from the next.
        for ((unread, call) in listOf(true to "call_1", false to "")) withDb(AgentScreens.agy("command-hidden"), listOf(listOf(9, call, "run_command", fullHidden)), unread = unread) {
            assertEquals(listOf(null, true, true), result(ActionCommands.look("t5")).agent!!.let { listOf(it.request, it.hidden, it.menu) }, "$unread, $call")
        }
        // 6. The same call with another command by now, if only by a blank in what the terminal hides: the phone's Allow was for the one it showed.
        val spaced = fullHidden.replace("rm -rf /tmp/out", "rm -rf '/tmp/a b'")
        val shown = withDb(AgentScreens.agy("command-hidden"), listOf(listOf(9, "call_1", "run_command", spaced))) { result(ActionCommands.look("t5")).agent!! }
        assertEquals(spaced, shown.request?.what)
        withDb(AgentScreens.agy("command-hidden"), listOf(listOf(9, "call_1", "run_command", spaced.replace("a b", "a  b")))) {
            assertEquals("stale" to nothing, result(ActionCommands.agyAnswer("t5", shown.dialog, true)).why to typed)
        }
        // 7. Expanded Tool Permission Editor: never a card even when DB has the matching command.
        withDb(AgentScreens.agy("command-editor-120x24"), listOf(listOf(9, "call_e", "run_command", fullHidden)), size = 120 to 24) {
            val seen = result(ActionCommands.look("t5")).agent!!
            assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu))
        }
    }
}
