package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Step 10a (D264): sending words and / commands through the session system adapter (paste -> verify -> Enter),
 * without hc send. Uses isolated FakeHome — never touches the user's real hc or home.
 */
class SendTest {
    private val rule = "─".repeat(40)
    private fun screenJson(text: String) = """{"text":${JsonPrimitive(text)}}"""
    private fun claude(state: String = "idle", pid: Int = 0) =
        """{"address":"t5","state":"live","turn":4,"foreground":{"name":"claude"${if (pid > 0) ",\"pid\":$pid" else ""}},"status":{"app":"claude-code","state":"$state"}}"""
    private val FakeHome.argvs get() = hcCalls.map { (Json.parseToJsonElement(it) as JsonArray).map { el -> (el as JsonPrimitive).content } }
    private val FakeHome.typed get() = argvs.filter { it[0] == "keys" }.map { it.subList(2, it.size - 1).joinToString(" ") }

    private fun parseJson(lines: List<String>): JsonObject =
        lines.map { it.trim() }.last { it.startsWith("{") }.let { Json.parseToJsonElement(it) as JsonObject }

    @Test
    fun `send over grey suggestion succeeds via paste and enter without hc send`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        // Dim (ANSI SGR 2) suggestion in Claude Code's input box.
        val dim = "$rule\n❯ \u001b[2mTry \"fix the tests\"\u001b[22m\n$rule"
        home.recordingHc(mapOf("read" to screenJson(dim), "get" to claude()))
        val raw = parseJson(home.run(ActionCommands.send("t5", "hello")))
        assertEquals(true, (raw["ok"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
        assertTrue(home.argvs.none { it[0] == "send" }, "must not use hc send: ${home.hcCalls}")
        assertEquals("hello", home.argvs.first { it[0] == "paste" }[2])
        assertEquals(listOf("enter"), home.typed)
    }

    @Test
    fun `an agent that has just begun gets its first message once its box is there`() {
        if (!FakeHome.available) return
        val untold = claude().replace("\"state\":\"idle\"", "\"state\":\"unknown\"")
        val home = FakeHome().apply {
            recordingHc(mapOf("read" to screenJson("demo$ claude"), "get" to untold), 
                // A look for each: none yet, its box, how it is, the one before the paste, and the words in it.
                later = mapOf("read" to List(3) { screenJson("$rule\n❯\n$rule") } + screenJson("$rule\n❯ the first words\n$rule"), "get" to listOf(untold, claude())), afterKeys = mapOf("read" to listOf(screenJson("$rule\n❯\n$rule"))))
        }
        assertEquals(true, (parseJson(home.run(ActionCommands.send("t5", "the first words")))["ok"] as? JsonPrimitive)?.booleanOrNull)
        assertEquals(listOf("the first words") to listOf("enter"), home.argvs.filter { it[0] == "paste" }.map { it[2] } to home.typed)
    }

    @Test
    fun `one of which hc hears nothing gets a message as before - its box says enough, a menu in its place too`() {
        if (!FakeHome.available) return
        val untold = claude().replace("\"state\":\"idle\"", "\"state\":\"unknown\"")
        fun sent(screen: String) = FakeHome().run {
            recordingHc(mapOf("read" to screenJson(screen), "get" to untold))
            ActionResult.parse(run(ActionCommands.send("t5", "hello")).joinToString("\n")).why to typed
        }
        assertEquals(null to listOf("enter"), sent("$rule\n❯\n$rule"))
        assertEquals("menu" to emptyList(), sent("▔".repeat(40) + "\n  /model\n  Enter to select · Esc to cancel"))
    }

    @Test
    fun `a long message that the box shows folded is known again, however the agent words that`() {
        if (!FakeHome.available) return
        val rows = (1..40).joinToString("\n") { "row $it" }
        val one = "word ".repeat(600) + "end"
        fun sent(words: String, mark: String, agy: Boolean = false) = FakeHome().run {
            fun box(text: String) = screenJson("$rule\n${if (agy) ">" else "❯"} $text\n$rule")
            // A look, the one before the paste, and what stands there then.
            recordingHc(mapOf("read" to box(""), "get" to if (agy) claude().replace("\"claude\"", "\"agy\"").replace("claude-code", "antigravity") else claude()), later = mapOf("read" to listOf(box(""), box(mark))), afterKeys = mapOf("read" to listOf(box(""))))
            ActionResult.parse(run(ActionCommands.send("t5", words)).joinToString("\n")).why to typed.filter { it == "enter" }
        }
        // Claude Code counts the line breaks, Antigravity the lines, and of one long line the letters, as Codex does (measured, 1.6.4). Another version may word it anew.
        for ((words, mark, agy) in listOf(Triple(rows, "[Pasted text #1 +39 lines]", false), Triple(rows, "[Pasted text #2 +40 lines]", true), Triple(one, "[Pasted text #5 3003 chars]", true), Triple(one, "[Pasted Content 3003 chars]", false), Triple(rows, "[Pasted 1 KB of text]", true)))
            assertEquals(null to listOf("enter"), sent(words, mark, agy), mark)
        // Of other words, or not alone there: no Enter.
        for ((words, mark) in listOf(rows to "[Pasted text #1 +12 lines]", rows to "[Pasted text #1 +40 lines]", one to "[Pasted text #5 17 chars]", rows to "see [Pasted text #1 +39 lines]", "short" to "[Pasted 1 KB of text]"))
            assertEquals("changed" to emptyList(), sent(words, mark), mark)
    }

    private fun codex(state: String = "idle", turn: Int = 4) = """{"address":"t5","state":"live","turn":$turn,"foreground":{"name":"codex"},"status":{"app":"codex","state":"$state"}}"""
    private fun codexBox(words: String) = screenJson("• Done.\n\n› $words\n\n  gpt-6.3-astra default · ~/demo\n  ? for shortcuts")
    private fun FakeHome.sent(words: String) = ActionResult.parse(run(ActionCommands.send("t5", words)).joinToString("\n")).why

    @Test
    fun `Codex gets words with empty rows among them, and a turn that begins says that it has them`() {
        if (!FakeHome.available) return
        val words = "first part\n\nsecond part\n\n\nthird"
        val shown = codexBox(words.replace("\n", "\n  ").replace(Regex("(?m)^ +$"), ""))
        fun home(after: String) = FakeHome().apply {
            recordingHc(mapOf("read" to codexBox("Ask Codex to do anything"), "get" to codex()), later = mapOf("read" to listOf(codexBox("Ask Codex to do anything"), shown)),
                afterKeys = mapOf("read" to listOf(codexBox("Ask Codex to do anything")), "get" to listOf(after)))
        }
        for (after in listOf(codex("working"), codex("done", turn = 5))) home(after).run { assertEquals(null to listOf("enter"), sent(words) to typed, after) }
        // Its box is empty and nothing begins: it has lost them, or has them somewhere. Nobody says that it went.
        home(codex()).run { assertEquals("unconfirmed" to listOf("enter"), sent(words) to typed) }
    }

    @Test
    fun `an Enter without an answer, or one that changes nothing, is not told as failed nor as done`() {
        if (!FakeHome.available) return
        fun box(words: String) = screenJson("$rule\n❯ $words\n$rule")
        val looks = mapOf("read" to listOf(box(""), box("hello")))
        FakeHome().run {
            recordingHc(mapOf("read" to box(""), "get" to claude(), "keys" to "Segmentation fault"), later = looks)
            assertEquals("unconfirmed" to listOf("enter"), sent("hello") to typed)
        }
        FakeHome().run {
            recordingHc(mapOf("read" to box(""), "get" to claude()), later = looks, afterKeys = mapOf("read" to listOf(box("hello"))))
            assertEquals("unconfirmed" to listOf("enter"), sent("hello") to typed, "they stand there still")
        }
    }

    @Test
    fun `what somebody has typed in the place of the phone's words is not cleared`() {
        if (!FakeHome.available) return
        fun box(words: String) = screenJson("$rule\n❯ $words\n$rule")
        for (other in listOf("ell", "hell no", "llo")) FakeHome().run {
            recordingHc(mapOf("read" to box(""), "get" to claude()), later = mapOf("read" to listOf(box(""), box(other))))
            assertEquals("changed" to emptyList(), sent("hello") to typed, other)
        }
    }

    @Test
    fun `unsent draft is refused immediately with draft and left untouched`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val draft = "$rule\n❯ half written\n$rule"
        home.recordingHc(mapOf("read" to screenJson(draft), "get" to claude()))
        val r = ActionResult.parse(home.run(ActionCommands.send("t5", "hello")).joinToString("\n"))
        assertFalse(r.ok)
        assertEquals("draft", r.why)
        assertTrue(home.argvs.none { it[0] == "paste" || it[0] == "keys" || it[0] == "send" }, home.hcCalls.toString())
    }

    @Test
    fun `bang message and unknown program are still sent as before`() {
        if (!FakeHome.available) return
        val claudeHome = FakeHome()
        claudeHome.recordingHc(mapOf("read" to screenJson("$rule\n❯\n$rule"), "get" to claude()))
        val r1 = ActionResult.parse(claudeHome.run(ActionCommands.send("t5", "!hello")).joinToString("\n"))
        assertTrue(r1.ok, r1.toString())
        assertEquals("!hello", claudeHome.argvs.first { it[0] == "paste" }[2])
        assertEquals(listOf("enter"), claudeHome.typed)

        val pyHome = FakeHome()
        pyHome.recordingHc(mapOf("read" to screenJson(">>> "), "get" to """{"address":"t5","state":"live","foreground":{"name":"python3"}}"""))
        val r2 = ActionResult.parse(pyHome.run(ActionCommands.send("t5", "print(1)")).joinToString("\n"))
        assertTrue(r2.ok, r2.toString())
        assertEquals("print(1)", pyHome.argvs.first { it[0] == "paste" }[2])
        assertEquals(listOf("enter"), pyHome.typed)
    }

    @Test
    fun `menu opening or program changing between paste and enter stops enter`() {
        if (!FakeHome.available) return
        val empty = "$rule\n❯\n$rule"
        val menu = "▔".repeat(40) + "\n  /model\n  Enter to select · Esc to cancel"
        val home = FakeHome()
        // First two reads (initial Look + paste still) show empty box; after paste, a menu opens.
        home.recordingHc(
            mapOf("read" to screenJson(empty), "get" to claude()),
            later = mapOf("read" to listOf(screenJson(empty), screenJson(menu))),
        )
        val raw = parseJson(home.run(ActionCommands.send("t5", "hello")))
        assertEquals(false, (raw["ok"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
        assertTrue("enter" !in home.typed, "enter must not be pressed into a menu: ${home.typed}")

        // Program changes between paste and Enter.
        val moved = FakeHome()
        moved.recordingHc(
            mapOf("read" to screenJson(empty), "get" to claude()),
            later = mapOf("get" to listOf(claude(), """{"address":"t5","state":"live","foreground":{"name":"vim"}}""")),
        )
        val raw2 = parseJson(moved.run(ActionCommands.send("t5", "hello")))
        assertEquals(false, (raw2["ok"] as? JsonPrimitive)?.booleanOrNull, raw2.toString())
        assertTrue("enter" !in moved.typed, "enter must not go to another program: ${moved.typed}")
    }

    @Test
    fun `someone typing into box between paste and enter stops enter and marks left`() {
        if (!FakeHome.available) return
        val empty = "$rule\n❯\n$rule"
        val mixed = "$rule\n❯ hello from desk\n$rule"
        val home = FakeHome()
        home.recordingHc(
            mapOf("read" to screenJson(empty), "get" to claude()),
            later = mapOf("read" to listOf(screenJson(empty), screenJson(mixed))),
        )
        val raw = parseJson(home.run(ActionCommands.send("t5", "hello")))
        assertEquals(false, (raw["ok"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
        assertTrue("enter" !in home.typed, "enter must not send mixed words: ${home.typed}")
    }

    @Test
    fun `command over grey hint uses solid and never types a probing slash`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val dim = "$rule\n❯ \u001b[2mTry \"fix the tests\"\u001b[22m\n$rule"
        home.recordingHc(mapOf("read" to screenJson(dim), "get" to claude()))
        val r = ActionResult.parse(home.run(ActionCommands.command("t5", "/compact")).joinToString("\n"))
        assertTrue(r.ok, r.toString())
        assertEquals(listOf("/ c o m p a c t enter"), home.typed)
    }
}
