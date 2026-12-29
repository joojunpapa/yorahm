package com.yorahm.core.system

import com.yorahm.core.hc.ActionCommands
import com.yorahm.core.hc.AppSkills
import com.yorahm.core.hc.FilesSkill
import com.yorahm.core.hc.RemotePython
import com.yorahm.core.layout.SpawnPlace
import com.yorahm.core.layout.SpawnSkill
import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Yorahm's own session system (D254) around the program of a session ([OwnProgramTest]): its adapter, held to what every system has to do
 * (own/contract.py in the test resources), the command yorahm, as persons and agents type it (own/desk.py, and own/breaks.py for what
 * people broke in it), and what the app sends for it (own/phone.py). All of it runs, on machines of their own, with real sessions; only the agents are none. Each thing looked at is a test.
 */
class OwnSystemTest {
    private val cases = File(javaClass.getResource("/own/desk.py")!!.toURI()).parentFile
    private val helpers = File(RemotePython::class.java.getResource("common.py")!!.toURI()).parentFile.parentFile

    /** They wait more than they work, so they run at the same time. */
    private val lots = listOf(
        "contract.py" to "1 3 4 5 6 34", "contract.py" to "7 36 28 label names spoken", "contract.py" to "29 quiet read 25", "contract.py" to "18 keys gone", "contract.py" to "helpers elsewhere", "contract.py" to "stream",
        "desk.py" to "list start older boxes", "desk.py" to "open", "desk.py" to "leaves parted back", "desk.py" to "end again traces", "desk.py" to "shells", "desk.py" to "stays wait", "desk.py" to "beside family", "desk.py" to "send", "desk.py" to "late",
        "breaks.py" to "between", "breaks.py" to "types folder month turn", "breaks.py" to "lost told words", "breaks.py" to "breeds walls",
        "phone.py" to "install others", "phone.py" to "remove linger again", "phone.py" to "stream", "phone.py" to "broken atonce", "phone.py" to "actions", "phone.py" to "reworked", "phone.py" to "wrapped",
    )

    /** What the app sends, by the names that own/phone.py has for it. */
    private val commands = mapOf(
        "look" to OwnCommands.look(), "install" to OwnCommands.install(), "renew" to OwnCommands.renew(listOf("y.aaaaaaaa")), "remove" to OwnCommands.remove(alsoLinger = false),
        "remove lingering" to OwnCommands.remove(alsoLinger = true), "linger on" to OwnCommands.linger(true), "linger no" to OwnCommands.linger(null),
        "limits on" to OwnCommands.limits(true), "limits off" to OwnCommands.limits(false),
        "again" to OwnCommands.again("y.aaaaaaaa"), "stream full" to OwnCommands.stream(back = false), "stream back" to OwnCommands.stream(back = true),
    ) + actionCommands()

    private fun actionCommands(): Map<String, String> {
        val systems = SessionSystems.KNOWN
        val own = systems.find("y.aaaaaaaa") ?: return emptyMap()
        val actions = ActionCommands(systems)
        val id = "y.aaaaaaaa"
        val dialog = "0123456789abcdef.0123456789abcdef"
        return mapOf(
            "action new" to actions.create(own, "new", null, "claude", listOf("/tmp")),
            "discover" to systems.here,
            "action read" to actions.read(id),
            "action choose" to actions.choose(id, 1, "question", dialog, "2", "3"),
            "action esc" to actions.answer(id, 1, "question", dialog, "esc"),
            "action question text" to actions.answerText(id, 1, "question", dialog, "3", "smaller steps"),
            "action plan text" to actions.answerText(id, 1, "permission", dialog, "3", "smaller steps"),
            "action menu" to actions.menuKey(id, dialog, "esc"),
            "action codex answer" to actions.codexAnswer(id, dialog, allow = true),
            "action look" to actions.look(id),
            "action command" to actions.command(id, "/compact"),
            "action end and remove" to actions.kill(id, alsoRemove = true),
            "action send" to actions.send(id, "run the tests"),
            "action picture" to actions.sendFiles(id, listOf("/tmp/sample.png"), "look here"),
            "action allow" to actions.permit(id, 1, "approve Bash: ls", allow = true),
            "action deny" to actions.permit(id, 2, "approve Bash: ls", allow = false),
            "action stop" to actions.stop(id, 0),
            "action end" to actions.kill(id, alsoRemove = false),
            "action remove" to actions.rm(id),
        )
    }

