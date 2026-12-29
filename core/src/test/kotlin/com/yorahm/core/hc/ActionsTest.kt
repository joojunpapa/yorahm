package com.yorahm.core.hc

import com.yorahm.core.system.SessionSystems
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.FilePaths
import com.yorahm.core.transcript.TranscriptCommands
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The commands of [ActionCommands] through real python3 against a fake hc that records exactly what it was called with. */
class ActionsTest {
    private val home = FakeHome()
    private fun run(command: String) = ActionResult.parse(home.run(command).joinToString("\n"))
    /** hc asked for no key at all: it waits until nobody types at the terminal. */
    private val wait = call("connect", "terminal.keys", "t5")
    private fun call(vararg argv: String) = argv.joinToString(",", "[", "]") { kotlinx.serialization.json.JsonPrimitive(it).toString() }
    private fun blocked(turn: Int, kind: String) = """{"address":"t5","state":"live","turn":$turn,"status":{"state":"blocked","kind":"$kind"}}"""

    @Test
    fun `send - the typed text reaches hc as one argument, byte for byte`() {
        if (!FakeHome.available) return
        home.recordingHc()
        val text = "홑'따옴표' 겹\"따옴표\" \$(rm -rf ~) `백틱` \\역슬래시\n둘째 줄 ; | &"
        assertTrue(run(ActionCommands.send("t5", text)).ok)
        assertEquals(text, home.argvs.first { it[0] == "paste" }[2])
        assertEquals(listOf("> $text"), home.typed)
    }

    @Test
    fun `queued words keep their target and report which part changed without typing`() {
        if (!FakeHome.available) return
        val shown = com.yorahm.core.state.Session("t5", foreground = "claude",
            conversation = com.yorahm.core.state.SessionConversation(com.yorahm.core.state.AgentKind.CLAUDE, "known"))
        val commands = listOf(ActionCommands.send("t5", "hello"), ActionCommands.sendFiles("t5", listOf("/tmp/photo.png"), ""), ActionCommands.command("t5", "/compact"))
        val live = """{"address":"t5","state":"live","foreground":{"name":"claude"},"status":{"state":"idle"},"conversation":{"id":"another"}}"""
        for ((why, record) in listOf("program" to live.replace("claude", "codex"), "talk" to live)) {
            for (command in commands) {
                val attempt = FakeHome().apply { recordingHc(mapOf("get" to record, "read" to screenJson("$rule\n❯\n$rule"))) }
                assertEquals(why, attempt.result(withKeyTarget(command, shown)).why)
                assertTrue(attempt.argvs.none { it[0] in setOf("paste", "keys") })
            }
        }
    }

    @Test
    fun `send - not while a menu or picker waits for keys, its Enter would pick (a global default in effort)`() {
        if (!FakeHome.available) return
        val screen = "  low  medium  high\n  ←/→ to adjust · s to use this session only · Enter to save · Esc to cancel"
        home.recordingHc(mapOf("read" to "{\"text\":\"${screen.replace("\n", "\\n")}\"}"))
        // The screen it saw comes back: the app shows the menu from it, no second read that may fail (2026-12-04:
        // the refusal's red line alone, no keys, no menu).
        val refused = run(ActionCommands.send("t5", "안녕"))
        assertEquals(listOf(false, "menu", screen), listOf(refused.ok, refused.why, refused.screen?.text))
        assertEquals(listOf(wait, call("read", "t5", "--json"), call("get", "t5", "--json")), home.hcCalls)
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
        val helper = javaClass.getResource("/com/yorahm/core/hc/machine.py")!!.readText()
        val names = Regex("""SKILL_NAMES = \(([^)]*)\)""").find(helper)!!.groupValues[1].split(",").map { it.trim().trim('"') }.filter { it.isNotEmpty() }
        assertEquals(names, AppSkills.ALL.keys.toList())
        AppSkills.ALL.forEach { (name, text) -> assertTrue(text.startsWith("---\nname: $name\n"), name) }
        assertTrue("At most ${FilePaths.MAX_IN_TEXT} per answer" in FilesSkill.TEXT)
    }

    private fun screenJson(text: String) = "{\"text\":" + kotlinx.serialization.json.JsonPrimitive(text) + "}"
    private fun agent(name: String) = """{"address":"t5","state":"live","turn":3,"cols":120,"rows":40,"foreground":{"name":"$name"},"status":{"state":"idle"}}"""
    private val rule = "─".repeat(40)
    private val FakeHome.pastes get() = argvs.filter { it[0] == "paste" }.map { it[2] }
    private fun FakeHome.pictures() = argvs.filter { it[0] in setOf("paste", "keys", "attach") }.map { it[2] }

