package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.FilePaths
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** actions.py through real python3 against a fake hc that records exactly what it was called with. */
class ActionsTest {
    private val home = FakeHome()
    private fun run(command: String) = ActionResult.parse(home.run(command).joinToString("\n"))
    private fun call(vararg argv: String) = argv.joinToString(",", "[", "]") { kotlinx.serialization.json.JsonPrimitive(it).toString() }
    private fun blocked(turn: Int, kind: String) = """{"address":"t5","state":"live","turn":$turn,"status":{"state":"blocked","kind":"$kind"}}"""

    @Test
    fun `send - the typed text reaches hc as one argument, byte for byte`() {
        if (!FakeHome.available) return
        home.recordingHc()
        val text = "홑'따옴표' 겹\"따옴표\" \$(rm -rf ~) `백틱` \\역슬래시\n둘째 줄 ; | &"
        assertTrue(run(ActionCommands.send("t5", text)).ok)
        assertEquals(listOf(call("read", "t5", "--json"), call("send", "t5", text, "--json")), home.hcCalls)
    }

    @Test
    fun `send - not while a menu or picker waits for keys, its Enter would pick (a global default in effort)`() {
        if (!FakeHome.available) return
        val screen = "  low  medium  high\n  ←/→ to adjust · s to use this session only · Enter to save · Esc to cancel"
        home.recordingHc(mapOf("read" to "{\"text\":\"${screen.replace("\n", "\\n")}\"}"))
        // The screen it saw comes back: the app shows the menu from it, no second read that may fail (2026-12-04:
        // the refusal's red line alone, no keys, no menu).
        assertEquals(ActionResult(false, "menu", null, emptyList(), text = screen), run(ActionCommands.send("t5", "안녕")))
        assertEquals(listOf(call("read", "t5", "--json")), home.hcCalls)
        assertEquals(screen, run(ActionCommands.command("t5", "/compact")).text)
    }

    @Test
    fun `skill - install writes only the app's skill folders, status compares the texts, remove takes only them away (D144 D159)`() {
        if (!FakeHome.available) return
        val other = File(home.dir, ".claude/skills/mine/SKILL.md").apply { parentFile.mkdirs(); writeText("mine") }
        val texts = mapOf(
            "yorahm-window" to "---\nname: yorahm-window\n---\n한글 본문 `코드` \$HC_TERMINAL_ID\n",
            "yorahm-share" to "---\nname: yorahm-share\n---\n경로를 적는다\n",
            "../../mine" to "not ours", // a name the helper does not know is never written
        )
        val file = { name: String -> File(home.dir, ".claude/skills/$name/SKILL.md") }
        fun state(r: ActionResult) = Triple(r.ok, r.installed, r.current)
        assertEquals(Triple(true, false, false), state(run(ActionCommands.skill("status", texts))))
        assertEquals(Triple(true, true, true), state(run(ActionCommands.skill("install", texts))))
        assertEquals(texts["yorahm-window"], file("yorahm-window").readText())
        assertEquals(texts["yorahm-share"], file("yorahm-share").readText())
        assertEquals("mine", other.readText())
        assertEquals(false, run(ActionCommands.skill("status", texts + ("yorahm-share" to "새 판"))).current)
        // An older install with only the first skill: there, not current — Update puts both.
        file("yorahm-share").delete()
        assertEquals(Triple(true, true, false), state(run(ActionCommands.skill("status", texts))))
        assertEquals(Triple(true, false, false), state(run(ActionCommands.skill("remove"))))
        assertFalse(file("yorahm-window").parentFile.exists())
        assertEquals("mine", other.readText())
        assertFailsWith<IllegalArgumentException> { ActionCommands.skill("rm -rf") }
    }