    @TestFactory
    fun `what it does`(): List<DynamicTest> {
        if (!FakeHome.available) return emptyList()
        val said = lots.parallelStream().map { (script, lot) -> Triple(script, lot, run(script, lot)) }.toList()
        return said.flatMap { (_, _, lines) -> lines.filter { "case" in it }.map(::looked) } +
            // A run that breaks off has no last line, and a case that is in no lot would never be missed.
            said.map { (script, lot, lines) -> DynamicTest.dynamicTest("$script $lot - it came to its end") { assertTrue("cases" in lines.lastOrNull().orEmpty(), "${lines.lastOrNull()}") } } +
            said.groupBy { it.first }.map { (script, runs) ->
                val all = runs.flatMap { (_, _, lines) -> lines.lastOrNull()?.get("cases")?.jsonArray.orEmpty().map { it.jsonPrimitive.content } }.toSortedSet().toList()
                DynamicTest.dynamicTest("$script - every case is in a lot, once") { assertEquals(all, runs.flatMap { it.second.split(' ') }.sorted()) }
            }
    }

    private fun run(script: String, lot: String): List<JsonObject> {
        val home = FakeHome()
        val program = home.file(".yorahm/yorahm.py", OwnProgram.text)
        for (file in listOf(program, program.parentFile)) Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rwx------"))
        home.file("commands.json", JsonObject(commands.mapValues { JsonPrimitive(it.value) } + ("program" to JsonPrimitive(java.util.Base64.getEncoder().encodeToString(OwnCommands.program)))).toString())
        return home.run("python3 -SEB $cases/$script $program $helpers $lot", seconds = 300).map { Json.parseToJsonElement(it).jsonObject }
    }

    private fun looked(line: JsonObject) = DynamicTest.dynamicTest("${line.text("case")}: ${line.text("what")}") {
        assertTrue(line.text("ok") == "true", "what was there: ${line.text("there")}")
    }

    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.content

    @Test
    fun `what is sent has room in one argument of Linux's`() {
        // sshd hands the whole command to the login shell as one, and Linux takes 128 KB of that. The program itself, which grows with each version, goes beside it.
        assertTrue(commands.values.all { it.length < 42 * 1024 }, commands.mapValues { it.value.length }.toString())
    }

    @Test
    fun `a session's name goes into a command only if it is one`() {
        for (bad in listOf("y.a;b", "", "\$HOME", "y.aaaaaaaa b")) {
            assertEquals(true, runCatching { OwnCommands.again(bad) }.isFailure, bad)
            assertEquals(true, runCatching { OwnCommands.renew(listOf(bad)) }.isFailure, bad)
        }
    }

    @Test
    fun `what came of it is read as it is said`() {
        val look = """{"sct":"done","ok":true,"python":"3.9.2","others":[],"version":"1","free":true,"command":"linked","runs":true,"ends":true,"lingers":false,"answer":"no","unreachable":["y.bbbbbbbb"],"sessions":[{"address":"y.k3f9x2ab","name":"site","state":"live"},{"address":"y.aaaaaaaa","name":null,"state":"finished"}]}"""
        val said = OwnReply.parse("a word of the login shell's\n$look\n")
        assertEquals(listOf<Any?>(true, null, "1", "linked", true, true, false, true), listOf(said.ok, said.why, said.version, said.command, said.runs, said.ends, said.lingers, said.asked))
        assertEquals(mapOf("y.k3f9x2ab" to "site", "y.aaaaaaaa" to null) to listOf("y.bbbbbbbb"), said.sessions to said.unreachable)
        val refused = OwnReply.parse("""{"sct":"done","ok":false,"why":"others","others":["hc"]}""")
        assertEquals(Triple(false, "others", listOf("hc")), Triple(refused.ok, refused.why, refused.others))
        assertEquals(mapOf<String, String?>("y.k3f9x2ab" to "renewed"), OwnReply.parse("""{"sct":"done","ok":true,"sessions":{"y.k3f9x2ab":"renewed"}}""").sessions)
        assertEquals(false to "output", OwnReply.parse("python3: not found").let { it.ok to it.why })
    }