    @Test
    fun `send_files - each path pasted alone, then the words, then Enter through the adapter (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf("read" to screenJson("$rule\n\u276f\n$rule"), "get" to agent("claude")),
            afterPastes = listOf("[Image #1]", "[Image #1] [Image #2]", "[Image #1] [Image #2] 두 장 봐 줘").map {
                screenJson("$rule\n❯ $it\n$rule")
            },
        )
        assertTrue(run(ActionCommands.sendFiles("t5", listOf("/h/yorahm-files/a.jpg", "/h/yorahm-files/b 사진.jpg"), " 두 장 봐 줘 ")).ok)
        assertEquals(listOf("/h/yorahm-files/a.jpg", "/h/yorahm-files/b 사진.jpg", "두 장 봐 줘", "enter"), home.pictures())
    }

    @Test
    fun `send_files verifies the second picture before typing the message`() {
        if (!FakeHome.available) return
        val empty = screenJson("$rule\n❯\n$rule")
        val first = screenJson("$rule\n❯ [Image #1]\n$rule")
        home.recordingHc(
            mapOf("read" to empty, "get" to agent("claude")),
            afterPastes = listOf(first, first),
        )
        val result = run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg", "/h/b.jpg"), "look"))
        assertFalse(result.ok)
        assertEquals("input", result.why)
        assertEquals(listOf("/h/a.jpg", "/h/b.jpg", "ctrl+u"), home.pictures(), "what went in is taken out again: left there it would keep the next message out")
        assertFalse(result.left)
        assertTrue("\r" !in home.attached)
    }

    @Test
    fun `send_files - a box that nobody can see proves nothing, and what is not ours stays`() {
        if (!FakeHome.available) return
        val empty = "$rule\n❯\n$rule"
        fun box(words: String) = screenJson("$rule\n❯ $words\n$rule")
        fun send(paths: List<String>, afterPastes: List<String>, afterKeys: List<String> = emptyList()) = FakeHome().run {
            recordingHc(mapOf("read" to screenJson(empty), "get" to agent("claude")), afterPastes = afterPastes, afterKeys = mapOf("read" to afterKeys, "get" to listOf(agent("claude"))))
            ActionResult.parse(run(ActionCommands.sendFiles("t5", paths, "look")).joinToString("\n")) to pictures()
        }
        // Enter was pressed, a window came over the box and no turn has begun: the words can be in there still.
        val (covered, keys) = send(listOf("/h/a.jpg"), listOf(box("[Image #1]"), box("[Image #1] look")), listOf(screenJson("  a\n  Enter to select · Esc to cancel")))
        assertEquals(Triple(false, "unconfirmed", true), Triple(covered.ok, covered.why, covered.left))
        assertEquals(listOf("/h/a.jpg", "look", "enter"), keys)
        // Somebody at the desk has put another picture there meanwhile.
        val (other, pressed) = send(listOf("/h/a.jpg", "/h/b.jpg"), listOf(box("[Image #1]"), box("[Image #7]")))
        assertEquals(Triple(false, "input", true), Triple(other.ok, other.why, other.left))
        assertEquals(listOf("/h/a.jpg", "/h/b.jpg"), pressed)
    }

    @Test
    fun `what is attached to Antigravity's own box is seen, folded in a narrow terminal and opened up`() {
        if (!FakeHome.available) return
        val clip = "\uD83D\uDCCE"
        fun why(over: String) = FakeHome().run {
            recordingHc(mapOf("read" to screenJson("  ok\n\n$over\n$rule\n>\n$rule"), "get" to agent("agy")))
            ActionResult.parse(run(ActionCommands.send("t5", "글")).joinToString("\n")).why
        }
        assertEquals("draft", why("  \u25b8 $clip 1 media attached (file, 2 KB,\n  image/png)  (ctrl+o to expand)"))
        assertEquals("draft", why("  \u25be $clip 2 Media(s) attached\n    1. file · 2 KB · image/png\n    2. file · 2 KB · image/png\n  (ctrl+o to collapse)"))
        assertTrue(why("  \u25b8 $clip 1 media attached (file, 2 KB, image/png)\n\n  said by somebody") != "draft", "not over the box itself")
    }

    @Test
    fun `a message as long as before the helper grew still goes in one command`() {
        // Linux takes 128 KB as one argument at most, and sshd passes the command as one.
        for (length in listOf(1, 54_174, 70_000)) {
            val command = ActionCommands.send("t5", "x".repeat(length))
            assertTrue(command.length < 128 * 1024, "$length: ${command.length}")
        }
        if (!FakeHome.available) return
        home.recordingHc()
        val long = "가".repeat(20_000)
        assertTrue(run(ActionCommands.send("t5", long)).ok)
        assertEquals(long, home.argvs.first { it[0] == "paste" }[2])
        assertEquals(listOf("> $long"), home.typed)
    }

    @Test
    fun `a helper goes out as the program it is, without its comments and docstrings`() {
        if (!FakeHome.available) return
        val same = """
            import ast, base64, io, sys, tokenize, zlib

            class Read(ast.NodeTransformer):
                "Python's own view of a docstring: a statement that is only a text."
                def visit_Expr(self, line):
                    return None if isinstance(line.value, ast.Constant) else line

            sent, whole = zlib.decompress(base64.b64decode(sys.argv[1])).decode(), sys.stdin.read()
            print(ast.dump(ast.parse(sent)) == ast.dump(Read().visit(ast.parse(whole))), len(sent) < len(whole), sum(token.type == tokenize.COMMENT for token in tokenize.generate_tokens(io.StringIO(sent).readline)))
        """.trimIndent()
        val knows = "hc/common system/system system/hc hc/programs system/hc_records"
        val alone = "hc/common system/system hc/programs" // it asks no session system for anything
        val sid = "11111111-2222-3333-4444-555555555555"
        for ((name, command) in listOf(
            "$knows system/hc_acts system/hc_window hc/replies hc/session hc/claude_home hc/claude_screen hc/claude_box hc/press hc/claude_dialogs hc/agent_box hc/codex_home hc/agent_front hc/shell_run hc/words hc/talk hc/entry" to ActionCommands.send("t5", "hello"),
            "$knows system/hc_acts hc/replies hc/session hc/press hc/agent_box hc/codex_home hc/agent_front hc/agent_dialogs hc/entry" to ActionCommands.codexKeys("t5", null, listOf("up")),
            "$knows system/hc_here system/hc_acts system/hc_window system/hc_stop_view hc/replies hc/session hc/bases hc/agent_box hc/press hc/shell_run hc/launch hc/entry" to ActionCommands.agyStartup("t5", "a".repeat(32)),
            "$knows system/hc_here hc/replies hc/session hc/bases hc/machine hc/entry" to ActionCommands.folders(HcSystem, emptyList()), "$alone hc/replies hc/session hc/bases hc/machine hc/entry" to ActionCommands.mcps(),
            "hc/common system/system system/hc system/hc_here system/yorahm_present system/here" to SessionSystems.KNOWN.here, "$knows system/hc_acts hc/replies hc/session hc/press hc/ending hc/entry" to ActionCommands.rm("t5"),
            "$knows system/hc_acts hc/replies hc/session hc/press hc/keys hc/entry" to ActionCommands.keys("t5", listOf("up")), "hc/common system/system system/hc hc/replies hc/session hc/claude_screen hc/entry" to ActionCommands.read("t5"),
            "hc/claude_home transcript/transcript" to TranscriptCommands.subagents(sid), "$knows hc/claude_home transcript/pages transcript/claude" to TranscriptCommands.last("t5"),
            "$knows hc/codex_home transcript/pages transcript/codex_quota transcript/codex" to CodexTranscript.accountUsage(listOf("t5")), "$knows transcript/pages transcript/agy_quota transcript/agy" to AgyTranscript.accountUsage(listOf("t5")),
            "$alone hc/codex_home transcript/pages transcript/codex_quota transcript/codex" to CodexTranscript.models(), "$alone transcript/pages transcript/agy_quota transcript/agy" to AgyTranscript.models(),
            "$knows system/hc_acts hc/codex_home hc/replies hc/press hc/agent_box transcript/pages transcript/codex_link transcript/codex" to CodexTranscript.link("t5"),
        )) {
            val p = ProcessBuilder("python3", "-c", same, command.split(" ").first { it.length > 1000 }).start()
            p.outputStream.use { out -> name.split(' ').forEach { out.write(javaClass.getResource("/com/yorahm/core/$it.py")!!.readBytes()) } }
            assertEquals("True True 0", p.inputStream.bufferedReader().readText().trim(), name)
        }
    }

    @Test
    fun `send_files - pictures alone, no words (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf("read" to screenJson("\u203a Ask Codex to do anything"), "get" to agent("codex")),
            afterPastes = listOf(screenJson("› [Image #1]")),
        )
        assertTrue(run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "")).ok)
        assertEquals(listOf("/h/a.jpg", "enter"), home.pictures())
    }

    @Test
    fun `send_files - the path of a file that is no picture goes in with the words, alone it is not pasted`() {
        if (!FakeHome.available) return
        // Alone no agent takes it as a picture: its path stood in the box, the message was refused and so was the next one (2026-12-24).
        val notes = "/h/yorahm-files/notes 1.txt"
        val none = mapOf("read" to screenJson("$rule\n\u276f\n$rule"), "get" to agent("claude"))
        for ((words, sent) in listOf(" what is in it? " to "what is in it?\n$notes\n/h/b.PDF", "" to "$notes\n/h/b.PDF")) {
            home.recordingHc(none)
            assertTrue(run(ActionCommands.sendFiles("t5", listOf(notes, "/h/b.PDF"), words)).ok)
            assertEquals("> $sent", home.typed.last())
            assertEquals("", home.attached)
        }
        val mixed = FakeHome().apply {
            recordingHc(none, afterPastes = listOf(screenJson("$rule\n❯ [Image #1]\n$rule"), screenJson("$rule\n❯ [Image #1] both\n$notes\n$rule")))
        }
        val sent = mixed.result(ActionCommands.sendFiles("t5", listOf(notes, "/h/a.JPG"), "both"))
        assertTrue(sent.ok, sent.toString())
        assertEquals(listOf("/h/a.JPG", "both\n$notes", "enter"), mixed.pictures())
    }

    @Test
    fun `send_files - a picture that the agent does not take leaves nothing in the box`() {
        if (!FakeHome.available) return
        // Its path is all that stands there then, broken where the box is narrow: nothing of the person's is lost with it.
        for ((name, box) in listOf("claude" to "$rule\n\u276f /h/yorahm-files/\n  gone.png\n$rule", "codex" to "\u203a /h/yorahm-files/gone.png")) {
            val attempt = FakeHome().apply {
                recordingHc(
                    mapOf("read" to screenJson(if (name == "claude") "$rule\n❯\n$rule" else "› Ask Codex to do anything"), "get" to agent(name)),
                    afterPastes = listOf(screenJson(box)),
                )
            }
            assertEquals("input", attempt.result(ActionCommands.sendFiles("t5", listOf("/h/yorahm-files/gone.png"), "look")).why, name)
            assertEquals(listOf("/h/yorahm-files/gone.png", "ctrl+u"), attempt.pictures(), name)
        }
    }

    @Test
    fun `send_files - never onto a person's draft (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf("read" to screenJson("$rule\n❯ hello\n$rule"), "get" to agent("claude")),
        )
        assertEquals("input", run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).why)
        assertEquals(emptyList(), home.pictures())
    }

    @Test
    fun `send_files - agy's box is looked at first, a waiting menu or dialog stops it (D233)`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("read" to screenJson("$rule\n> hello\n$rule"), "get" to agent("agy")))
        assertEquals("input", run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).why)
        assertEquals("", home.attached)
        val attachedOne = "  \u25b8 \uD83D\uDCCE 1 media attached (file, 2 KB, image/png)  (ctrl+o to expand)"
        // One that somebody attached at the desk would go along with the phone's words.
        val desk = FakeHome().apply { recordingHc(mapOf("read" to screenJson("$attachedOne\n$rule\n>\n$rule"), "get" to agent("agy"))) }
        assertEquals("draft", ActionResult.parse(desk.run(ActionCommands.send("t5", "글")).joinToString("\n")).why)
        assertEquals("", desk.attached)
        // It did not take the picture: the words do not go alone, and what it says about that is taken out of its box.
        val silent = FakeHome().apply {
            recordingHc(
                mapOf("read" to screenJson("$rule\n>\n$rule"), "get" to agent("agy")), afterPastes = listOf(screenJson("$rule\n> couldn't attach a.jpg: media too large\n$rule")),
                afterKeys = mapOf("read" to listOf(screenJson("$rule\n>\n$rule"))),
            )
        }
        val refused = ActionResult.parse(silent.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n"))
        assertEquals(Triple(false, "input", false), Triple(refused.ok, refused.why, refused.left))
        assertEquals(listOf("/h/a.jpg", "ctrl+u"), silent.pictures())
        val empty = FakeHome().apply {
            recordingHc(
                mapOf("read" to screenJson("$rule\n> Auto mode: edits & safe commands auto-approved (shift+tab to cycle)\n$rule"), "get" to agent("agy")),
                // It shows what is attached over its box, not in it.
                afterPastes = listOf(screenJson("$attachedOne\n$rule\n>\n$rule"), screenJson("$attachedOne\n$rule\n> 글\n$rule")),
                afterKeys = mapOf("read" to listOf(screenJson("$rule\n>\n$rule"))),
            )
        }
        assertTrue(ActionResult.parse(empty.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n")).ok)
        assertEquals(listOf("/h/a.jpg", "글", "enter"), empty.pictures())
        val menu = FakeHome().apply { recordingHc(mapOf("read" to screenJson("  a\n  Enter to select · Esc to cancel"), "get" to agent("claude"))) }
        assertEquals("menu", ActionResult.parse(menu.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n")).why)
        val asking = FakeHome().apply { recordingHc(mapOf("read" to screenJson("\u276f"), "get" to blocked(3, "permission"))) }
        assertEquals("blocked", ActionResult.parse(asking.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글")).joinToString("\n")).why)
    }

    @Test
    fun `send refused by hc comes back with hc's reason`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to blocked(4, "permission")))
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
        assertEquals("printf '\\n%s\\n' 'Yorahm Codex launch $next'; codex --no-daemon", home.argvs.first { it[0] == "paste" }[2].trim())
        assertEquals(listOf("> printf '\\n%s\\n' 'Yorahm Codex launch $next'; codex --no-daemon"), home.typed)
        val pastes = home.argvs.count { it[0] == "paste" }
        for ((text, program) in listOf(screen to "codex", "$screen\nactive command\ndemo$" to "bash",
                screen.replace("0.175.0", "0.176.0") to "bash", screen.replace(ticket, next) to "bash")) {
            record(text, program)
            assertEquals("stale", run(restart).why)
        }
        assertEquals(pastes, home.argvs.count { it[0] == "paste" })
    }

    @Test
    fun `AGY approval verifies which request it is and sends once-only option 1 or esc (D236)`() {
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
        home.recordingHc(
            mapOf(
                "get" to """{"state":"live","turn":4,"foreground":{"name":"agy"},"status":{"app":"antigravity","state":"blocked","kind":"permission"}}""",
                "read" to """{"text":${kotlinx.serialization.json.JsonPrimitive(prompt)}}""",
            ),
        )
        val asks = run(ActionCommands.look("t5")).agent!!.request!!
        assertEquals("echo hello" to null, asks.what to asks.reason)
        assertTrue(run(ActionCommands.agyAnswer("t5", asks.dialog, allow = true)).ok)
        assertEquals(listOf("1"), home.typed)
        assertTrue(run(ActionCommands.agyAnswer("t5", asks.dialog, allow = false)).ok)
        assertEquals(listOf("1", "esc"), home.typed)
        assertEquals("stale", run(ActionCommands.agyAnswer("t5", asks.dialog.reversed(), allow = true)).why)
        assertEquals(listOf("1", "esc"), home.typed)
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

    /** A terminal at which [ticket] was launched and has said [lines] since: as often as it is read, unless [later] has more. */
    private fun launched(what: String, ticket: String, vararg lines: String, program: String = "bash", state: String = "live", prompt: Boolean = true, later: List<String> = emptyList(), send: Pair<String, Int> = "{}" to 0) = FakeHome().apply {
        val screen = (listOf("Yorahm $what launch $ticket") + lines + listOf("demo$").filter { prompt }).joinToString("\n")
        recordingHc(
            mapOf("get" to """{"address":"t5","state":"$state","foreground":{"name":"$program"}}""", "read" to screenJson(screen), "paste" to send.first), mapOf("paste" to send.second),
            later = mapOf("read" to later.map { screenJson("$screen\n$it") }).filterValues { it.isNotEmpty() },
        )
    }
    private val ticket = "a".repeat(32)
    private val next = "b".repeat(32)

    @Test
    fun `AGY startup while it updates itself - complete only back at the shell with a version it can say (D236)`() {
        if (!FakeHome.available) return
        val updated = "Updated to 1.6.3. Please restart agy."
        fun phase(vararg lines: String, version: String? = null, program: String = "bash", state: String = "live", prompt: Boolean = true) =
            launched("AGY", ticket, *lines, program = program, state = state, prompt = prompt).run { version?.let { program("agy", "#!/bin/sh\necho '$it'\n") }; result(ActionCommands.agyStartup("t5", ticket)).let { it.startup to it.version } }
        sideBySide {
            for ((line, phase) in listOf("Updating Antigravity CLI..." to "updating", "Downloading 1.6.3" to "downloading", "Installing 1.6.3" to "installing", updated to "installing", "Checking" to "starting"))
                add { assertEquals(phase to null, phase("Hello", line, program = "agy", prompt = false), line) }
            for (line in listOf(updated, "Update complete")) add { assertEquals("complete" to "1.6.3", phase("Downloading 1.6.3", line, version = "1.6.3"), line) }
            // Odd: whichever version is there now, not the one that it said it would put there.
            add { assertEquals("complete" to "1.6.2", phase(updated, version = "1.6.2")) }
            add { assertEquals("unavailable" to null, phase(updated), "no program") }
            add { assertEquals("unavailable" to null, phase(updated, version = "agy version unknown")) }
            add { assertEquals("failed" to null, phase("Downloading 1.6.3", "Error: no network")) }
            for (line in listOf("bash: agy: command not found", "bash: /usr/bin/agy: No such file or directory")) add { assertEquals("missing" to null, phase(line)) }
            // It has ended, or the terminal has, and nothing says why.
            add { assertEquals("unavailable" to null, phase("Hello")) }
            add { assertEquals("unavailable" to null, phase("Hello", state = "finished", prompt = false)) }
            add { assertEquals("failed" to null, phase("Update failed", state = "finished", prompt = false)) }
            // Another launch since, or none in sight any more.
            add { assertEquals("unavailable" to null, launched("AGY", next, "Downloading").result(ActionCommands.agyStartup("t5", ticket)).let { it.startup to it.version }) }
            for ((state, phase) in listOf("live" to "starting", "finished" to "unavailable")) add {
                val home = FakeHome().apply { recordingHc(mapOf("get" to """{"state":"$state","foreground":{"name":"agy"}}""", "read" to screenJson("something else"))) }
                assertEquals(phase, home.result(ActionCommands.agyStartup("t5", ticket)).startup)
            }
        }
    }

    @Test
    fun `AGY restart - the same shell gets the command once more, marked, only after an update that is complete (D236)`() {
        if (!FakeHome.available) return
        val restart = ActionCommands.restartAgy("t5", ticket, next, "agy --model gemini-4-neon-medium")
        val typed = "printf '\\n%s\\n' 'Yorahm AGY launch $next'; agy --model gemini-4-neon-medium"
        fun FakeHome.agy() = apply { program("agy", "#!/bin/sh\necho 1.6.3\n") }
        val refused = """{"error":{"kind":"unavailable"}}""" to 1
        sideBySide {
            add { launched("AGY", ticket, "Update complete").agy().run { assertTrue(result(restart).ok); assertEquals(typed, argvs.first { it[0] == "paste" }[2].trim()); assertEquals(listOf("> $typed"), this.typed) } }
            // Still at it, failed, launched once more by someone else, or gone: nothing is typed.
            for (home in listOf(
                launched("AGY", ticket, "Update complete", program = "agy", prompt = false).agy(), launched("AGY", ticket, "Error: no network").agy(),
                launched("AGY", next, "Update complete").agy(), launched("AGY", ticket, "Update complete"),
            )) add { assertEquals("stale" to false, home.result(restart).why to home.argvs.any { it[0] == "paste" }) }
            // hc was not sure, but the terminal shows that the command arrived.
            add { assertEquals(null to true, launched("AGY", ticket, "Update complete", later = listOf("Yorahm AGY launch $next"), send = refused).agy().result(restart).let { it.why to it.ok }) }
            add { assertEquals("unavailable" to false, launched("AGY", ticket, "Update complete", send = refused).agy().result(restart).let { it.why to it.ok }) }
            for (other in listOf("claude", "agy\nls", "agyx")) add { launched("AGY", ticket, "Update complete").agy().run { assertEquals("input", result(ActionCommands.restartAgy("t5", ticket, next, other)).why, other); assertEquals(emptyList(), hcCalls) } }
        }
    }

    @Test
    fun `Codex restart - hc was not sure, the terminal shows that the command arrived - and nothing but Codex is started`() {
        if (!FakeHome.available) return
        val lines = arrayOf("Updating Codex via installer...", "Codex CLI 0.179.0 installed successfully.", "🎉 Update ran successfully! Please restart Codex.")
        val refused = """{"error":{"kind":"unavailable"}}""" to 1
        fun restart(command: String, later: List<String> = emptyList(), version: String = "codex-cli 0.179.0") =
            launched("Codex", ticket, *lines, later = later, send = refused).apply { program("codex", "#!/bin/sh\necho $version\n") }.result(ActionCommands.restartCodex("t5", ticket, next, command)).let { it.why to it.ok }
        assertEquals(null to true, restart("codex", later = listOf("", "Yorahm Codex launch $next")))
        assertEquals("unavailable" to false, restart("codex"))
        assertEquals("input" to false, restart("claude"))
        assertEquals("stale" to false, restart("codex", version = "0.179.0"), "a program that does not say its version as Codex does")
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

    /**
     * The fake terminal shows [screen]; [later] = what it shows at its second, third… read. [msg] = hc's line; [slow] = what
     * hc holds back while someone types there.
     */
    private fun terminal(
        screen: String, state: String = "blocked", kind: String? = null, agent: String = "claude", pid: Long = 1, later: List<String> = emptyList(),
        afterKeys: List<String> = emptyList(), afterPastes: List<String> = emptyList(), msg: String = ASKED, laterMsg: List<String> = emptyList(), app: String = if (agent == "claude") "claude-code" else agent, slow: Map<String, List<Double>> = emptyMap(),
    ): FakeHome {
        fun get(msg: String) = """{"address":"t5","state":"live","turn":4,"foreground":{"name":"$agent","pid":$pid},"status":{"app":"$app","state":"$state"${kind?.let { ""","kind":"$it"""" }.orEmpty()},"msg":"$msg"}}"""
        return FakeHome().apply {
            recordingHc(
                mapOf("read" to screenJson(screen), "get" to get(msg)),
                later = mapOf("read" to later.map(::screenJson), "get" to laterMsg.map(::get)).filterValues { it.isNotEmpty() }, slow = slow,
                afterKeys = mapOf("read" to afterKeys.map(::screenJson)), afterPastes = afterPastes.map(::screenJson),
            )
        }
    }
    private fun FakeHome.result(command: String) = ActionResult.parse(run(command).joinToString("\n"))
    private val FakeHome.argvs get() = hcCalls.map { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonArray }
        .map { line -> line.map { (it as kotlinx.serialization.json.JsonPrimitive).content } }
    /** What reached the terminal: the keys pressed, and words pasted+entered or sent as 「> words」. */
    private val FakeHome.typed: List<String>
        get() {
            val out = mutableListOf<String>()
            val list = argvs.filter { "--if" !in it }
            var i = 0
            while (i < list.size) {
                val a = list[i]
                if (a[0] == "paste" && a.size > 2) {
                    val nextKey = (i + 1 until list.size).firstOrNull { list[it][0] in setOf("keys", "paste", "send") }
                    if (nextKey != null && list[nextKey][0] == "keys" && list[nextKey].subList(2, list[nextKey].size - 1) == listOf("enter")) {
                        out += "> " + a[2]
                        i = nextKey + 1
                        continue
                    }
                }
                when (a[0]) {
                    "keys" -> out += a.subList(2, a.size - 1).joinToString(" ")
                    "send" -> out += "> " + a[a.size - 2]
                }
                i++
            }
            return out
        }
    private val FakeHome.waits get() = hcCalls.count { it == wait }
    private val nothing = emptyList<String>()

    /** Cases that stand on their own, each with a home of its own: most of their time is python starting, or waiting. */
    private fun sideBySide(cases: MutableList<() -> Unit>.() -> Unit) = buildList(cases).parallelStream().forEach { it() }

    /** The id that comes with a screen, as the phone gets it. */
    private val ids = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun dialog(screen: String) = ids.getOrPut(screen) { terminal(screen).result(ActionCommands.read("t5")).screen!!.dialog }

    /** A tap on the choice [key] of the card read from [shown]. */
    private fun tap(shown: String, kind: String, key: String, words: String? = wordsRow(shown)) = ActionCommands.choose("t5", 4, kind, dialog(shown), key, words)
    private fun wordsRow(screen: String) = when (val q = QuestionScreen.parse(screen)) {
        is QuestionScreen.Ask -> q.other.key
        is QuestionScreen.Review -> null
        else -> ApprovalScreen.parse(screen, plan = true)?.other?.key
    }
    private fun choices(screen: String): List<QuestionScreen.Choice> = when (val q = QuestionScreen.parse(screen)) {
        is QuestionScreen.Ask -> q.choices + listOfNotNull(q.chat)
        is QuestionScreen.Review -> q.choices
        else -> (ApprovalScreen.parse(screen, plan = true) ?: ApprovalScreen.parse(screen, plan = false))!!.choices
    }
    private val allow = ActionCommands.permit("t5", 4, ASKED, allow = true)
    private val deny = ActionCommands.permit("t5", 4, ASKED, allow = false)

    @Test
    fun `allow - 1 on a plain Yes, deny - esc, in the layouts of every version (D253)`() {
        if (!FakeHome.available) return
        val names = listOf("permission-bash", "permission-bash-lines", "permission-write", "permission-edit", "permission-fetch", "short-permission", "permission-tall", "permission-helper")
        sideBySide { for (name in names)
            for ((s, t) in Dialogs.each(name)) for ((command, key) in listOf(allow to "1", deny to "esc")) add {
                val home = terminal(t, kind = "permission")
                assertTrue(home.result(command).ok, s)
                assertEquals(listOf(key) to 1, home.typed to home.waits, s)
            }
        }
    }

    @Test
    fun `allow - only a plain Yes, else the screen comes back for its own choices (D253)`() {
        if (!FakeHome.available) return
        // A workflow's 1 reads 「Yes, run it」, entering plan mode has no numbers — nor has the person's list above it any say.
        val yes = Dialogs.each("list-enter-plan").map { (s, t) -> "$s, Yes" to t.replace("❯ 1. Fix the cache limit", "❯ 1. Yes").also { check(it != t) } }
        for ((s, t) in Dialogs.each("workflow") + Dialogs.each("enter-plan") + Dialogs.each("list-enter-plan") + yes) {
            val home = terminal(t, kind = "permission")
            val r = home.result(allow)
            assertEquals(listOf(false, "not-yes", t.trimEnd(), dialog(t)), listOf(r.ok, r.why, r.screen?.text?.trimEnd(), r.screen?.dialog), s)
            assertEquals(nothing, home.typed, s)
        }
    }

    @Test
    fun `allow and deny - for the request the phone names, not for the next one of the same turn`() {
        if (!FakeHome.available) return
        // A helper's request takes the place of the first one: the turn stays, hc's line changes (measured).
        for (command in listOf(allow, deny)) {
            for ((s, t) in Dialogs.each("permission-helper")) {
                val home = terminal(t, kind = "permission", msg = "approve Bash: rm -rf build-output")
                assertEquals("changed" to nothing, home.result(command).why to home.typed, s)
            }
        }
        for ((turn, kind) in listOf(5L to "permission", 4L to "question")) {
            val moved = terminal(Dialogs.screen("2.1.355-120", "permission-bash"), kind = kind)
            assertEquals("changed" to nothing, moved.result(ActionCommands.permit("t5", turn, ASKED, allow = true)).why to moved.typed)
        }
    }

    @Test
    fun `allow and deny - not into a menu or the transcript that stands over the request`() {
        if (!FakeHome.available) return
        // Opened at the terminal before the request came: esc would close it, and the request would wait on. A plan is no
        // permission either, whoever asks.
        for (name in listOf("model", "help", "config", "effort", "transcript-permission", "plan", "plan-long")) for ((s, t) in Dialogs.each(name).filter { "-120" in it.first }) {
            for (command in listOf(allow, deny)) {
                val home = terminal(t, kind = "permission")
                val r = home.result(command)
                assertEquals(listOf("menu", t.trimEnd()) to nothing, listOf(r.why, r.screen?.text?.trimEnd()) to home.typed, s)
            }
        }
    }

    @Test
    fun `allow and deny - not while someone writes in a row of the dialog, a number is typed there`() {
        if (!FakeHome.available) return
        val written = listOf("permission-amend-yes", "permission-amend-no", "permission-tall-amend-yes", "permission-tall-amend-no", "permission-helper-amend-no")
        sideBySide {
            for (name in written) for ((s, t) in Dialogs.each(name)) for (command in listOf(allow, deny, tap(t, "permission", "4", words = null))) add {
                val home = terminal(t, kind = "permission")
                assertEquals("draft" to nothing, home.result(command).why to home.typed, s)
            }
        }
        // Too narrow for the hint that tells: a row that reads as it always does is not written in. Nor is the last one of a
        // web request, 「No, and tell Claude what to do differently」 as it stands: its rows never open.
        val cut = Dialogs.screen("2.1.355-120", "permission-bash").replace(" tab to amend · esc to cancel", " esc to cancel · …")
        val fetch = Dialogs.each("permission-fetch").map { (_, t) -> t.replace(" ❯ 1. Yes", "   1. Yes").replace("   3. No, and tell", " ❯ 3. No, and tell") }
        for (t in fetch + cut) {
            val home = terminal(t, kind = "permission")
            assertTrue(home.result(allow).ok)
            assertEquals(listOf("1"), home.typed)
        }
    }

    @Test
    fun `allow - from a row that takes words the cursor goes up to the first one before the number`() {
        if (!FakeHome.available) return
        // 「Yes, and don't ask again for: cargo build *」 can be written in as it stands: 1 there became part of it (measured).
        sideBySide {
            for ((name, ups) in listOf("permission-row-2" to 1, "permission-row-3" to 2, "permission-prefix" to 1)) for ((s, t) in Dialogs.each(name)) add {
                val up = Regex("(?m)^ ❯ ([23])\\. ").replace(t, "   $1. ").replace(Regex("(?m)^   1\\. Yes$"), " ❯ 1. Yes")
                check("❯ 1. Yes" in up)
                val home = terminal(t, kind = "permission", afterKeys = listOf(up))
                assertTrue(home.result(allow).ok, s)
                assertEquals(listOf(List(ups) { "up" }.joinToString(" "), "1"), home.typed, s)
            }
            add {
                val stuck = terminal(Dialogs.screen("2.1.355-120", "permission-prefix"), kind = "permission")
                assertEquals("changed" to listOf("up"), stuck.result(allow).why to stuck.typed, "no number into the row")
            }
        }
    }

    @Test
    fun `choose - each button lands on its own row, in both layouts (D252)`() {
        if (!FakeHome.available) return
        val kinds = listOf("single" to "question", "pair-2" to "question", "pair-review" to "question", "plan" to "permission", "plan-no-editor" to "permission", "workflow" to "permission")
        sideBySide {
            for ((name, kind) in kinds) for ((s, t) in Dialogs.each(name, listOf(Dialogs.OLD, "2.1.355"))) for (choice in choices(t)) add {
                val home = terminal(t, kind = kind)
                assertTrue(home.result(tap(t, kind, choice.key)).ok, "$s ${choice.key}")
                assertEquals(listOf(choice.key), home.typed, "$s ${choice.key}")
            }
        }
    }

    @Test
    fun `choose - nothing pressed once another dialog stands there, though turn and rows are the same (D18 D253)`() {
        if (!FakeHome.available) return
        val pairs = listOf(
            Triple("same-1", "same-2", "question"), // two questions, both Yes and No
            Triple("pair-1", "pair-2", "question"), Triple("pair-2", "pair-review", "question"),
            Triple("same-review", "same-review-changed", "question"), // the answers changed at the terminal
            Triple("plan", "plan-edited", "permission"), Triple("plan", "permission-bash", "permission"), Triple("plan", "model", "permission"),
            Triple("plan-long", "plan-end", "permission"), // the terminal shows another part of it
        )
        sideBySide {
            for ((phone, there, kind) in pairs) for ((s, t) in Dialogs.each(there, listOf(Dialogs.OLD, "2.1.355")).filter { "-120" in it.first }) {
                val shown = Dialogs.screen(s.substringBefore(' '), phone)
                for (command in listOf(tap(shown, kind, "1"), ActionCommands.answer("t5", 4, kind, dialog(shown), "esc"), ActionCommands.answer("t5", 4, kind, dialog(shown), "enter"))) add {
                    val home = terminal(t, kind = kind)
                    assertEquals("changed" to nothing, home.result(command).why to home.typed, "$phone, there $s")
                }
            }
        }
        val same = Dialogs.screen("2.1.355-120", "same-1")
        val words = terminal(Dialogs.screen("2.1.355-120", "same-2"), kind = "question")
        assertEquals("changed" to nothing, words.result(ActionCommands.answerText("t5", 4, "question", dialog(same), "3", "only the old ones")).why to words.typed)
        for ((turn, kind) in listOf(5L to "question", 4L to "permission")) {
            val moved = terminal(same, kind = "question")
            assertEquals("changed" to nothing, moved.result(ActionCommands.choose("t5", turn, kind, dialog(same), "1", "3")).why to moved.typed)
        }
        // A dialog hc has no kind for: nothing but the state says that the session has gone on.
        for ((state, why) in listOf("blocked" to null, "working" to "changed")) {
            val home = terminal(same, state = state)
            assertEquals(why to listOf("esc").filter { why == null }, home.result(ActionCommands.answer("t5", 4, "-", dialog(same), "esc")).why to home.typed, state)
        }
        // Someone goes on writing in the plan's row for changes, by now on the row's second line: Cancel would throw that away.
        for ((s, t) in Dialogs.each("plan-wrapped-words-more")) {
            val home = terminal(t, kind = "permission")
            val shown = Dialogs.screen(s.substringBefore(' '), "plan-wrapped-words")
            assertEquals("changed" to nothing, home.result(ActionCommands.answer("t5", 4, "permission", dialog(shown), "esc")).why to home.typed, s)
        }
    }

    @Test
    fun `a dialog stays the same one while only the cursor, the ticks or the hints change`() {
        if (!FakeHome.available) return
        for (set in listOf("2.1.337-120", "2.1.355-120")) {
            fun which(name: String) = dialog(Dialogs.screen(set, name)).substringBefore('.')
            for (others in listOf(listOf("single", "single-own-row", "draft-single", "named-single"), listOf("several", "draft-several"), listOf("permission-bash", "permission-row-2", "permission-row-3"), listOf("plan", "plan-own-row"))) {
                assertEquals(1, others.map(::which).toSet().size, "$set $others")
            }
            assertEquals(2, listOf("single", "single-own-row").map { dialog(Dialogs.screen(set, it)) }.toSet().size, "$set: the cursor stands elsewhere")
        }
    }

    @Test
    fun `the key pad - OK and Pick only on what the phone shows, the other keys while it is the same dialog (D253)`() {
        if (!FakeHome.available) return
        for ((s, t) in Dialogs.each("several")) {
            val moved = t.replace("❯ 1. [✔] Red", "  1. [✔] Red").replace("  2. [ ] Blue", "❯ 2. [ ] Blue").also { check(it != t) }
            fun pad(key: String) = terminal(moved, kind = "question").let { it.result(ActionCommands.answer("t5", 4, "question", dialog(t), key)).why to it.typed }
            for (key in listOf("enter", "space")) assertEquals("changed" to nothing, pad(key), "$s $key: the cursor stands elsewhere than on the phone")
            for (key in listOf("down", "up", "esc")) assertEquals(null to listOf(key), pad(key), "$s $key")
            for (key in listOf("enter", "space")) {
                val shown = terminal(t, kind = "question")
                assertEquals(null to listOf(key), shown.result(ActionCommands.answer("t5", 4, "question", dialog(t), key)).why to shown.typed, s)
            }
        }
        // Two commands too long for hc's line: turn, kind and line are the same for both (measured).
        for ((s, t) in Dialogs.each("long-2")) {
            val first = Dialogs.screen(s.substringBefore(' '), "long-1")
            val home = terminal(t, kind = "permission", msg = "permission prompt")
            assertEquals("changed" to nothing, home.result(ActionCommands.answer("t5", 4, "permission", dialog(first), "enter")).why to home.typed, s)
        }
        // A dialog hc has no kind for.
        val other = Dialogs.screen("2.1.355-120", "trust")
        val home = terminal(other)
        assertTrue(home.result(ActionCommands.answer("t5", 4, "-", dialog(other), "enter")).ok)
    }

    @Test
    fun `the key pad over a menu - only while one is open there and no dialog waits`() {
        if (!FakeHome.available) return
        fun pad(screen: String, state: String = "idle", agent: String = "claude") = terminal(screen, state = state, agent = agent).let { it.result(ActionCommands.menuKey("t5", dialog(screen), "enter")).why to it.typed }
        for (name in listOf("help", "config", "model", "agents-list", "transcript")) for ((s, t) in Dialogs.each(name)) assertEquals(null to listOf("enter"), pad(t), s)
        // Closed at the terminal, someone's words stand there: OK would send them.
        assertEquals("changed" to nothing, pad(Dialogs.screen("2.1.355-120", "working-draft"), state = "working"))
        // Answered, and the next request is up before the phone has heard of it: OK would allow it.
        for (name in listOf("long-2", "permission-bash")) assertEquals("changed" to nothing, pad(Dialogs.screen("2.1.355-120", name), state = "blocked"), name)
        // No hints the app knows: Claude's own file says that it waits, and the send refused for that brought up the pad.
        val plain = Dialogs.screen("2.1.355-120", "idle")
        for ((says, why) in listOf("waiting" to null, "idle" to "changed")) {
            val home = terminal(plain, state = "idle", pid = self).says(says)
            assertEquals(why to listOf("esc").filter { why == null }, home.result(ActionCommands.menuKey("t5", null, "esc")).why to home.typed, says)
        }
        // The phone still shows /help, /model is open there by now: OK would save another default model. Keys that only move go.
        val (help, model) = listOf("help", "model").map { Dialogs.screen("2.1.355-120", it) }
        for ((key, why) in listOf("enter" to "changed", "space" to "changed", "down" to null, "esc" to null)) {
            val home = terminal(model, state = "idle")
            assertEquals(why to listOf(key).filter { why == null }, home.result(ActionCommands.menuKey("t5", dialog(help), key)).why to home.typed, key)
        }
        // Another program's menu, as the app sees it.
        assertEquals(null to listOf("enter"), pad("  One\n  Two\n  press enter to confirm or esc to go back", agent = "bash"))
    }

    @Test
    fun `a key that hc did not press is never told as done`() {
        if (!FakeHome.available) return
        val finished = """{"error":{"kind":"finished"}}"""
        val shown = Dialogs.screen("2.1.355-120", "permission-bash")
        for (command in listOf(allow, deny, ActionCommands.answer("t5", 4, "permission", dialog(shown), "down"))) {
            val home = terminal(shown, kind = "permission").apply { recordingHc(mapOf("keys" to finished)) }
            assertEquals("gone" to false, home.result(command).let { it.why to it.ok })
        }
    }

    @Test
    fun `choose - steps out of the row for own words first, a number is typed there`() {
        if (!FakeHome.available) return
        sideBySide {
            for ((name, kind) in listOf("single-own-row" to "question", "plan-own-row" to "permission")) for ((s, t) in Dialogs.each(name).filter { "-120" in it.first }) add {
                val first = Dialogs.screen(s.substringBefore(' '), name.removeSuffix("-own-row"))
                val home = terminal(t, kind = kind, later = listOf(t, first))
                assertTrue(home.result(tap(first, kind, "2")).ok, s)
                assertEquals(listOf("up up", "2"), home.typed, s)
            }
            add {
                val own = Dialogs.screen("2.1.355-120", "single-own-row")
                val stuck = terminal(own, kind = "question")
                assertEquals("changed" to listOf("up up"), stuck.result(tap(own, "question", "1")).why to stuck.typed, "no number into the row")
            }
        }
    }

    @Test
    fun `answer_text - its row, then the words pasted and sent into the dialog, only while it is open (D173)`() {
        if (!FakeHome.available) return
        val words = "잘 익은 체리 'a' \$(x)\n둘째 줄"
        fun typedIn(screen: String, answer: String): String = screen.lineSequence().flatMap { line ->
            val at = listOf("Type something", "Tell Claude what to change").map(line::indexOf).firstOrNull { it >= 0 }
            if (at == null || !line.trimStart().startsWith("❯")) sequenceOf(line)
            else answer.lineSequence().mapIndexed { i, row -> (if (i == 0) line.take(at) else " ".repeat(at)) + row }
        }.joinToString("\n")
        for ((set, name, kind) in listOf(
            Triple("2.1.337-120", "single", "question"), Triple("2.1.355-120", "single", "question"), Triple("2.1.355-45", "pair-2", "question"), Triple("2.1.355-120", "plan", "permission"),
        )) {
            val t = Dialogs.screen(set, name)
            val selected = Dialogs.screen(set, "$name-own-row")
            val home = terminal(t, kind = kind, afterKeys = listOf(selected), afterPastes = listOf(typedIn(selected, words)))
            val result = home.result(ActionCommands.answerText("t5", 4, kind, dialog(t), "3", words))
            assertTrue(result.ok, "$set $name: $result, keys ${home.typed}, pastes ${home.pastes}")
            assertEquals(listOf("down", "> ${words.replace('\n', ' ')}"), home.typed, "$set $name")
            assertEquals(listOf(words.replace('\n', ' ')), home.pastes)
            assertTrue(home.argvs.none { it[0] == "send" })
        }

        val single = Dialogs.screen("2.1.355-120", "single")
        // The cursor never came to stand in the row: the words would go nowhere.
        val stuck = terminal(single, kind = "question")
        assertEquals("changed" to listOf("down"), stuck.result(ActionCommands.answerText("t5", 4, "question", dialog(single), "3", "체리")).why to stuck.typed)
        // Answered at the terminal in between: that is another dialog's row by then.
        val gone = terminal(single, kind = "question", later = listOf(single, Dialogs.screen("2.1.355-120", "single-own-row"), Dialogs.screen("2.1.355-120", "permission-bash")))
        assertEquals("changed" to listOf("down"), gone.result(ActionCommands.answerText("t5", 4, "question", dialog(single), "3", "체리")).why to gone.typed)
        // The next question has come, and the cursor stands in its row 3, where someone may be writing: nothing goes there.
        val next = terminal(single, kind = "question", afterKeys = listOf(Dialogs.screen("2.1.355-45", "pair-2-own-row")))
        assertEquals("changed" to listOf("down"), next.result(ActionCommands.answerText("t5", 4, "question", dialog(single), "3", "체리")).why to next.typed)
        // Enter was requested and its reply was lost: not told as done.
        val selected = Dialogs.screen("2.1.355-120", "single-own-row")
        val late = terminal(single, kind = "question", afterKeys = listOf(selected), afterPastes = listOf(typedIn(selected, "체리")))
        late.recordingHc(later = mapOf("keys" to listOf("no response")))
        assertEquals("unconfirmed", late.result(ActionCommands.answerText("t5", 4, "question", dialog(single), "3", "체리")).why)
    }

    @Test
    fun `answer_text ticks a multiple choice without submitting the dialog`() {
        if (!FakeHome.available) return
        val first = "──────────\nPick as many as you like\n\n❯ 1. [ ] Red\n  2. [ ] Blue\n  3. [ ] Type something\n\nEnter to select · Esc to cancel"
        val selected = first.replace("❯ 1.", "  1.").replace("  3.", "❯ 3.")
        val home = terminal(first, kind = "question", afterKeys = listOf(selected), afterPastes = listOf(selected.replace("[ ] Type something", "[x] green")))
        assertTrue(home.result(ActionCommands.answerText("t5", 4, "question", dialog(first), "3", "green")).ok)
        assertEquals(listOf("down"), home.typed, "its number would tick it, and the cursor stay")
        assertEquals(listOf("green"), home.pastes)
    }

    @Test
    fun `unsent words in the terminal's input box - no way of answering presses anything (D253)`() {
        if (!FakeHome.available) return
        // With and without the hint that says so: a list of suggestions takes its place.
        val drafts = listOf("draft-single", "draft-permission", "draft-plan", "draft-several", "named-draft-single", "draft-list-single", "draft-files-single", "draft-files-permission", "draft-commands-permission") +
            listOf("draft-tall-single", "draft-tall-permission", "draft-tall-plan", "draft-tall-several") // more lines than the box has: its ❯ is not on the screen
        sideBySide { for (name in drafts) for ((s, t) in Dialogs.each(name, Dialogs.NEW).filter { "2.1.355" in it.first }) {
            val kind = if ("permission" in name || "plan" in name) "permission" else "question"
            for (command in listOfNotNull(
                allow.takeIf { kind == "permission" }, deny.takeIf { kind == "permission" }, ActionCommands.choose("t5", 4, kind, dialog(t), "1", "3"),
                ActionCommands.answer("t5", 4, kind, dialog(t), "esc"), ActionCommands.answer("t5", 4, kind, dialog(t), "enter"), ActionCommands.answerText("t5", 4, kind, dialog(t), "3", "green"),
            )) add {
                val home = terminal(t, kind = kind)
                assertEquals("draft" to nothing, home.result(command).why to home.typed, s)
            }
        } }
        // 2.1.337 puts the words aside and gives the dialog the keys.
        val old = terminal(Dialogs.screen("2.1.337-120", "draft-permission"), kind = "permission")
        assertTrue(old.result(allow).ok)
        // Just cleared, the dialog is about to come up: there are no words to clear.
        val cleared = terminal(Dialogs.screen("2.1.355-120", "draft-plan").replace("❯\u00a0my unsent words", "❯"), kind = "permission")
        assertEquals("changed" to nothing, cleared.result(allow).why to cleared.typed)
    }

    @Test
    fun `unsent words are in an input box - neither a choice that reads like the hint nor the row under the old rule is one`() {
        if (!FakeHome.available) return
        val hint = Dialogs.screen("2.1.355-120", "single").replace("       Choose red", "       Send or clear your message to answer")
        // Up to 2.1.337 「❯ 4. Chat about this」 stands right under a rule, as the box's ❯ does.
        for ((t, key) in listOf(hint to "2", Dialogs.screen("2.1.337-120", "single-chat-row") to "4")) {
            val home = terminal(t, kind = "question", later = listOf(t, t.replace("❯ 4. Chat", "  4. Chat").replace("  1. Red", "❯ 1. Red")))
            assertTrue(home.result(tap(t, "question", key)).ok)
            assertEquals(key, home.typed.last())
        }
    }

    @Test
    fun `someone types at the terminal - hc's wait comes first, what stands there is looked at after it, then the key`() {
        if (!FakeHome.available) return
        val shown = Dialogs.screen("2.1.355-120", "permission-bash")
        val question = Dialogs.screen("2.1.355-120", "same-1")
        val idle = Dialogs.screen("2.1.355-120", "idle")
        sideBySide {
            for (command in listOf(allow, deny)) add {
                val home = terminal(shown, kind = "permission", afterKeys = listOf(idle), slow = mapOf("connect" to listOf(HELD)))
                assertTrue(home.result(command).ok)
                assertEquals(listOf("connect", "read", "get", "read", "get", "keys", "read"), home.argvs.map { it[0] })
            }
            for (command in listOf(tap(question, "question", "1"), ActionCommands.answer("t5", 4, "question", dialog(question), "esc"))) add {
                val home = terminal(question, kind = "question", afterKeys = listOf(idle))
                assertTrue(home.result(command).ok)
                assertEquals(listOf("connect", "read", "get", "read", "get", "keys", "read"), home.argvs.map { it[0] })
            }
            add {
                val home = terminal(idle, state = "idle")
                assertTrue(home.result(ActionCommands.command("t5", "/compact")).ok)
                assertEquals(listOf("connect", "read", "get", "read", "get", "keys"), home.argvs.map { it[0] })
            }
            // Someone began to type in the moment between: the key itself was held back and may have landed anywhere.
            add { assertEquals("unconfirmed", terminal(shown, kind = "permission", slow = mapOf("keys" to listOf(HELD + 0.1))).result(allow).why) }
            // hc could not wait: nothing is looked at, nothing pressed.
            add {
                val gone = terminal(shown, kind = "permission").apply { recordingHc(mapOf("connect" to """{"id":1,"error":{"code":-32000,"message":"t5 has finished","data":{"kind":"finished"}}}""")) }
                assertEquals("gone" to nothing, gone.result(allow).why to gone.typed)
            }
        }
    }

    @Test
    fun `a screen that cannot be read answers nothing, and says why`() {
        if (!FakeHome.available) return
        val shown = Dialogs.screen("2.1.355-120", "permission-bash")
        val id = dialog(shown)
        for (command in listOf(allow, deny, ActionCommands.choose("t5", 4, "permission", id, "1", null), ActionCommands.answer("t5", 4, "permission", id, "esc"), ActionCommands.answerText("t5", 4, "permission", id, "3", "no"), ActionCommands.menuKey("t5", id, "esc"), ActionCommands.send("t5", "안녕"))) {
            val home = terminal(shown, kind = "permission").apply { recordingHc(mapOf("read" to """{"error":{"kind":"unavailable"}}"""), mapOf("read" to 1)) }
            assertEquals("unavailable" to nothing, home.result(command).why to home.typed)
        }
        val unread = terminal(shown).apply { recordingHc(mapOf("read" to """{"error":{"kind":"unavailable"}}"""), mapOf("read" to 1)) }
            .result(ActionCommands.read("t5"))
        assertEquals("unavailable" to null, unread.why to unread.text) // no text, not the word null
        assertEquals(null, unread.screen)
    }

    @Test
    fun `the helper reads menus, dialogs and rows as the app does, on every kept screen`() {
        if (!FakeHome.available) return
        val source = listOf("hc/common", "system/system", "hc/session", "hc/claude_home", "hc/claude_screen", "hc/claude_box").joinToString("\n") { javaClass.getResource("/com/yorahm/core/$it.py")!!.readText() }
        val old = listOf("single", "multi-q1", "multi-q2", "multi-review", "multiselect", "long-question", "effort-picker", "model-picker", "model-switch-confirm")
            .map { it to javaClass.getResource("/hc/screens/$it.txt")!!.readText() }
        val screens = old + Dialogs.all() + ("quoted" to Dialogs.quoted)
        val home = FakeHome()
        val helper = home.file("helper.py", source)
        val list = home.file("screens.json", kotlinx.serialization.json.JsonArray(screens.map { kotlinx.serialization.json.JsonPrimitive(it.second) }).toString())
        val script = home.file("compare.py", """
            import json, sys
            h = {"__name__": "helper"}
            exec(open(sys.argv[1]).read(), h)
            print(json.dumps(h["MENU_FOOTER"].pattern))
            for s in json.load(open(sys.argv[2])):
                rule, lines = h["dialog_part"](s)
                print(json.dumps([h["menu_open"](s), rule, lines, h["dialog_rows"](lines)]))
        """.trimIndent())
        val read = home.run("python3 $script $helper $list").map { kotlinx.serialization.json.Json.parseToJsonElement(it) }
        assertEquals(kotlinx.serialization.json.JsonPrimitive(QuestionScreen.MENU_FOOTER), read.first(), "one pattern on both sides")
        assertEquals(screens.size, read.size - 1)
        for ((screen, line) in screens.zip(read.drop(1))) {
            val (name, text) = screen
            val part = DialogPart.of(text)
            val app = kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive(QuestionScreen.menuOnScreen(text)))
                add(kotlinx.serialization.json.JsonPrimitive(part.rule?.toString().orEmpty()))
                add(kotlinx.serialization.json.JsonArray(part.lines.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                add(kotlinx.serialization.json.JsonArray(DialogRows.lowest(part.lines).map { r ->
                    kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("${r.number}"), kotlinx.serialization.json.JsonPrimitive(r.label), kotlinx.serialization.json.JsonPrimitive(r.cursor), kotlinx.serialization.json.JsonPrimitive(r.line)))
                }))
            }
            assertEquals(app, line, name)
        }
    }

    @Test
    fun `send to Claude - waits for quiet, pastes into empty box, verifies, then presses Enter`() {
        if (!FakeHome.available) return
        for (state in listOf("idle", "done", "working")) {
            val home = terminal(Dialogs.screen("2.1.355-120", "idle"), state = state)
            assertTrue(home.result(ActionCommands.send("t5", "안녕")).ok, state)
            assertEquals(listOf("> 안녕"), home.typed, state)
            assertEquals(1, home.waits, state)
        }
        // The answer is finished and a command runs on: background work still accepts a message.
        val home = terminal(Dialogs.screen("2.1.355-120", "idle"), state = "working")
        home.recordingHc(mapOf("get" to """{"address":"t5","state":"live","turn":4,"foreground":{"name":"claude","pid":1},"status":{"app":"claude-code","state":"working","msg":"1 shell still running"}}"""))
        assertTrue(home.result(ActionCommands.send("t5", "안녕")).ok)
        assertEquals(listOf("> 안녕"), home.typed)
        // A picker opens while waiting for quiet: refused with menu and its screen, nothing typed.
        val picker = terminal(Dialogs.screen("2.1.355-120", "effort"), state = "idle")
        val refused = picker.result(ActionCommands.send("t5", "안녕"))
        assertEquals("menu" to nothing, refused.why to picker.typed)
        assertTrue("Effort" in refused.screen!!.text)
        // hc gives a reason of its own when paste is refused.
        val gone = terminal(Dialogs.screen("2.1.355-120", "idle"), state = "idle").apply {
            recordingHc(mapOf("paste" to """{"error":{"kind":"finished"}}"""), mapOf("paste" to 1))
        }
        assertEquals("gone" to nothing, gone.result(ActionCommands.send("t5", "안녕")).why to gone.typed)
    }

    @Test
    fun `send - not into shell mode, the list of agents or the transcript`() {
        if (!FakeHome.available) return
        for ((name, why) in listOf("shell-mode" to "input", "agents-list" to "menu", "transcript" to "menu")) for ((s, t) in Dialogs.each(name)) {
            for (command in listOf(ActionCommands.send("t5", "touch it"), ActionCommands.command("t5", "/compact"), ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글"))) {
                val home = terminal(t, state = "idle")
                assertEquals(listOf(why, nothing, ""), listOf(home.result(command).why, home.typed, home.attached), s)
            }
        }
    }

    @Test
    fun `send - a suggested prompt that reads like a menu's hints is no menu`() {
        if (!FakeHome.available) return
        for ((s, t) in Dialogs.each("suggestion")) for (words in listOf("make esc to close work in the dialog", "Press Esc to close and Enter to submit it")) {
            val dim = "\u001b[2m$words\u001b[22m"
            val home = terminal(t.replace("make esc to close work in the dialog", dim).also { check(dim in it) }, state = "idle")
            assertTrue(home.result(ActionCommands.send("t5", "안녕")).ok, "$s $words")
            assertEquals(listOf("> 안녕"), home.typed, s)
        }
    }

    @Test
    fun `send - a menu's rule quoted in the talk is no menu`() {
        if (!FakeHome.available) return
        val home = terminal(Dialogs.quoted, state = "idle")
        assertTrue(home.result(ActionCommands.send("t5", "안녕")).ok)
        assertEquals(listOf("> 안녕"), home.typed)
    }

    @Test
    fun `send - hints that a narrow terminal wraps are read as one line, and Claude is known by its status too`() {
        if (!FakeHome.available) return
        val wrapped = Dialogs.screen("2.1.355-28", "permission-bash")
        assertTrue(wrapped.lines().any { it.endsWith("· esc to") }, "no line has the hint whole")
        val home = terminal(wrapped, state = "idle")
        assertEquals("menu", home.result(ActionCommands.send("t5", "안녕")).why)
        // Started through a wrapper, the program in front has another name.
        val wrapper = terminal(Dialogs.screen("2.1.355-120", "help"), state = "idle", agent = "node", app = "claude-code")
        assertEquals("menu" to nothing, wrapper.result(ActionCommands.send("t5", "안녕")).why to wrapper.typed)
    }

    @Test
    fun `send - stays out of the menus of every version, also one hc hears nothing of (D118 D252)`() {
        if (!FakeHome.available) return
        for (name in listOf("help", "config", "model", "effort")) for ((s, t) in Dialogs.each(name)) {
            val home = terminal(t, state = "idle")
            assertEquals("menu" to nothing, home.result(ActionCommands.send("t5", "안녕")).why to home.typed, s)
            val bare = terminal(t, state = "idle")
            assertEquals("menu" to nothing, bare.result(ActionCommands.command("t5", "/compact")).why to bare.typed, s)
        }
        for (name in listOf("idle", "working")) for ((s, t) in Dialogs.each(name)) {
            val home = terminal(t, state = "working")
            assertTrue(home.result(ActionCommands.send("t5", "안녕")).ok, s)
            assertEquals(listOf("> 안녕"), home.typed, s)
        }
        for ((s, t) in Dialogs.each("working-draft")) {
            val home = terminal(t, state = "working")
            assertEquals("draft" to nothing, home.result(ActionCommands.send("t5", "안녕")).why to home.typed, s)
        }
    }

    private val self = ProcessHandle.current().pid()
    private fun FakeHome.says(status: String?, start: String = FakeHome.startTime(self)) =
        apply { file(".claude/sessions/$self.json", """{"pid":$self,"procStart":"$start"${status?.let { ""","status":"$it"""" }.orEmpty()}}""") }

    @Test
    fun `send - not while Claude's own status file says it waits, whatever the screen looks like (D252)`() {
        if (!FakeHome.available) return
        val plain = Dialogs.screen("2.1.355-120", "idle")
        for (command in listOf(ActionCommands.send("t5", "안녕"), ActionCommands.command("t5", "/compact"), ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "글"))) {
            val home = terminal(plain, state = "idle", pid = self).says("waiting")
            val r = home.result(command)
            assertEquals(listOf("menu", plain.trimEnd(), nothing, ""), listOf(r.why, r.text?.trimEnd(), home.typed, home.attached))
        }
    }

    @Test
    fun `send - a missing file, another process's or an unknown value changes nothing (D252)`() {
        if (!FakeHome.available) return
        val plain = Dialogs.screen("2.1.355-120", "idle")
        val homes = listOf("idle", "busy", "shell", "dreaming", null).map { terminal(plain, state = "idle", pid = self).says(it) } +
            terminal(plain, state = "idle", pid = self) + terminal(plain, state = "idle", pid = self).says("waiting", start = "1") +
            terminal(plain, state = "idle", pid = self).apply { file(".claude/sessions/$self.json", "[\"waiting\"]") }
        for ((i, home) in homes.withIndex()) {
            assertTrue(home.result(ActionCommands.send("t5", "안녕")).ok, "home $i")
            assertEquals(listOf("> 안녕"), home.typed, "home $i")
        }
        // A blocked session is hc's to refuse, with its own reason.
        val asking = terminal(plain, pid = self, kind = "permission").says("waiting")
        asking.recordingHc(mapOf("send" to """{"error":{"kind":"blocked"}}"""), mapOf("send" to 1))
        assertEquals("blocked", asking.result(ActionCommands.send("t5", "안녕")).why)
    }

    @Test
    fun `send - Codex and Antigravity keep their own checks, and any other program the old one (D252)`() {
        if (!FakeHome.available) return
        fun sent(screen: String, agent: String) = terminal(screen, state = "idle", agent = agent, pid = self).says("waiting").let { it.result(ActionCommands.send("t5", "안녕")).why to it.typed }
        val gone = null to listOf("> 안녕")
        val kept = "menu" to nothing
        val small = "  1. One\n  2. Two\n  press enter to confirm or esc to go back"
        val agyBox = "$rule\n>\n$rule\n  1. One\n  press enter to confirm or esc to go back"
        // Codex takes a message only in its input box; Antigravity checks its own box and menu hints too.
        assertEquals(listOf(kept, "changed" to nothing, gone, kept), listOf("codex", "agy", "bash", "claude").map { sent(small, it) })
        assertEquals(gone, sent(agyBox, "agy"))
        assertEquals(listOf(kept, kept, gone), listOf("codex", "agy", "bash").map { sent("  Select Model and Effort\n  enter select · esc back", it) })
        assertEquals(listOf(kept, kept, gone), listOf("codex", "agy", "bash").map { sent("  Trust this folder?\n  esc Go Back", it) })
        assertEquals(listOf(kept, kept, kept, kept), listOf("codex", "agy", "bash", "claude").map { sent("  Enter to select · Esc to cancel", it) })
    }

    @Test
    fun `cancel - the phone's own words go out of Claude's input box again, never words of someone at the desk (D23)`() {
        if (!FakeHome.available) return
        val long = "the one with the blue border, because red on grey is hard to read for some of us"
        fun esc(shown: String, typed: List<String>) = ActionCommands.answer("t5", 4, "question", dialog(shown), "esc", typed)
        /** The dialog stands there for one more look after the key, then what [after] says. */
        fun cancelled(set: String, name: String, command: (String) -> String, after: String = Dialogs.screen(set, "$name-cancelled")) =
            Dialogs.screen(set, name).let { shown -> terminal(shown, kind = "question", afterKeys = listOf(after)).also { assertTrue(it.result(command(shown)).ok, "$set $name") } }
        sideBySide {
            // One press for each row, and one for each emptied one that is left.
            for ((set, presses) in listOf("2.1.352-120" to 2, "2.1.355-120" to 2, "2.1.355-45" to 3)) add {
                val home = cancelled(set, "typed-1", { esc(it, listOf(long)) })
                assertEquals(listOf("esc", List(presses) { "ctrl+u" }.joinToString(" ")), home.typed, set)
                assertEquals(2, home.waits, "$set: nobody types there when the box is emptied either")
            }
            // Read between two drawings, with the dialog gone and the box not back.
            add {
                val (shown, after) = listOf("typed-1", "typed-1-cancelled").map { Dialogs.screen("2.1.355-120", it) }
                val home = terminal(shown, kind = "question", later = listOf(shown, "● Let me check that first.", after))
                assertTrue(home.result(esc(shown, listOf(long))).ok)
                assertEquals(listOf("esc", "ctrl+u ctrl+u"), home.typed)
            }
            for (set in listOf("2.1.352-120", "2.1.355-120", "2.1.355-45")) {
                // The last page of several questions has a Cancel of its own. The words as they were typed, line breaks and all.
                val words = listOf(" teal\n", "!three,\nnot two")
                add { assertEquals(listOf("2", "ctrl+u ctrl+u ctrl+u ctrl+u"), cancelled(set, "typed-2", { ActionCommands.choose("t5", 4, "question", dialog(it), "2", null, words) }).typed, set) }
                add { assertEquals(listOf("esc", "ctrl+u ctrl+u ctrl+u ctrl+u"), cancelled(set, "typed-2", { esc(it, words) }).typed, set) }
                // Words of someone at the desk stand there too, or alone; or the same words, once more than the phone typed them.
                add { assertEquals(listOf("esc"), cancelled(set, "typed-desk", { esc(it, listOf("teal")) }).typed, set) }
                add { assertEquals(listOf("esc"), cancelled(set, "typed-1", { esc(it, listOf("green")) }).typed, set) }
                val twice = Dialogs.screen(set, "typed-desk-cancelled").replace("words of the desk", "teal")
                add { assertEquals(listOf("esc"), cancelled(set, "typed-desk", { esc(it, listOf("teal")) }, twice).typed, set) }
                add { assertEquals(listOf("esc", "ctrl+u ctrl+u ctrl+u ctrl+u"), cancelled(set, "typed-desk", { esc(it, listOf("teal", "teal")) }, twice).typed, set) }
                // Nothing typed from the phone: the box is not looked at, let alone emptied.
                add {
                    val home = cancelled(set, "typed-1", { esc(it, emptyList()) })
                    assertEquals(listOf("esc"), home.typed, set)
                    assertEquals(listOf("connect", "read", "get", "read", "get", "keys", "read"), home.argvs.map { it[0] }, set)
                }
                // A key that only moves the cursor cancels nothing.
                add {
                    val home = cancelled(set, "typed-1", { ActionCommands.answer("t5", 4, "question", dialog(it), "down", listOf(long)) })
                    assertEquals(listOf("connect", "read", "get", "read", "get", "keys", "read"), home.argvs.map { it[0] }, set)
                }
                // Answered, not cancelled: the next page is up, or Claude goes to work with an empty box.
                add { assertEquals(listOf("1"), cancelled(set, "typed-1", { ActionCommands.choose("t5", 4, "question", dialog(it), "1", "3", listOf(long)) }, Dialogs.screen(set, "typed-2")).typed, set) }
            }
            // Its last page has no hints: seen at once all the same.
            add {
                val home = cancelled("2.1.337-120", "typed-1", { ActionCommands.choose("t5", 4, "question", dialog(it), "1", "3", listOf(long)) }, Dialogs.screen("2.1.337-120", "typed-2"))
                assertEquals(listOf("1") to 4, home.typed to home.argvs.count { it[0] == "read" })
            }
            // 2.1.337 puts nothing back.
            for (name in listOf("typed-1", "typed-2", "typed-desk")) add { assertEquals(listOf("esc"), cancelled("2.1.337-120", name, { esc(it, listOf(long, "teal", "!three, not two")) }).typed, name) }
            add { assertEquals(listOf("1"), cancelled("2.1.355-120", "typed-2", { ActionCommands.choose("t5", 4, "question", dialog(it), "1", null, listOf("teal")) }, Dialogs.screen("2.1.355-120", "idle")).typed) }
        }
    }

    @Test
    fun `a changed approval is read again just before the key`() {
        if (!FakeHome.available) return
        val plain = "$rule\n Allow this command?\n ❯ 1. Yes\n   2. No"
        val other = plain.replace("1. Yes", "1. Yes, and don't ask again")
        val asked = "approve Bash: ls"
        val record = blocked(4, "permission").replace("\"kind\":", "\"msg\":\"$asked\",\"kind\":")
        home.recordingHc(mapOf("read" to screenJson(plain), "get" to record), later = mapOf("read" to listOf(screenJson(other))))
        assertFalse(run(ActionCommands.permit("t5", 4, asked, allow = true)).ok)
        assertTrue(home.hcCalls.none { it.startsWith(call("keys").dropLast(1)) }, home.hcCalls.toString())
    }

    @Test
    fun `stop never presses Escape into a menu that has the keys`() {
        if (!FakeHome.available) return
        val get = agent("claude").replace("idle", "working")
        val menu = "▔".repeat(40) + "\n  /model\n  Enter to select · Esc to cancel"
        home.recordingHc(mapOf("read" to screenJson(menu), "get" to get, "interrupt" to """{"outcome":"stopped"}"""))
        assertEquals("changed", run(ActionCommands.stop("t5", 3)).why)
        assertTrue(home.hcCalls.none { it.startsWith(call("keys").dropLast(1)) || it.startsWith(call("interrupt").dropLast(1)) })
    }

    @Test
    fun `stop - Escape then empty the refilled input box, only if it stopped something`() {
        if (!FakeHome.available) return
        val running = agent("claude").replace("idle", "working")
        val waiting = agent("claude")
        val empty = screenJson("$rule\n❯\n$rule")
        val returned = screenJson("$rule\n❯ the stopped prompt\n$rule")
        home.recordingHc(mapOf("read" to empty, "get" to running),
            afterKeys = mapOf("read" to listOf(returned), "get" to listOf(waiting)))
        assertTrue(run(ActionCommands.stop("t5", 3)).ok)
        assertEquals(listOf("esc", "ctrl+u ctrl+u ctrl+u"), home.typed)
        assertFalse(home.argvs.any { it[0] == "interrupt" })

        val idle = FakeHome().apply { recordingHc(mapOf("read" to empty, "get" to waiting)) }
        assertEquals("changed", idle.result(ActionCommands.stop("t5", 3)).why)
        assertEquals(emptyList(), idle.typed)
    }

    @Test
    fun `kill with rm - kill, wait until finished, rm`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("rm" to """{"removed":"t5"}""", "kill" to """{"address":"t5","state":"finished"}"""))
        assertTrue(run(ActionCommands.kill("t5", alsoRemove = true)).ok)
        assertEquals(listOf(call("get", "t5", "--json"), call("kill", "t5", "--json"), call("rm", "t5", "--json")), home.hcCalls)
    }

    @Test
    fun `kill with rm - as long as it lives, and hc's reason where it does not come to that`() {
        if (!FakeHome.available) return
        val (live, finished) = listOf("live", "finished").map { """{"address":"t5","state":"$it"}""" }
        home.recordingHc(mapOf("get" to live, "kill" to live), later = mapOf("get" to listOf(live, finished)))
        assertTrue(run(ActionCommands.kill("t5", alsoRemove = true)).ok)
        assertEquals(listOf(call("get", "t5", "--json"), call("kill", "t5", "--json")) + List(2) { call("get", "t5", "--json") } + call("rm", "t5", "--json"), home.hcCalls)
        val refused = FakeHome().apply { recordingHc(mapOf("kill" to """{"error":{"kind":"not_found"}}"""), mapOf("kill" to 1)) }
        assertEquals("gone" to listOf(call("get", "t5", "--json"), call("kill", "t5", "--json")), refused.result(ActionCommands.kill("t5", alsoRemove = true)).why to refused.hcCalls)
    }

    @Test
    fun `keys and rm - as they are, with hc's reason where it refuses`() {
        if (!FakeHome.available) return
        val open = "Select model\n❯ 1. First\n  2. Second\n  3. Third\ns to use this session only"
        val moved = open.replace("❯ 1.", "  1.").replace("  3.", "❯ 3.")
        val pick = ActionCommands.keys("t5", listOf("down", "down", "s"))
        val picker = FakeHome().apply { recordingHc(mapOf("read" to screenJson(open)), afterKeys = mapOf("read" to listOf(screenJson(moved)))) }
        assertTrue(picker.result(pick).ok)
        assertEquals(listOf("down down", "s"), picker.typed)
        picker.recordingHc(mapOf("keys" to """{"error":{"kind":"live"}}"""), mapOf("keys" to 1))
        assertEquals("live" to false, picker.result(pick).let { it.why to it.ok })

        val rm = ActionCommands.rm("t5")
        home.recordingHc()
        assertTrue(run(rm).ok)
        assertEquals(listOf(call("rm", "t5", "--json")), home.hcCalls)
        home.recordingHc(mapOf("rm" to """{"error":{"kind":"live"}}"""), mapOf("rm" to 1))
        assertEquals("live" to false, run(rm).let { it.why to it.ok })
    }

    @Test
    fun `kill without rm leaves it listed as finished`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("kill" to """{"address":"t5","state":"finished"}"""))
        assertTrue(run(ActionCommands.kill("t5", alsoRemove = false)).ok)
        assertEquals(listOf(call("get", "t5", "--json"), call("kill", "t5", "--json")), home.hcCalls)
    }

    @Test
    fun `new - a live session of that name is opened, not made again`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to """{"address":"t9","state":"live"}"""))
        val r = run(ActionCommands.create(HcSystem, "MyApp", null, "claude"))
        assertEquals(Triple(true, "exists", "t9"), Triple(r.ok, r.why, r.address))
        assertEquals(listOf(call("get", "myapp", "--json")), home.hcCalls)
    }

    @Test
    fun `new - shell in ~ project folder, kept and parentless, then the command typed into it`() {
        if (!FakeHome.available) return
        home.recordingHc(
            mapOf("run" to """{"address":"t1z","state":"live"}""", "read" to screenJson("demo$")),
            later = mapOf("get" to listOf("""{"address":"t1z","state":"live","foreground":{"name":"bash"}}""")),
        )
        val folder = File(home.dir, "project/MyApp").apply { mkdirs() }
        val command = "claude --channels plugin:telegram@claude-plugins-official"
        val r = run(ActionCommands.create(HcSystem, "MyApp", null, command))
        assertEquals(Triple(true, null, "t1z"), Triple(r.ok, r.why, r.address))
        assertTrue(call("get", "myapp", "--json") in home.hcCalls)
        assertTrue(call("run", "--bg", "--name", "myapp", "--cwd", folder.path, "--keep", "--no-parent", "--json") in home.hcCalls)
        assertEquals(command, home.argvs.first { it[0] == "paste" }[2].trim())
        assertEquals(listOf("> $command"), home.typed)
    }

    @Test
    fun `new - a Codex or Antigravity that the phone waits for is marked, and a command that hc is not sure of counts once it shows`() {
        if (!FakeHome.available) return
        fun create(command: String, ticket: String?, read: String = "demo$", send: Pair<String, Int> = "{}" to 0) = FakeHome().run {
            recordingHc(
                mapOf("run" to """{"address":"t1z"}""", "read" to screenJson(read), "paste" to send.first),
                mapOf("paste" to send.second),
                later = mapOf("get" to listOf("""{"address":"t1z","state":"live","foreground":{"name":"bash"}}""")),
            )
            result(ActionCommands.create(HcSystem, "demo", dir.path, command, ticket = ticket)).let { Triple(it.ok, it.why, it.address) } to argvs.first { it[0] == "paste" }.getOrNull(2)?.trim().orEmpty()
        }
        val ok = Triple(true, null, "t1z")
        assertEquals(ok to "printf '\\n%s\\n' 'Yorahm Codex launch $ticket'; codex --no-daemon", create("codex --no-daemon", ticket))
        assertEquals(ok to "printf '\\n%s\\n' 'Yorahm AGY launch $ticket'; agy", create("agy", ticket))
        assertEquals(listOf(ok to "claude", ok to "codex"), listOf(create("claude", ticket), create("codex", null)))
        val refused = """{"error":{"kind":"unavailable"}}""" to 1
        for ((command, what) in listOf("codex" to "Codex", "agy" to "AGY")) {
            assertEquals(ok, create(command, ticket, "Yorahm $what launch $ticket\ndemo$", refused).first, what)
            assertEquals(Triple(false, "command-unavailable", "t1z"), create(command, ticket, "Yorahm $what launch $next\ndemo$", refused).first, "$what: the session is there all the same")
        }
        assertEquals(Triple(false, "command-unavailable", "t1z"), create("claude", ticket, "Yorahm Codex launch $ticket\ndemo$", refused).first)
    }

    @Test
    fun `new - in two places, or refused by hc - says so, and which places`() {
        if (!FakeHome.available) return
        val bases = listOf("one", "two").map { File(home.dir, it).path }
        bases.forEach { File(it, "x").mkdirs() }
        home.recordingHc(mapOf("get" to """{"error":{"kind":"not_found"}}""", "run" to """{"error":{"kind":"name_taken"}}"""), mapOf("get" to 1, "run" to 1))
        assertEquals("two-folders" to bases.map { "$it/x" }, run(ActionCommands.create(HcSystem, "x", null, "claude", bases)).let { it.why to it.folders })
        assertEquals("no-folder" to listOf("/nope"), run(ActionCommands.create(HcSystem, "x", "/nope", "claude")).let { it.why to it.folders })
        assertEquals("exists" to null, run(ActionCommands.create(HcSystem, "x", null, "claude", bases.take(1))).let { it.why to it.address })
        assertFalse(home.hcCalls.any { it.startsWith("[\"send\"") })
    }

    @Test
    fun `new - no folder found, or a given folder missing - asks instead of guessing`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("get" to """{"error":{"kind":"not_found"}}"""), mapOf("get" to 1))
        assertEquals("no-folder", run(ActionCommands.create(HcSystem, "nothere-sct", null, "claude")).why)
        assertEquals("no-folder", run(ActionCommands.create(HcSystem, "x", "/nope/sct", "claude")).why)
        assertFalse(home.hcCalls.any { it.startsWith("[\"run\"") })
    }

    @Test
    fun `command - typed as keys into an empty input box (D103)`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("read" to "{\"text\":\"❯ /effort\\n  ⎿ Set effort\\n────\\n❯ \\n────\"}"))
        assertTrue(run(ActionCommands.command("t5", "/effort")).ok)
        assertEquals(listOf("/ e f f o r t enter"), home.typed)
        assertEquals(1, home.waits)

        assertFailsWith<IllegalArgumentException> { ActionCommands.command("t5", "/effort; rm -rf ~") }
    }

    @Test
    fun `command - a greyed hint in the box is typed over via solid, a draft is refused without typing (D264)`() {
        if (!FakeHome.available) return
        fun box(line: String) = "{\"text\":\"────\\n$line\\n────\\n  Haiku 5.5\"}"
        val hinted = FakeHome().apply { recordingHc(mapOf("read" to box("❯\u00a0\\u001b[2mTry \\\"fix typecheck errors\\\"\\u001b[22m"))) }
        assertTrue(ActionResult.parse(hinted.run(ActionCommands.command("t5", "/compact")).joinToString("\n")).ok)
        assertEquals(listOf("/ c o m p a c t enter"), hinted.typed)

        val drafted = FakeHome().apply { recordingHc(mapOf("read" to box("❯\u00a0hello"))) }
        assertEquals("input", ActionResult.parse(drafted.run(ActionCommands.command("t5", "/compact")).joinToString("\n")).why)
        assertEquals(nothing, drafted.typed)
    }

    @Test
    fun `a draft that is taller than the input box - it is seen, and nothing from the phone joins it`() {
        if (!FakeHome.available) return
        val compact = ActionCommands.command("t5", "/compact")
        val picture = ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")
        // The box shows 15 lines of it, and its rules say how many more there are. A picture that someone sent stands over it in the talk.
        val tall = listOf("draft-tall", "draft-tall-top", "draft-tall-both", "named-draft-tall").flatMap { Dialogs.each(it) }
            .map { (s, t) -> s to t.replaceFirst("\n\n", "\n❯ [Image #1]\n") } + ("two lines" to "❯ [Image #1]\n────\n❯ hello\n  there\n────\n  ⏸ manual mode on")
        sideBySide {
            for ((s, t) in tall) {
                val box = DrawnLine.inputBox(t.lines())!!
                /** The same with something typed or pasted behind the last line that shows. */
                fun and(more: String) = t.lines().mapIndexed { i, line -> if (i == box.last - 1) line + more else line }.joinToString("\n")
                add { terminal(t, state = "idle").run { assertEquals("input" to nothing, result(compact).why to typed, s) } }
                add { terminal(t, state = "idle", later = listOf(and("[Image #1]"))).run { assertEquals(Triple("input", nothing, emptyList<String>()), Triple(result(picture).why, typed, pastes), "$s: it is seen before anything goes in") } }
                // A tall draft is refused immediately with draft, never menu, and nothing is typed.
                val hint = t.lines().mapIndexed { i, line -> if (i == box.last - 1) "  then press esc to close it" else line }.joinToString("\n")
                add { terminal(hint, state = "idle").run { assertEquals("draft" to nothing, result(ActionCommands.send("t5", "안녕")).why to typed, s) } }
            }
            // In a terminal of a few rows the lower rule is not on the screen, neither under a draft nor under an empty box.
            fun low(name: String, rows: Int) = Dialogs.each(name).map { (s, t) -> "$s, low" to t.lines().let { it.take(it.indexOfLast { line -> DrawnLine.box(line) }).take(it.indexOfLast { line -> "─ ↑" in line || line == "❯" } + rows) }.joinToString("\n") }
            for ((s, t) in low("draft-tall", rows = 4)) {
                add { terminal(t, state = "idle").run { assertEquals("input" to nothing, result(compact).why to typed, s) } }
                add { terminal(t, state = "idle", later = listOf("$t[Image #1]")).run { assertEquals(Triple("input", nothing, emptyList<String>()), Triple(result(picture).why, typed, pastes), "$s: it is seen before anything goes in") } }
            }
            for ((s, t) in low("idle", rows = 1)) add { terminal(t, state = "idle").run { assertEquals(null to listOf("/ c o m p a c t enter"), result(compact).why to typed, s) } }
            for ((s, t) in Dialogs.each("shell-mode-tall")) for (command in listOf(ActionCommands.send("t5", "ls"), compact, picture)) add {
                terminal(t, state = "idle").run { assertEquals(Triple("input", nothing, ""), Triple(result(command).why, typed, attached), s) }
            }
        }
    }

    @Test
    fun `read - the screen text comes back`() {
        if (!FakeHome.available) return
        home.recordingHc(mapOf("read" to "{\"complete\":true,\"how\":\"screen\",\"text\":\"Color?\\n❯ 1. red\"}"))
        assertEquals("Color?\n❯ 1. red", run(ActionCommands.read("t5")).text)
        assertEquals(listOf(call("read", "t5", "--json")), home.hcCalls)
        // With the history above it, it is not a dialog to answer.
        val history = run(ActionCommands.read("t5", 50))
        assertEquals("Color?\n❯ 1. red" to null, history.text to history.screen)
        // A terminal is full of lines and foreign letters: written as escapes they would double what goes over the phone's network.
        assertTrue("❯ 1. red" in home.run(ActionCommands.read("t5")).single())
    }

    @Test
    fun `an answer comes as UTF-8, whatever letters the machine's login is set to`() {
        if (!FakeHome.available) return
        val screen = "─── 색깔? ───\n❯ 1. 빨강"
        home.hc(screenJson(screen))
        // Python goes by the login. This is what it makes of one with a byte for each letter, and of one that knows no other than English.
        for (login in listOf("iso-8859-1", "ascii")) assertEquals(screen, run("PYTHONIOENCODING=$login ${home.letIn(ActionCommands.read("t5"))}").text, login)
        // The name of a file can be no text in any of them. That costs the one letter, not the answer.
        val folder = File(home.dir, "old").apply { mkdirs() }
        home.run("touch $folder/$'notes-\\xe4.txt'")
        assertEquals(listOf("notes-?.txt"), run(ActionCommands.files(folder.path, "notes")).files)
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
        listOf("other/q", "odd/z", "/tmp/sct-scratch-demo").forEach { File(if (it.startsWith("/")) File(it) else File(home.dir, it), "").mkdirs() }
        val sessions = listOf("t1" to "$h/work/x", "t2" to "$h/project/a", "t3" to "$h/work/y", "server/t5" to "$h/project/b", "t4" to h, "t6" to "$h/other/q", "t7" to "/tmp/sct-scratch-demo")
            .joinToString(",") { (address, cwd) -> """{"address":"$address","state":"live","cwd":"$cwd"}""" } + """,{"address":"t8","state":"finished","cwd":"$h/project/b"}""" +
            """,{"address":"t9","state":"live","cwd":"$h/odd/z","records":["not as it should be"]}""" // it takes nothing from the others, and its folder is known
        home.recordingHc(mapOf("list" to """{"id":1,"result":{"terminals":[$sessions]}}"""))
        val r = run(ActionCommands.folders(HcSystem, emptyList()))
        // other machines', one that has ended, ~ and scratch folders under /tmp left out
        assertEquals(listOf("$h/odd/z", "$h/other/q", "$h/project/a", "$h/work/x", "$h/work/y"), r.folders)
        // ~/work holds two sessions' folders: a base; ~/other and ~/project hold one each: not guessed
        assertEquals(listOf("x", "y"), r.bases["$h/work"])
        assertEquals(null, r.bases.keys.firstOrNull { it == "$h/other" })
        assertEquals(h, r.home)
        val given = run(ActionCommands.folders(HcSystem, listOf("$h/work", "$h/nowhere")))
        assertEquals(mapOf("$h/work" to listOf("x", "y"), "$h/nowhere" to null), given.bases)
    }

    @Test
    fun `new - a name is looked for under the given base folders (D126)`() {
        if (!FakeHome.available) return
        val h = home.dir.path
        File(home.dir, "work/x").mkdirs()
        home.recordingHc(mapOf("get" to """{"error":{"kind":"not_found"}}""", "run" to """{"address":"t1z","state":"live"}"""), mapOf("get" to 1))
        assertEquals("$h/work/x", run(ActionCommands.create(HcSystem, "x", null, "claude", listOf("$h/work"))).let { home.hcCalls.first { c -> c.startsWith("[\"run\"") } }.substringAfter("\"--cwd\",\"").substringBefore("\""))
        assertFailsWith<IllegalArgumentException> { ActionCommands.folders(HcSystem, listOf("relative/path")) }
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
    fun `files - in a repository what git knows, new files too, and nothing it was told to ignore (D24)`() {
        if (!FakeHome.available) return
        val root = File(home.dir, "repo").apply { mkdirs() }
        listOf("main.kt", "deep/.config/main.yml", "made/main.o").forEach { File(root, it).apply { parentFile.mkdirs(); writeText("x") } }
        File(root, ".gitignore").writeText("made/\n")
        if (home.start("git init -q $root").waitFor() != 0) return // no git on this machine: the folder is walked, as above
        assertEquals(listOf("main.kt", "deep/.config/main.yml"), run(ActionCommands.files(root.path, "main")).files)
        assertEquals("no-folder", run(ActionCommands.files("/nope", "main")).why)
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
    fun `an action that the helper does not know is told by a word of its own, and nothing is done`() {
        if (!FakeHome.available) return
        home.recordingHc()
        assertEquals("usage", run(ActionCommands.rm("t5").removeSuffix(" rm t5") + " remove t5").why)
        assertEquals(nothing, home.hcCalls)
    }

    @Test
    fun `only checked names and keys reach the command line`() {
        assertFailsWith<IllegalArgumentException> { ActionCommands.keys("t5", listOf("ctrl+c")) }
        assertFailsWith<IllegalArgumentException> { ActionCommands.keys("t5", listOf("enter; rm")) }
        assertFailsWith<IllegalArgumentException> { ActionCommands.send("server/t5", "x") }
        val id = "0123456789abcdef.0123456789abcdef"
        assertFailsWith<IllegalArgumentException> { ActionCommands.answer("t5", 1, "x y", id, "esc") }
        assertFailsWith<IllegalArgumentException> { ActionCommands.answer("t5", 1, "permission", id, "1") } // a number is a choice
        for (key in listOf("2", "10", "esc")) assertFailsWith<IllegalArgumentException> { ActionCommands.choose("t5", 1, "question", id, key, words = "2") }
        for (odd in listOf("", "x", "\$(id)", "0123456789abcdef")) {
            assertFailsWith<IllegalArgumentException> { ActionCommands.choose("t5", 1, "question", odd, "1", null) }
            assertFailsWith<IllegalArgumentException> { ActionCommands.answer("t5", 1, "question", odd, "esc") }
            assertFailsWith<IllegalArgumentException> { ActionCommands.answerText("t5", 1, "question", odd, "3", "green") }
        }
        assertFailsWith<IllegalArgumentException> { ActionCommands.answerText("t5", 1, "question", id, "3; id", "green") }
        assertFailsWith<IllegalArgumentException> { ActionCommands.create(HcSystem, "../etc", null, "claude") }
        assertTrue(ActionCommands.PAD.none { it.startsWith("ctrl") })
    }

    private companion object {
        /** hc's line about the request the phone shows. */
        const val ASKED = "approve Bash: touch probe-file.txt"

        /** Seconds a call to hc takes when someone has just typed at the terminal (it waits for 3 s without a key). */
        const val HELD = 2.8
    }
}