    @Test
    fun `skill - an install under the old names moves to the new ones, nobody else's folder is touched (D244)`() {
        if (!FakeHome.available) return
        val texts = mapOf("yorahm-window" to "---\nname: yorahm-window\n---\nw\n", "yorahm-share" to "---\nname: yorahm-share\n---\ns\n")
        val skills = File(home.dir, ".claude/skills")
        fun put(name: String, text: String) = File(skills, "$name/SKILL.md").apply { parentFile.mkdirs(); writeText(text) }
        put("sct-window", "---\nname: sct-window\n---\nold\n")
        put("sct-files", "---\nname: sct-files\n---\nold\n")
        fun state(r: ActionResult) = r.installed to r.current
        assertEquals(true to false, state(run(ActionCommands.skill("status", texts)))) // shows Update
        assertEquals(true to true, state(run(ActionCommands.skill("install", texts))))
        assertFalse(File(skills, "sct-window").exists())
        assertFalse(File(skills, "sct-files").exists())
        // A folder of that name that is not ours (another name inside) stays.
        put("sct-files", "---\nname: something-else\n---\n")
        assertEquals(true to true, state(run(ActionCommands.skill("status", texts))))
        run(ActionCommands.skill("remove"))
        assertTrue(File(skills, "sct-files/SKILL.md").exists())
        assertFalse(File(skills, "yorahm-window").exists())
    }

    @Test
    fun `the app's skills are the ones the helper may write, and the files skill names the card limit (D159)`() {
        val helper = javaClass.getResource("/com/yorahm/core/hc/actions.py")!!.readText()
        val names = Regex("""SKILL_NAMES = \(([^)]*)\)""").find(helper)!!.groupValues[1].split(",").map { it.trim().trim('"') }.filter { it.isNotEmpty() }
        assertEquals(names, AppSkills.ALL.keys.toList())
        AppSkills.ALL.forEach { (name, text) -> assertTrue(text.startsWith("---\nname: $name\n"), name) }
        assertTrue("At most ${FilePaths.MAX_IN_TEXT} per answer" in FilesSkill.TEXT)
    }

    private fun screenJson(text: String) = "{\"text\":" + kotlinx.serialization.json.JsonPrimitive(text) + "}"
    private fun agent(name: String) = """{"address":"t5","state":"live","turn":3,"cols":120,"rows":40,"foreground":{"name":"$name"},"status":{"state":"idle"}}"""
    private val rule = "─".repeat(40)
    private fun paste(s: String) = "\u001b[200~$s\u001b[201~"

