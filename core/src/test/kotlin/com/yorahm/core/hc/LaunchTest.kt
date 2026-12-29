package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Step 9 (D264): starting a session through the adapter's start/paste/keys, waiting until the shell is at its prompt.
 * Uses fakehc.py (real PTYs and real bash in an isolated FakeHome) — never touches the user's real hc or home.
 */
class LaunchTest {
    private val fakehc = File(javaClass.getResource("/contract/fakehc.py")!!.toURI()).path

    private fun withFakeHc(bashrc: String = "", block: (FakeHome, File) -> Unit) {
        if (!FakeHome.available) return
        val home = FakeHome()
        home.program("hc", "#!/bin/sh\nexec python3 -SEB $fakehc \"\$@\"\n")
        home.file(".bashrc", bashrc)
        home.file(".bash_profile", "[ -f ~/.bashrc ] && . ~/.bashrc\n")
        val work = File(home.dir, "work").apply { mkdirs() }
        try {
            block(home, work)
        } finally {
            File(home.dir, ".local/state/herdr-core/default.sock").delete()
        }
    }

    private fun parseJson(lines: List<String>): JsonObject =
        lines.map { it.trim() }.last { it.startsWith("{") }.let { Json.parseToJsonElement(it) as JsonObject }

    @Test
    fun `start files - waits for echo and sleep, never types into read -p (D264)`() {
        if (!FakeHome.available) return

        // 1. Start file prints text: waits for prompt, types command, runs in target folder.
        withFakeHc("echo 'Welcome banner'\n") { home, work ->
            val out = File(work, "echo.out")
            val raw = parseJson(home.run(ActionCommands.create(HcSystem, "banner", work.path, "pwd > ${out.path}")))
            assertEquals(true, (raw["ok"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
            assertEquals(true, (raw["typed"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
            assertNotNull((raw["address"] as? JsonPrimitive)?.content)
            val deadline = System.currentTimeMillis() + 5_000
            while (!out.exists() && System.currentTimeMillis() < deadline) Thread.sleep(25)
            assertEquals(work.canonicalPath, out.readText().trim())
        }

        // 2. Start file sleeps briefly: waits until shell returns to prompt, then runs command.
        withFakeHc("sleep 0.6\n") { home, work ->
            val out = File(work, "sleep.out")
            val raw = parseJson(home.run(ActionCommands.create(HcSystem, "sleeper", work.path, "echo ran > ${out.path}")))
            assertEquals(true, (raw["ok"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
            assertEquals(true, (raw["typed"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
            val deadline = System.currentTimeMillis() + 5_000
            while (!out.exists() && System.currentTimeMillis() < deadline) Thread.sleep(25)
            assertEquals("ran", out.readText().trim())
        }

        // One with line editing reads letter by letter, as a prompt does: how it ends tells it from one.
        withFakeHc("read -e -p 'Token? ' ans; printf '%s' \"\$ans\" > ~/edited\n") { home, work ->
            val raw = parseJson(home.run(ActionCommands.create(HcSystem, "editor", work.path, "echo bad > ran")))
            assertEquals(listOf(false, false), listOf("ok", "typed").map { (raw[it] as? JsonPrimitive)?.booleanOrNull }, raw.toString())
            val shown = parseJson(home.run(ActionCommands.read((raw["address"] as JsonPrimitive).content)))["text"].toString()
            assertTrue("Token?" in shown && "echo bad" !in shown, shown)
        }

        // 3. Start file asks a question (read -p): never types the command into the prompt.
        val answerFile = "answer.txt"
        withFakeHc("read -p 'Token? ' ans; printf '%s' \"\$ans\" > ~/$answerFile\n") { home, work ->
            val ranFile = File(work, "ran.txt")
            // Shorten run limit in test via a 3 s wait so the test stays fast.
            val cmd = ActionCommands.create(HcSystem, "asker", work.path, "echo bad > ${ranFile.path}")
            val raw = parseJson(home.run(cmd))
            assertEquals(false, (raw["ok"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
            assertEquals(false, (raw["typed"] as? JsonPrimitive)?.booleanOrNull, raw.toString())
            assertNotNull((raw["address"] as? JsonPrimitive)?.content, "session still exists and returns its address")
            assertFalse(File(home.dir, answerFile).exists(), "command must not answer read -p")
            assertFalse(ranFile.exists(), "command must not run")
        }
    }

    @Test
    fun `a prompt that ends in a sign of its own is one too, and the command is in the shell's history as if typed there`() {
        // No sign of the usual ones behind it. bash leaves a line that begins with a blank out of its history, where that is set so, as Ubuntu does.
        withFakeHc("PS1='~/demo ⟩ '\nHISTCONTROL=ignoreboth\n") { home, work ->
            val out = File(work, "own.out")
            val raw = parseJson(home.run(ActionCommands.create(HcSystem, "prompt", work.path, "echo ran > ${out.path}; history | tail -n 1 >> ${out.path}")))
            assertEquals(listOf(true, true), listOf("ok", "typed").map { (raw[it] as? JsonPrimitive)?.booleanOrNull }, raw.toString())
            val deadline = System.currentTimeMillis() + 5_000
            while (!(out.exists() && out.readLines().size > 1) && System.currentTimeMillis() < deadline) Thread.sleep(25)
            assertTrue(out.readLines().let { it.size == 2 && "echo ran" in it[1] }, out.readText())
        }
    }

    @Test
    fun `two concurrent launches of the same name create one session and reuse it (case 22)`() {
        withFakeHc("") { home, work ->
            val pool = Executors.newFixedThreadPool(2)
            try {
                val cmd = ActionCommands.create(HcSystem, "same", work.path, "echo hi")
                val f1 = pool.submit(Callable { parseJson(home.run(cmd)) })
                Thread.sleep(15)
                val f2 = pool.submit(Callable { parseJson(home.run(cmd)) })
                val results = listOf(f1.get(), f2.get())
                assertTrue(results.all { (it["ok"] as? JsonPrimitive)?.booleanOrNull == true }, results.toString())
                val addresses = results.mapNotNull { (it["address"] as? JsonPrimitive)?.content }.toSet()
                assertEquals(1, addresses.size, "only one session created: $results")
                val whys = results.map { (it["why"] as? JsonPrimitive)?.content }.toSet()
                assertEquals(setOf(null, "exists"), whys, results.toString())
            } finally {
                pool.shutdownNow()
            }
        }
    }

    /** [run] at a stand-in for hc whose session shows [screens] one after another, the last one from then on. What was asked of it, and what came of it. */
    private fun typed(vararg screens: String, front: String = "bash", more: String = "", last: String? = null): Pair<String, String> {
        val home = FakeHome()
        val src = listOf("hc/common", "hc/programs", "system/system", "hc/shell_run").joinToString("\n") { javaClass.getResource("/com/yorahm/core/$it.py")!!.readText() }
        val script = home.file("t.py", src + "\n" + """
import json, sys
SCREENS, DONE = json.loads(sys.argv[1]), []
class Stand(System):
    def read(self, id, lines=0): return {"text": SCREENS.pop(0) if len(SCREENS) > 1 else SCREENS[0]}, True
    def get(self, id): return {"state": "live", "foreground": {"name": sys.argv[2]}}, True
    def paste(self, id, text, mark=None, still=None):
        if still and not still(): return no("changed")
        DONE.append("paste"); return {}, True
    def keys(self, id, names, mark=None, still=None):
        if still and not still(): return no("changed")
        DONE.extend(names); return {}, True
system, agent_of = Stand(), lambda now: None
print(json.dumps(["%s" % run("t1", "claude", limit=5$more)[0], DONE]))
        """.trimIndent())
        val shell = screens.toList().let { if (last == null) it else it + last }
        val out = Json.parseToJsonElement(ProcessBuilder("python3", "-SEB", script.path, JsonArray(shell.map(::JsonPrimitive)).toString(), front).redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim()) as JsonArray
        return (out[0] as JsonPrimitive).content to (out[1] as JsonArray).joinToString(" ") { (it as JsonPrimitive).content }
    }

    @Test
    fun `Enter goes to the line that takes the words, never for the same words over it, and a line of somebody's is not cleared`() {
        if (!FakeHome.available) return
        val prompt = "demo\$ "
        assertEquals("{'typed': True}" to "paste enter", typed(prompt, prompt, prompt, last = "demo\$ claude"))
        val over = "demo\$ claude\n" + "done\n".repeat(20)
        val (said, keys) = typed(over + prompt, over + prompt, over + prompt, last = over + "demo\$ my own words")
        assertEquals("{'typed': False, 'left': True}" to "paste", said to keys)
    }

    @Test
    fun `a shell inside of tmux, which a start file has opened, gets the command as it did - and one that asks does not`() {
        if (!FakeHome.available) return
        val bar = "\n".repeat(20) + "[0] 0:bash*"
        assertEquals("{'typed': True}" to "paste enter", typed("demo\$ claude$bar", front = "tmux: client", more = ", new=True"), "it is paste and Enter once the words are there")
        assertEquals("{'typed': False}" to "", typed("demo\$ $bar", front = "tmux: client"), "only in a session that has just been made")
        assertEquals("{'typed': False}" to "", typed("Token? ", more = ", new=True"))
    }

    @Test
    fun `start returning not_running propagates not_running (case 2)`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val work = File(home.dir, "work").apply { mkdirs() }
        home.recordingHc(
            mapOf("get" to """{"error":{"kind":"not_found"}}""", "run" to """{"error":{"kind":"not_running","message":"not running"}}"""),
            mapOf("get" to 1, "run" to 1),
        )
        val r = ActionResult.parse(home.run(ActionCommands.create(HcSystem, "demo", work.path, "claude")).joinToString("\n"))
        assertFalse(r.ok)
        assertEquals("not_running", r.why)
    }

    @Test
    fun `shell_run quotes paths and arguments for bash, zsh and fish`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val src = listOf("hc/common", "hc/programs", "system/system", "hc/shell_run")
            .joinToString("\n") { javaClass.getResource("/com/yorahm/core/$it.py")!!.readText() }
        val script = home.file("q.py", src + "\n" + """
            import json
            print(json.dumps({
                "bash": quoted("a'b\\c", "bash"),
                "zsh": quoted("a'b\\c", "zsh"),
                "fish": quoted("a'b\\c", "fish"),
                "plain": quoted("/opt/work", "fish"),
            }))
        """.trimIndent())
        val out = parseJson(home.run("python3 $script"))
        assertEquals("'a'\\''b\\c'", (out["bash"] as JsonPrimitive).content)
        assertEquals("'a'\\''b\\c'", (out["zsh"] as JsonPrimitive).content)
        assertEquals("'a\\'b\\\\c'", (out["fish"] as JsonPrimitive).content)
        assertEquals("/opt/work", (out["plain"] as JsonPrimitive).content)
    }
}
