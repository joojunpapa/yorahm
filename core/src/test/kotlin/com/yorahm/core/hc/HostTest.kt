package com.yorahm.core.hc

import com.yorahm.core.system.TestSystems
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.TranscriptCommands
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Base64
import java.util.zip.InflaterInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Only hc's adapter (system/hc*.py) knows hc. There are more session systems, so nothing else may reach past them: whatever is looked at, typed, started
 * or ended is asked of the adapter, by what every system has to do ([com.yorahm.core.system.ContractTest]).
 */
class HostTest {
    private fun text(command: String) = InflaterInputStream(Base64.getDecoder().decode(command.split(' ').first { it.length > 1000 }).inputStream()).readBytes().decodeToString()
    private val folder = File(javaClass.getResource("press.py")!!.toURI()).parentFile.parentFile
    /** Every helper by its path, without its comments. */
    private val helpers = folder.walk().filter { it.extension == "py" }.associate { file -> file.relativeTo(folder).path to file.readLines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n") }
    private val knowing = helpers.keys.filter { it.startsWith("system/hc") }
    // Yorahm's own system knows its adapter, and asks it for more than any other has.
    private fun asked(of: String) = helpers.filterKeys { it !in knowing && !it.startsWith("system/own/") && !it.startsWith("system/yorahm") }.values.flatMap { text -> Regex("""\b$of\.([a-z]\w*)\b""").findAll(text).map { it.groupValues[1] } }.toSet()

    @Test
    fun `hc's path stands in its adapter alone, and no helper names its class`() {
        assertEquals(knowing.toSet(), helpers.filterValues { ".local/bin/hc" in it || Regex("""\b(HC|Hc)\b""") in it }.keys)
    }

    @Test
    fun `what the helpers ask of the session system is what every system has, all of it and no more`() {
        assertEquals(setOf("here", "list", "get", "read", "quiet", "keys", "paste", "named", "start", "kill", "remove", "label"), asked("system") - setOf("py", "name", "can", "stopped", "key_target"))  // stopped: only of one that has it (stream.py)
    }

    @Test
    fun `another adapter in the place of hc's - every helper goes by it, and none asks hc`() {
        if (!FakeHome.available) return
        val asked = mutableSetOf<String>()
        val actions = ActionCommands(TestSystems.all)
        val codexTalks = CodexTranscript(TestSystems.all)
        /** What comes of [command] when the other system says [get] of the terminal, [screen] is on it, and [more] to the rest. */
        fun FakeHome.ask(command: String, get: String = "{}", screen: String = "", vararg more: Pair<String, String>): String {
            program("hc", "#!/bin/sh\ntouch ~/hc-was-asked\n")
            for ((name, reply) in listOf("get" to get, "read" to "{\"text\":${JsonPrimitive(screen)}}") + more) file("$name.json", reply)
            assertFalse(Regex("""\bHc\b|\.local/bin/hc""") in text(command))
            return run(command).single().also {
                asked += File(dir, "asked.txt").readLines()
                assertFalse(File(dir, "hc-was-asked").exists(), it)
            }
        }
        fun done(command: String, get: String = "{}", screen: String = "", vararg more: Pair<String, String>) = FakeHome().ask(command, get, screen, *more).let { assertTrue(ActionResult.parse(it).ok, it) }
        fun front(agent: String, app: String) = """{"state":"live","foreground":{"name":"$agent","pid":1},"status":{"app":"$app","state":"idle"}}"""
        val rule = "─".repeat(40)

        done(actions.folders(TestSystems.noted, emptyList()))
        done(actions.read("n.t5"), screen = "demo$")
        done(actions.look("n.t5"), front("codex", "codex"), AgentScreens.codex("idle"))
        done(actions.stop("n.t5", 2), front("claude", "claude-code").replace("idle", "working"), "$rule\n❯\n$rule")
        done(actions.kill("n.t5", alsoRemove = true))
        done(actions.create(TestSystems.noted, "demo", "/", "claude"), get = """{"state":"live","foreground":{"name":"bash"}}""", screen = "demo$", more = arrayOf("start" to """{"address":"t9"}"""))
        done(actions.send("n.t5", "hello"), front("claude", "claude-code"), "$rule\n❯\n$rule")
        done(actions.menuKey("n.t5", null, "down"), front("claude", "claude-code"), Dialogs.screen("2.1.355-120", "help"))
        done(actions.sendFiles("n.t5", listOf("/h/a.jpg"), "look"), front("agy", "antigravity").replace("idle", "working"), "$rule\n>\n$rule\n? for shortcuts")
        val home = FakeHome()
        val id = "01234567-89ab-7cde-8f01-23456789abcd"
        home.file(".codex/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$id.jsonl", """{"type":"session_meta","payload":{"id":"$id","source":"cli"}}""" + "\n")
        home.holding(emptyList()) { pid ->
            val codex = """{"state":"live","foreground":{"name":"codex","pid":$pid},"status":{"state":"idle"},"labels":{"sct.codex-thread":"$pid-${FakeHome.startTime(pid)}:$id"}}"""
            assertEquals("""{"ok":true}""", home.ask(codexTalks.link("n.t5"), codex, "  >_ Session status     v0.179.0\n\n  Session:   $id\n\n  ←/→ tabs · esc close"))
            assertEquals("ready" to id, CodexTranscript.parse(home.ask(codexTalks.page("n.t5", null, -1), codex))!!.let { it.state to it.id })
            assertEquals("empty", AgyTranscript.parse(home.ask(AgyTranscript(TestSystems.all).page("n.t5", null, -1), codex))!!.state)
            home.session(pid, id)
            assertTrue(id in home.ask(TranscriptCommands(TestSystems.all).resolve("n.t5"), front("claude", "claude-code").replace("\"pid\":1", "\"pid\":$pid")))
        }
        assertEquals(setOf("list", "get", "read", "quiet", "keys", "paste", "named", "start", "kill", "rm", "label"), asked, "all that is asked for was asked")
    }

    /**
     * Python looks for its own modules in the folder in which it is started before it looks where they are, and over SSH that is the home
     * folder. So a file of the person's there, an exercise called json.py for one, stopped every call; and one that an agent had put there ran
     * at the next look of the phone, outside of whatever that agent may do.
     */
    @Test
    fun `a file in the home folder that is called like one of Python's own is not run`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        home.hc("""{"text":"hello"}""")
        for (name in listOf("base64", "zlib", "json", "os", "subprocess", "socket", "usercustomize")) home.file("$name.py", "open('${home.dir}/$name.ran', 'w')\nraise SystemExit('the person\\'s own')\n")
        val said = home.run("cd ${home.dir} && ${ActionCommands.read("t5")}").single()
        assertTrue("hello" in said, said)
        assertEquals(emptyList(), home.dir.listFiles().orEmpty().map { it.name }.filter { it.endsWith(".ran") })
    }
}