    @Test
    fun `send_files - each path pasted alone, then the words, then Enter, into the attached terminal (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf("read" to screenJson("$rule\n\u276f\n$rule"), "get" to agent("claude")),
            later = mapOf("read" to listOf(screenJson("$rule\n\u276f [Image #1]\n$rule"))),
        )
        assertTrue(run(ActionCommands.sendFiles("t5", listOf("/h/yorahm-files/a.jpg", "/h/yorahm-files/b 사진.jpg"), " 두 장 봐 줘 ")).ok)
        assertEquals(paste("/h/yorahm-files/a.jpg") + paste("/h/yorahm-files/b 사진.jpg") + paste("두 장 봐 줘") + "\r\u001c", home.attached)
        assertTrue(call("attach", "t5") in home.hcCalls)
    }

    @Test
    fun `send_files - pictures alone, no words (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf("read" to screenJson("\u203a Ask Codex to do anything"), "get" to agent("codex")),
            later = mapOf("read" to listOf(screenJson("\u203a [Image #1]"))),
        )
        assertTrue(run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "")).ok)
        assertEquals(paste("/h/a.jpg") + "\r\u001c", home.attached)
    }

    @Test
    fun `send_files - never onto a person's draft (D233)`() {
        if (!FakeHome.available) return
        // Claude Code: the first picture joined words already in the box — taken back with a backspace, nothing sent.
        home.recordingHc(
            mapOf("read" to screenJson("\u276f hello"), "get" to agent("claude")),
            later = mapOf("read" to listOf(screenJson("\u276f hello[Image #1]"))),
        )
        assertEquals("input", run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).why)
        assertEquals(paste("/h/a.jpg") + "\u001c", home.attached)
        assertTrue(call("keys", "t5", "backspace", "--json") in home.hcCalls)
    }

    @Test
    fun `send_files - agy's box is looked at first, a waiting menu or dialog stops it (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("read" to screenJson("$rule\n> hello\n$rule"), "get" to agent("agy")))
        assertEquals("input", run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).why)
        assertEquals("", home.attached)
        val empty = FakeHome().apply { recordingHc(mapOf("read" to screenJson("$rule\n> Auto mode: edits & safe commands auto-approved (shift+tab to cycle)\n$rule"), "get" to agent("agy"))) }
        assertTrue(ActionResult.parse(empty.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n")).ok)
        assertEquals(paste("/h/a.jpg") + paste("글") + "\r\u001c", empty.attached)
        val menu = FakeHome().apply { recordingHc(mapOf("read" to screenJson("  a\n  Enter to select · Esc to cancel"), "get" to agent("claude"))) }
        assertEquals("menu", ActionResult.parse(menu.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n")).why)
        val asking = FakeHome().apply { recordingHc(mapOf("read" to screenJson("\u276f"), "get" to blocked(3, "permission"))) }
        assertEquals("blocked", ActionResult.parse(asking.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n")).why)
    }

    @Test
    fun `send refused by hc comes back with hc's reason`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("send" to """{"error":{"kind":"blocked","message":"t5 is blocked"}}"""), mapOf("send" to 1))
        assertEquals(ActionResult(false, "blocked", null, emptyList()), run(ActionCommands.send("t5", "안녕")))
    }

    @Test
    fun `Codex startup uses the current attempt and keeps updates visible without Codex in front`() {
        if (!FakeHome.available) return
        val ticket = "a".repeat(32)
        val marker = "Yorahm Codex launch $ticket"
        val updating = "$marker\nUpdating Codex via installer..."
        val codex = """{"state":"live","foreground":{"name":"codex"},"status":{"app":"codex","state":"idle"}}"""
        val shell = """{"state":"live","foreground":{"name":"bash"}}"""
        fun state(terminal: String, screen: String): String? {
            home.recordingHc(mapOf("get" to terminal, "read" to """{"text":${kotlinx.serialization.json.JsonPrimitive(screen)}}"""))
            return run(ActionCommands.codexStartup("t5", ticket)).startup
        }
        assertEquals("confirm", state(codex, "Update available\n› 1. Update now\nenter continue · esc skip"))
        assertEquals("confirm", state(shell, "$marker\nUpdate available\n› 1. Update now\nenter continue · esc skip"))
        assertEquals("downloading", state(shell, "$updating\n==> Downloading Codex CLI"))
        assertEquals("installing", state(shell, "$updating\n==> Installing standalone package"))
        assertEquals("failed", state(shell, "$updating\ncurl: (7) Failed to connect\ndemo$"))
        assertEquals("unavailable", state(shell, "$updating\nUpdate ran successfully! Please restart Codex.\ndemo$"))
        assertEquals("unavailable", state(shell, "$updating\n==> Downloading Codex CLI\nYorahm Codex launch ${"b".repeat(32)}"))
        assertEquals("ready", state(codex, "$marker\n› Ask Codex to do anything\nGPT-6.2-Sol medium"))
        assertEquals("ready", state("""{"state":"live","foreground":{"name":"codex"}}""",
            "› Ask Codex to do anything\nGPT-6.2-Sol medium"))
        assertEquals("ready", state(shell, "› Ask Codex to do anything\n← for agents · ? for shortcuts"))
        assertEquals("unavailable", state(shell, "$marker\n› Ask Codex to do anything\n← for agents · ? for shortcuts\ndemo$"))
    }

    @Test
    fun `Codex restart only sends a marked command after checking the installed version and shell`() {
        if (!FakeHome.available) return
        val ticket = "a".repeat(32)
        val next = "b".repeat(32)
        val expected = home.file(".local/bin/codex", "#!/bin/sh\nprintf 'codex-cli 0.175.0\\n'\n").apply { setExecutable(true) }
        val screen = """
            Yorahm Codex launch $ticket
            Updating Codex via installer...
            Codex CLI 0.175.0 installed successfully.
            🎉 Update ran successfully! Please restart Codex.
            demo$
        """.trimIndent()
        fun record(text: String, program: String = "bash") = home.recordingHc(
            mapOf("get" to """{"state":"live","foreground":{"name":"$program"}}""",
                "read" to """{"text":${kotlinx.serialization.json.JsonPrimitive(text)}}"""),
        )
        val restart = "PATH=${expected.parent}:\$PATH " + ActionCommands.restartCodex("t5", ticket, next, "codex --no-daemon")
        record(screen)
        assertTrue(run(restart).ok)
        assertEquals(call("send", "t5", "printf '\\n%s\\n' 'Yorahm Codex launch $next'; codex --no-daemon", "--json"), home.hcCalls.last())
        val sends = home.hcCalls.count { it.startsWith("[\"send\"") }
        for ((text, program) in listOf(screen to "codex", "$screen\nactive command\ndemo$" to "bash",
                screen.replace("0.175.0", "0.176.0") to "bash", screen.replace(ticket, next) to "bash")) {
            record(text, program)
            assertEquals("stale", run(restart).why)
        }
        assertEquals(sends, home.hcCalls.count { it.startsWith("[\"send\"") })
    }

    @Test
    fun `AGY approval verifies turn, kind and screen text and sends once-only option 1 or esc (D236)`() {
        if (!FakeHome.available) return
        val prompt = """
            Requesting permission for:
               echo hello

            Run this command?
            > 1. Yes, run command
              2. Yes, and always allow in this conversation
              3. Yes, and always allow (Persist to settings.json)
              4. No, cancel
        """.trimIndent()
        val expected = "Requesting permission for:\n   echo hello\n\nRun this command?"
        home.recordingHc(
            mapOf(
                "get" to """{"state":"live","turn":4,"foreground":{"name":"agy"},"status":{"app":"antigravity","state":"blocked","kind":"permission"}}""",
                "read" to """{"text":${kotlinx.serialization.json.JsonPrimitive(prompt)}}""",
            ),
        )
        assertTrue(run(ActionCommands.agyAnswer("t5", 4, expected, allow = true)).ok)
        assertEquals(call("keys", "t5", "1", "--json"), home.hcCalls.last())
        assertTrue(run(ActionCommands.agyAnswer("t5", 4, expected, allow = false)).ok)
        assertEquals(call("keys", "t5", "esc", "--json"), home.hcCalls.last())
        assertEquals("stale", run(ActionCommands.agyAnswer("t5", 5, expected, allow = true)).why)
        assertEquals("stale", run(ActionCommands.agyAnswer("t5", 4, "different command", allow = true)).why)
    }

    @Test
    fun `AGY startup tracks login, trust, missing binary, update progress and ready states (D236)`() {
        if (!FakeHome.available) return
        val ticket = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4"
        fun check(screen: String, program: String = "bash", status: String = "null"): String? {
            home.recordingHc(
                mapOf(
                    "get" to """{"state":"live","foreground":{"name":"$program"},"status":$status}""",
                    "read" to """{"text":${kotlinx.serialization.json.JsonPrimitive(screen)}}""",
                ),
            )
            return run(ActionCommands.agyStartup("t5", ticket)).startup
        }
        assertEquals("login", check("Yorahm AGY launch $ticket\nContinue with Google", program = "agy"))
        assertEquals("trust", check("Yorahm AGY launch $ticket\nDo you trust the contents of this project?", program = "agy"))
        assertEquals("missing", check("Yorahm AGY launch $ticket\nbash: agy: command not found\ndemo$", program = "bash"))
        assertEquals("downloading", check("Yorahm AGY launch $ticket\nDownloading update...", program = "agy"))
        assertEquals("failed", check("Yorahm AGY launch $ticket\nError: Failed to start\ndemo$", program = "bash"))
        assertEquals(
            "ready",
            check("Yorahm AGY launch $ticket\n? for shortcuts   auto · Gemini 4 Carbon · low", program = "agy", status = """{"app":"antigravity","state":"idle"}"""),
        )
    }

    @Test
    fun `AGY command opens model or effort only when idle and no menu is open (D240)`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf(
                "get" to """{"state":"live","foreground":{"name":"agy"},"status":{"app":"antigravity","state":"done"}}""",
                "read" to """{"text":"> \n? for shortcuts   auto · Gemini 4 Carbon · low"}""",
            ),
        )
        assertTrue(run(ActionCommands.agyCommand("t5", "/model")).ok)
        assertEquals(call("keys", "t5", "/", "m", "o", "d", "e", "l", "enter", "--json"), home.hcCalls.last())
        assertEquals("input", run(ActionCommands.agyCommand("t5", "/other")).why)
        home.recordingHc(
            mapOf(
                "get" to """{"state":"live","foreground":{"name":"agy"},"status":{"app":"antigravity","state":"done"}}""",
                "read" to """{"text":"Switch Model\nKeyboard: ↑/↓ Navigate  ←/→ Effort  enter Select  esc Go Back"}""",
            ),
        )
        assertEquals("menu", run(ActionCommands.agyCommand("t5", "/effort")).why)
    }

    @Test
    fun `answer - pressed only while the same dialog is still open`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to blocked(4, "question")))
        assertTrue(run(ActionCommands.answer("t5", 4, "question", listOf("2", "1", "1"))).ok)
        assertEquals(call("keys", "t5", "2", "1", "1", "--json"), home.hcCalls.last())

        for ((turn, kind) in listOf(5 to "question", 4 to "permission")) {
            val before = home.hcCalls.size
            val r = run(ActionCommands.answer("t5", turn, kind, listOf("1")))
            assertEquals(false to "changed", r.ok to r.why)
            assertEquals(listOf(call("get", "t5", "--json")), home.hcCalls.drop(before), "no key may be pressed")
        }
    }

    @Test
    fun `answer_text - its row, emptied, then the words pasted and sent into the dialog, only while it is open (D173)`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to blocked(4, "question")))
        val words = "잘 익은 체리 'a' \$(x)\n둘째 줄"
        assertTrue(run(ActionCommands.answerText("t5", 4, "question", "4", words)).ok)
        assertEquals(
            listOf(call("get", "t5", "--json"), call("keys", "t5", "4", "--json"), call("keys", "t5", "ctrl+u", "--json"),
                call("send", "--force", "t5", "잘 익은 체리 'a' \$(x) 둘째 줄", "--json")),
            home.hcCalls,
        )

        val before = home.hcCalls.size
        assertEquals(false to "changed", run(ActionCommands.answerText("t5", 5, "question", "4", "체리")).let { it.ok to it.why })
        assertEquals(listOf(call("get", "t5", "--json")), home.hcCalls.drop(before), "nothing may be typed")
    }

    @Test
    fun `stop - interrupt, then empty the refilled input box, only if it stopped something`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("interrupt" to """{"key":"esc","outcome":"stopped"}"""))
        assertTrue(run(ActionCommands.stop("t5", 3)).ok)
        assertEquals(listOf(call("interrupt", "t5", "--json"), call("keys", "t5", "ctrl+u", "ctrl+u", "ctrl+u", "--json")), home.hcCalls)

        val idle = FakeHome().apply { recordingHc(mapOf("interrupt" to """{"key":"esc","outcome":"nothing"}""")) }
        ActionResult.parse(idle.run(ActionCommands.stop("t5", 3)).joinToString("\n"))
        assertEquals(listOf(call("interrupt", "t5", "--json")), idle.hcCalls)
    }

    @Test
    fun `kill with rm - kill, wait until finished, rm`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to """{"address":"t5","state":"finished"}""", "rm" to """{"removed":"t5"}"""))
        assertTrue(run(ActionCommands.kill("t5", alsoRemove = true)).ok)
        assertEquals(listOf(call("kill", "t5", "--json"), call("get", "t5", "--json"), call("rm", "t5", "--json")), home.hcCalls)
    }

    @Test
    fun `kill without rm leaves it listed as finished`() {
        if (!FakeHome.available) return
        home.recordingHc()
        assertTrue(run(ActionCommands.kill("t5", alsoRemove = false)).ok)
        assertEquals(listOf(call("kill", "t5", "--json")), home.hcCalls)
    }

    @Test
    fun `new - a live session of that name is opened, not made again`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to """{"address":"t9","state":"live"}"""))
        val r = run(ActionCommands.create("MyApp", null, "claude"))
        assertEquals(Triple(true, "exists", "t9"), Triple(r.ok, r.why, r.address))
        assertEquals(listOf(call("get", "myapp", "--json")), home.hcCalls)
    }

    @Test
    fun `new - shell in ~ project folder, kept and parentless, then the command typed into it`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to """{"error":{"kind":"not_found"}}""", "run" to """{"address":"t1z","state":"live"}"""), mapOf("get" to 1))
        val folder = File(home.dir, "project/MyApp").apply { mkdirs() }
        val command = "claude --channels plugin:telegram@claude-plugins-official"
        val r = run(ActionCommands.create("MyApp", null, command))
        assertEquals(Triple(true, null, "t1z"), Triple(r.ok, r.why, r.address))
        assertEquals(
            listOf(
                call("get", "myapp", "--json"),
                call("run", "--bg", "--name", "myapp", "--cwd", folder.path, "--keep", "--no-parent", "--json"),
                call("send", "t1z", command, "--json"),
            ),
            home.hcCalls,
        )
    }

    @Test
    fun `new - no folder found, or a given folder missing - asks instead of guessing`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to """{"error":{"kind":"not_found"}}"""), mapOf("get" to 1))
        assertEquals("no-folder", run(ActionCommands.create("nothere-sct", null, "claude")).why)
        assertEquals("no-folder", run(ActionCommands.create("x", "/nope/sct", "claude")).why)
        assertFalse(home.hcCalls.any { it.startsWith("[\"run\"") })
    }

    @Test
    fun `command - typed as keys into an empty input box (D103)`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("read" to "{\"text\":\"❯ /effort\\n  ⎿ Set effort\\n────\\n❯ \\n────\"}"))
        assertTrue(run(ActionCommands.command("t5", "/effort")).ok)
        assertEquals(listOf(call("read", "t5", "--json"), call("keys", "t5", "/", "e", "f", "f", "o", "r", "t", "enter", "--json")), home.hcCalls)

        assertFailsWith<IllegalArgumentException> { ActionCommands.command("t5", "/effort; rm -rf ~") }
    }

    @Test
    fun `command - a greyed hint in the box is typed over, a draft gets its slash taken back (2026-12-04)`() {
        if (!FakeHome.available) return
        fun box(line: String) = "{\"text\":\"────\\n$line\\n────\\n  Haiku 5.5\"}"
        val hinted = FakeHome().apply { recordingHc(mapOf("read" to box("❯\u00a0Try \\\"fix typecheck errors\\\"")), later = mapOf("read" to listOf(box("❯\u00a0/")))) }
        assertTrue(ActionResult.parse(hinted.run(ActionCommands.command("t5", "/compact")).joinToString("\n")).ok)
        assertEquals(
            listOf(call("read", "t5", "--json"), call("keys", "t5", "/", "--json"), call("read", "t5", "--json"),
                call("keys", "t5", "c", "o", "m", "p", "a", "c", "t", "enter", "--json")),
            hinted.hcCalls,
        )

        val drafted = FakeHome().apply { recordingHc(mapOf("read" to box("❯\u00a0hello")), later = mapOf("read" to listOf(box("❯\u00a0hello/")))) }
        assertEquals("input", ActionResult.parse(drafted.run(ActionCommands.command("t5", "/compact")).joinToString("\n")).why)
        assertEquals(
            listOf(call("read", "t5", "--json"), call("keys", "t5", "/", "--json"), call("read", "t5", "--json"), call("keys", "t5", "backspace", "--json")),
            drafted.hcCalls,
        )

        // The / never showed (a lost key, a slow screen): nothing is taken back — a backspace would eat the draft's last letter.
        val stuck = FakeHome().apply { recordingHc(mapOf("read" to box("❯\u00a0hello"))) }
        assertEquals("input", ActionResult.parse(stuck.run(ActionCommands.command("t5", "/compact")).joinToString("\n")).why)
        assertFalse(stuck.hcCalls.any { "backspace" in it })
    }

    @Test
    fun `read - the screen text comes back`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("read" to "{\"complete\":true,\"how\":\"screen\",\"text\":\"Color?\\n❯ 1. red\"}"))
        assertEquals("Color?\n❯ 1. red", run(ActionCommands.read("t5")).text)
        assertEquals(listOf(call("read", "t5", "--json")), home.hcCalls)
    }

    @Test
    fun `mcps - MCP config files in ~ claude, not the auth cache`() {
        if (!FakeHome.available) return
        File(home.dir, ".claude").mkdirs()
        listOf("playwright-mcp.json", "mcp-needs-auth-cache.json", "settings.json").forEach { File(home.dir, ".claude/$it").writeText("{}") }
        assertEquals(listOf("~/.claude/playwright-mcp.json"), run(ActionCommands.mcps()).files)
    }

    @Test
    fun `agents - global personas and the project's own, named by their front matter`() {
        if (!FakeHome.available) return
        File(home.dir, ".claude/agents").mkdirs()
        File(home.dir, ".claude/agents/pm.md").writeText("---\nname: pm\ndescription: x\n---\nbody")
        File(home.dir, ".claude/agents/noname.md").writeText("no front matter")
        File(home.dir, "project/blog/.claude/agents").mkdirs()
        File(home.dir, "project/blog/.claude/agents/w.md").writeText("---\nname: blog-writer\n---")
        assertEquals(listOf("noname", "pm"), run(ActionCommands.agents(null)).files)
        assertEquals(listOf("blog-writer", "noname", "pm"), run(ActionCommands.agents("blog")).files)
    }

    @Test
    fun `commands - enabled plugins' skills and commands as plugin-name, plus the user's and the folder's (D119)`() {
        if (!FakeHome.available) return
        val claude = File(home.dir, ".claude").apply { mkdirs() }
        val on = File(home.dir, ".claude/plugins/cache/m/caveman/1").apply { File(this, "skills/caveman").mkdirs(); File(this, "skills/caveman/SKILL.md").writeText("x"); File(this, "commands").mkdirs(); File(this, "commands/caveman-help.md").writeText("x") }
        val off = File(home.dir, ".claude/plugins/cache/m/superpowers/1").apply { File(this, "skills/brainstorm").mkdirs(); File(this, "skills/brainstorm/SKILL.md").writeText("x") }
        File(claude, "plugins/installed_plugins.json").writeText("""{"plugins":{"caveman@m":[{"installPath":"${on.path}"}],"superpowers@m":[{"installPath":"${off.path}"}]}}""")
        File(claude, "settings.json").writeText("""{"enabledPlugins":{"caveman@m":true,"superpowers@m":false}}""")
        File(claude, "commands").mkdirs(); File(claude, "commands/deploy.md").writeText("x")
        val project = File(home.dir, "project/app/.claude/skills/run-tests").apply { mkdirs(); File(this, "SKILL.md").writeText("x") }
        val r = run(ActionCommands.commands(project.parentFile.parentFile.parentFile.path))
        assertEquals(listOf("caveman:caveman", "caveman:caveman-help", "deploy", "run-tests"), r.files)
    }

    @Test
    fun `folders - where sessions work, the base folders guessed from them, what is under each (D126)`() {
        if (!FakeHome.available) return
        val h = home.dir.path
        listOf("project/a", "project/b", "work/x", "work/y", "work/.hidden").forEach { File(home.dir, it).mkdirs() }
        listOf("other/q", "/tmp/sct-scratch-demo").forEach { File(if (it.startsWith("/")) File(it) else File(home.dir, it), "").mkdirs() }
        home.recordingHc(mapOf("ls" to """{"terminals":[{"address":"t1","cwd":"$h/work/x"},{"address":"t2","cwd":"$h/project/a"},{"address":"t3","cwd":"$h/work/y"},{"address":"server/t5","cwd":"$h/project/b"},{"address":"t4","cwd":"$h"},{"address":"t6","cwd":"$h/other/q"},{"address":"t7","cwd":"/tmp/sct-scratch-demo"}]}"""))
        val r = run(ActionCommands.folders(emptyList()))
        // other machines', ~ and scratch folders under /tmp left out
        assertEquals(listOf("$h/other/q", "$h/project/a", "$h/work/x", "$h/work/y"), r.folders)
        // ~/work holds two sessions' folders: a base; ~/other and ~/project hold one each: not guessed
        assertEquals(listOf("x", "y"), r.bases["$h/work"])
        assertEquals(null, r.bases.keys.firstOrNull { it == "$h/other" })
        assertEquals(h, r.home)
        val given = run(ActionCommands.folders(listOf("$h/work", "$h/nowhere")))
        assertEquals(mapOf("$h/work" to listOf("x", "y"), "$h/nowhere" to null), given.bases)
    }

    @Test
    fun `new - a name is looked for under the given base folders (D126)`() {
        if (!FakeHome.available) return
        val h = home.dir.path
        File(home.dir, "work/x").mkdirs()
        home.recordingHc(mapOf("get" to """{"error":{"kind":"not_found"}}""", "run" to """{"address":"t1z","state":"live"}"""), mapOf("get" to 1))
        assertEquals("$h/work/x", run(ActionCommands.create("x", null, "claude", listOf("$h/work"))).let { home.hcCalls.first { c -> c.startsWith("[\"run\"") } }.substringAfter("\"--cwd\",\"").substringBefore("\""))
        assertFailsWith<IllegalArgumentException> { ActionCommands.folders(listOf("relative/path")) }
    }

    @Test
    fun `files - paths holding the query, file names starting with it first, build and hidden folders skipped (D24)`() {
        if (!FakeHome.available) return
        val root = File(home.dir, "proj").apply { mkdirs() }
        listOf("src/Main.kt", "src/MainActivity.kt", "docs/main-notes.md", "build/Main.class", ".hidden/main.txt", "README.md")
            .forEach { File(root, it).apply { parentFile.mkdirs(); writeText("x") } }
        val r = run(ActionCommands.files(root.path, "main"))
        assertEquals(listOf("src/Main.kt", "docs/main-notes.md", "src/MainActivity.kt"), r.files)
    }

    @Test
    fun `usage - the weekly cache as hcl reads it`() {
        if (!FakeHome.available) return
        File(home.dir, ".cache/claude-usage").mkdirs()
        File(home.dir, ".cache/claude-usage/week.json").writeText("""{"used_percentage":67,"resets_at":1796248800,"asof":1796135755,"host":"desk"}""")
        assertEquals(WeekUsage(67, 1796248800, 1796135755), run(ActionCommands.usage()).usage)
        assertEquals("no-usage", ActionResult.parse(FakeHome().run(ActionCommands.usage()).joinToString("\n")).why)
    }

    @Test
    fun `only checked names and keys reach the command line`() {
        assertFailsWith<IllegalArgumentException> { ActionCommands.keys("t5", listOf("ctrl+c")) }
        assertFailsWith<IllegalArgumentException> { ActionCommands.keys("t5", listOf("enter; rm")) }
        assertFailsWith<IllegalArgumentException> { ActionCommands.send("server/t5", "x") }
        assertFailsWith<IllegalArgumentException> { ActionCommands.answer("t5", 1, "x y", listOf("1")) }
        assertFailsWith<IllegalArgumentException> { ActionCommands.create("../etc", null, "claude") }
        assertTrue(ActionCommands.PAD.none { it.startsWith("ctrl") })
    }
}