    @Test
    fun `unrelated output is no setup acknowledgement`() {
        assertEquals(false, OwnReply.parse("""{"ok":true,"version":"999"}""").ok)
        for (said in listOf("", "Killed", "{", "[]", """{"sct":"done"}""", """{"sct":"done","ok":"true"}""", """{"sct":"done","ok":false}""")) assertEquals(null, OwnReply.parseOrNull(said), said)
    }

    @Test
    fun `a machine without Python, or with one that is too old, says so by itself`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val sh = "ln -sf /bin/sh"
        // The old one is there and would trip over the script: only the shell can say it.
        home.run("cd && mkdir -p none old && $sh none/sh && $sh old/sh && printf '%s\\n' '#!/bin/sh' 'case \"$2\" in *version_info*) exit 1;; esac' 'echo SyntaxError' > old/python3 && chmod +x old/python3")
        for (where in listOf("none", "old")) {
            val said = home.run("env PATH=\"\$HOME/$where\" /bin/sh -c ${com.yorahm.core.hc.RemoteCommand.quoted(OwnCommands.look())}")
            assertEquals(false to "python", OwnReply.parse(said.joinToString("\n")).let { it.ok to it.why }, "$where: $said")
        }
    }

    @Test
    fun `what a removal was agreed to goes along, in words that are safe in a command`() {
        assertEquals(true, OwnCommands.remove(false, OwnCommands.Removal(null, emptySet())).endsWith(" own_remove checked -"))
        for (bad in listOf<() -> Any>({ OwnCommands.Removal("1; reboot", emptySet()) }, { OwnCommands.Removal("1", setOf("y.a b")) }, { OwnCommands.Removal("1", setOf("t5")) }))
            assertEquals(true, runCatching(bad).isFailure)
    }

    @Test
    fun `the skills go by what keeps the sessions there, and hc's are as they were`() {
        assertEquals(AppSkills.ALL, AppSkills.of(hc = true, own = false))
        assertEquals(AppSkills.ALL, AppSkills.of(hc = false, own = false))
        val (own, both) = AppSkills.of(hc = false, own = true) to AppSkills.of(hc = true, own = true)
        for (skills in listOf(own, both)) {
            assertEquals(AppSkills.ALL.keys, skills.keys)
            skills.forEach { (name, text) -> assertTrue(text.startsWith("---\nname: $name\ndescription: ") && text.endsWith("\n") && "\n\n\n" !in text, name) }
            assertEquals(FilesSkill.TEXT.length - "hc terminals".length + "this machine's sessions".length, skills.getValue(FilesSkill.NAME).length)
        }
        val ours = own.getValue(SpawnSkill.NAME)
        for (place in SpawnPlace.entries) assertTrue("`${place.word}`" in ours, place.word)
        assertFalse(Regex("\\bhc\\b").containsMatchIn(ours), "it names nothing that is not there")
        assertTrue("~/.yorahm/yorahm.py start --beside <place> --name <short-name> -- claude \"<task>\"" in ours)
        val whole = both.getValue(SpawnSkill.NAME)
        assertTrue(ours.substringAfter("\n---\n\n") in whole && SpawnSkill.TEXT.substringAfter("\n---\n\n") in whole, "it has both ways, each as it is")
        assertEquals(1, Regex("(?m)^---\nname").findAll(whole).count())
    }
}
