package com.yorahm.core.hc

import com.yorahm.core.system.Adapter
import com.yorahm.core.system.ListedSystem
import com.yorahm.core.system.OwnCommands
import com.yorahm.core.system.OwnSystem
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.system.TestSystems
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.TranscriptCommands
import java.lang.reflect.Modifier
import java.util.Base64
import java.util.zip.InflaterInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What goes out with each command ([RemotePython]): its own file and those that this one leans on. A command sent with the wrong ones, or
 * a name that none of them has, comes to nothing on the machine, and only in the moment that someone needs it.
 */
class CommandPartsTest {
    private val dialog = "0123456789abcdef.0123456789abcdef"
    private val ticket = "a".repeat(32)

    private val sid = "11111111-2222-3333-4444-555555555555"

    /** One command of each function that makes one, by its name, for the terminal [t] of [system]; null: the phone cannot do that there. */
    private fun commands(system: SessionSystem, t: String): Map<String, String?> {
        val actions = ActionCommands(actionSystems)
        val (claude, codex, agy) = Triple(TranscriptCommands(actionSystems), CodexTranscript(actionSystems), AgyTranscript(actionSystems))
        return mapOf(
            "keys" to { actions.keys(t, listOf("down")) }, "stop" to { actions.stop(t, 3) },
            "kill" to { actions.kill(t, alsoRemove = true) }, "rm" to { actions.rm(t) },
            "read" to { actions.read(t) },
            "menuKey" to { actions.menuKey(t, dialog, "down") }, "permit" to { actions.permit(t, 4, "approve Bash: ls", allow = true) },
            "choose" to { actions.choose(t, 4, "question", dialog, "1", "3", listOf("teal")) },
            "answer" to { actions.answer(t, 4, "question", dialog, "esc", listOf("teal")) },
            "answerText" to { actions.answerText(t, 4, "question", dialog, "3", "teal") },
            "look" to { actions.look(t) },
            "codexAnswer" to { actions.codexAnswer(t, dialog, allow = true) }, "agyAnswer" to { actions.agyAnswer(t, dialog, allow = true) },
            "codexKeys" to { actions.codexKeys(t, dialog, listOf("down")) }, "agyKeys" to { actions.agyKeys(t, dialog, listOf("down")) },
            "codexPick" to { actions.codexPick(t, "Select Model and Effort", "GPT-6") },
            "send" to { actions.send(t, "hello") }, "sendFiles" to { actions.sendFiles(t, listOf("/h/a.jpg"), "look") },
            "command" to { actions.command(t, "/compact") }, "codexCommand" to { actions.codexCommand(t, "/model") },
            "agyCommand" to { actions.agyCommand(t, "/model") },
            "create" to { actions.create(system, "demo", "/h/demo", "claude", listOf("/h"), ticket) },
            "codexStartup" to { actions.codexStartup(t, ticket) }, "agyStartup" to { actions.agyStartup(t, ticket) },
            "restartCodex" to { actions.restartCodex(t, ticket, ticket, "codex") }, "restartAgy" to { actions.restartAgy(t, ticket, ticket, "agy") },
            "mcps" to { actions.mcps() }, "agents" to { actions.agents("demo") }, "files" to { actions.files("/h", "a") },
            "commands" to { actions.commands("/h") }, "usage" to { actions.usage() }, "folders" to { actions.folders(system, listOf("/h")) },
            "skill" to { actions.skill("install", AppSkills.ALL) },
            // And those that read conversations and quotas, by the same names.
            "Claude Code resolve" to { claude.resolve(t) }, "Claude Code last" to { claude.last(t) }, "Claude Code page" to { claude.page(sid, -1) },
            "Claude Code follow" to { claude.follow(1, sid, 0) }, "Claude Code subagents" to { claude.subagents(sid) },
            "Codex page" to { codex.page(t, null, -1) }, "Codex link" to { codex.link(t) }, "Codex account_usage" to { codex.accountUsage(listOf(t)) }, "Codex models" to { codex.models() },
            "Antigravity page" to { agy.page(t, null, -1) }, "Antigravity account_usage" to { agy.accountUsage(listOf(t)) }, "Antigravity models" to { agy.models() },
        ).mapValues { (_, make) -> try { make() } catch (_: CannotThere) { null } }
    }
    private val actionSystems = SessionSystems(TestSystems.all.all + OwnSystem)
    private val own = commands(OwnSystem, "y.aaaaaaaa").mapValues { checkNotNull(it.value) }
    private val hc = commands(HcSystem, "t5").mapValues { checkNotNull(it.value) }
    private val small = commands(TestSystems.small, "s.t5")
    private val noted = commands(TestSystems.noted, "n.t5").mapValues { checkNotNull(it.value) }

    /** What asks no session system for anything. */
    private val alone = setOf(
        "mcps", "agents", "files", "commands", "usage", "skill", "Claude Code page", "Claude Code follow", "Claude Code subagents", "Codex models", "Antigravity models",
    )

    /** What types, starts or ends something. */
    private val typing = setOf(
        "keys", "stop", "kill", "rm", "menuKey", "permit", "choose", "answer", "answerText", "codexAnswer", "agyAnswer", "codexKeys", "agyKeys", "codexPick", "send", "sendFiles",
        "command", "codexCommand", "agyCommand", "create", "codexStartup", "agyStartup", "restartCodex", "restartAgy", "Codex link",
    )

    @Test
    fun `each goes out with the adapter of the terminal's own system and with no other, and what asks none with none`() {
        assertEquals(ActionCommands::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && it.returnType == String::class.java && '$' !in it.name }.map { it.name }.toSet(), hc.keys.filter { ' ' !in it }.toSet())
        val marks = mapOf("Hc" to ".local/bin/hc", "Small" to "class Small(System)", "Noted" to "class Noted(System)", "Own" to "class Yorahm(System)")
        fun adapters(command: String?) = command?.let { marks.filterValues { it in text(command) }.keys.toList() }
        for (name in hc.keys) {
            assertEquals(if (name in alone) emptyList() else listOf("Hc"), adapters(hc[name]), "$name, hc")
            assertEquals(if (name in alone) emptyList() else listOf("Own"), adapters(own[name]), "$name, own")
            assertEquals(if (name in alone) emptyList() else listOf("Noted"), adapters(noted[name]), "$name, one that the phone types in")
            assertEquals(if (name in alone) emptyList() else if (name in typing) null else listOf("Small"), adapters(small[name]), "$name, one that it does not type in yet")
        }
        assertEquals(listOf(listOf("Hc", "Small", "Noted"), listOf("Small"), listOf("Small")), listOf(TestSystems.all.here, TestSystems.small.full, TestSystems.small.background(includeWorking = true)).map(::adapters))
        assertEquals(listOf("Hc", "Own"), adapters(SessionSystems.KNOWN.here))
        // Of one that comes in pieces the stream takes those that list, and the question the one that says whether it is there.
        val (noted, more, other) = listOf("/contract/noted.py", "/com/yorahm/core/hc/bases.py", "/contract/small.py")
        val pieces = ListedSystem("pieces", "p", Adapter(reads = listOf(noted), knows = listOf(noted), lists = listOf(noted, more), here = listOf(other)))
        fun has(command: String) = listOf("class Noted(System)", "DEFAULT_BASES", "class Small(System)").map { it in text(command) }
        assertEquals(List(2) { listOf(true, true, false) }, listOf(pieces.full, pieces.background(includeWorking = true)).map(::has))
        assertEquals(listOf(false, false, true), has(SessionSystems(listOf(pieces)).here))
        // Nobody can ask two systems with one script, and with no terminal there is none to ask.
        assertFailsWith<IllegalArgumentException> { CodexTranscript(TestSystems.all).accountUsage(listOf("t5", "s.t5")) }
        assertFailsWith<IllegalArgumentException> { AgyTranscript(TestSystems.all).accountUsage(listOf("n.t5", "s.t5")) }
        for (usage in listOf(CodexTranscript.accountUsage(emptyList()), AgyTranscript.accountUsage(emptyList()))) assertEquals(emptyList(), adapters(usage))
    }

    @Test
    fun `every command is in the script that it is sent with, and so is every name that this script uses, once, and all that it asks of the session system`() {
        if (!FakeHome.available) return
        val asking = mapOf("here" to TestSystems.all.here, "stream" to TestSystems.small.full, "stream, the app closed" to TestSystems.small.background(includeWorking = false),
            "Yorahm's own stream" to OwnCommands.stream(back = true))
        val own = mapOf("look" to OwnCommands.look(), "again" to OwnCommands.again("y.aaaaaaaa"))
        val all = hc.map { Triple(it.key, "hc", it.value) } + noted.map { Triple(it.key, "noted", it.value) } + small.mapNotNull { (name, line) -> line?.let { Triple(name, "small", it) } } +
            this.own.map { Triple(it.key, "Own", it.value) } + own.map { Triple(it.key, "Yorahm's own", it.value) } + asking.map { Triple(it.key, "", it.value) }
        val home = FakeHome()
        val scripts = home.file("scripts.json", JsonArray(all.map { JsonPrimitive(script(it.third)) }).toString())
        val look = home.file("look.py", """
            import ast, base64, builtins, json, symtable, sys, zlib

            def used(scope, inside=False):
                "The names that it takes from the top of the script."
                names = {s.get_name() for s in scope.get_symbols() if s.is_referenced() and (s.is_global() or not inside)}
                return names.union(*(used(each, True) for each in scope.get_children()))

            def larger(each):
                "A class that is made on the one of its own name: an adapter comes in pieces."
                return isinstance(each, ast.ClassDef) and [getattr(b, "id", None) for b in each.bases] == [each.name]

            def tables(tree):
                "The commands, and what each of them calls."
                for each in ast.walk(tree):
                    if isinstance(each, ast.Dict) and each.keys and all(isinstance(does, ast.Lambda) for does in each.values):
                        yield from ((ast.literal_eval(key), does) for key, does in zip(each.keys, each.values))

            def asked(does, defs, seen):
                "What a command asks of the session system, in all that it comes to call."
                for each in ast.walk(does):
                    if isinstance(each, ast.Attribute) and getattr(each.value, "id", None) == "system":
                        yield each.attr
                    if isinstance(each, ast.Name) and each.id in defs and each.id not in seen:
                        seen.add(each.id)
                        yield from asked(defs[each.id], defs, seen)

            for sent in json.load(open(sys.argv[1])):
                source = zlib.decompress(base64.b64decode(sent)).decode()
                top, tree = symtable.symtable(source, "script", "exec"), ast.parse(source)
                here = {s.get_name() for s in top.get_symbols() if s.is_assigned() or s.is_imported()}
                own = [s.get_name() for s in top.get_symbols() if s.is_imported()]  # an import may well stand there twice
                for each in tree.body:
                    own += [] if larger(each) else [each.name] if hasattr(each, "name") else [t.id for t in getattr(each, "targets", []) if isinstance(t, ast.Name)]
                space = {"__name__": "looked at"}
                exec(source, space)
                defs = {each.name: each for each in tree.body if isinstance(each, (ast.FunctionDef, ast.ClassDef))}
                commands = dict(tables(tree))
                print(json.dumps({"commands": list(commands), "missing": sorted(used(top) - here - set(dir(builtins))), "twice": sorted({name for name in own if own.count(name) > 1}),
                                  "asks": {name: sorted({each for each in asked(does, defs, set()) if not hasattr(space.get("system"), each)}) for name, does in commands.items()}}))
        """.trimIndent())
        val seen = home.run("python3 $look $scripts").map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(all.size, seen.size)
        fun JsonObject.names(of: String) = getValue(of).jsonArray.map { it.jsonPrimitive.content }
        val lacking = mutableMapOf<String, List<String>>()
        for ((command, of) in all.zip(seen)) {
            val (name, system, line) = command
            for (wrong in listOf("missing", "twice")) assertEquals(emptyList(), of.names(wrong), "$wrong: $name, $system")
            if (system.isEmpty()) continue // these have no table of commands
            val asked = line.substringAfter(script(line) + " ").substringBefore(' ').trimEnd(';') // the shell looks for Python first
            assertTrue(asked in of.names("commands"), "$name: ${of.names("commands")}")
            of.getValue("asks").jsonObject.getValue(asked).jsonArray.map { it.jsonPrimitive.content }.let { if (it.isNotEmpty()) lacking["$name, $system"] = it }
        }
        // It says that it cannot show its terminals. That goes for these two, and they are not to be asked for there.
        assertEquals(mapOf("read, small" to listOf("read"), "look, small" to listOf("read")), lacking, "asked for more than the parts of the adapter that go with it")
    }

    @Test
    fun `the app discovers its own system and sends only its adapter to its terminal`() {
        val systems = SessionSystems.KNOWN
        assertEquals(listOf("hc", "yorahm"), systems.all.map { it.name })
        val own = checkNotNull(systems.find("y.aaaaaaaa"))
        assertEquals("yorahm", own.name)
        assertEquals(OwnCommands.stream(back = false), own.full)
        assertEquals(OwnCommands.stream(back = true), own.background(includeWorking = false))
        val discovery = text(systems.here)
        assertTrue("class Yorahm(System)" in discovery)
        assertTrue("def ask_all" !in discovery)
        val action = text(ActionCommands(systems).send("y.aaaaaaaa", "hello"))
        assertTrue("class Yorahm(System)" in action)
        assertTrue(".local/bin/hc" !in action)
    }

    @Test
    fun `no command is over 64 KB, and what is sent every second or two stays small`() {
        for ((name, command) in hc.entries + noted.entries + own.entries) assertTrue(command.length < 64 * 1024, "$name: ${command.length}")
        fun small(names: List<String>, most: Int) = names.forEach { name -> hc.getValue(name).length.let { assertTrue(it < most * 1024, "$name: $it") } }
        // A terminal is read every 1.5 s while someone watches it, and every 150 ms while a list opens.
        small(listOf("read"), 4)
        // A page of an open conversation of Codex's or Antigravity's is asked for every 1.5 s too, and so is what stands in front there while it
        // waits for an answer. Codex's record takes the most to be put as a person reads it (D266),
        // Antigravity's page also reads from its database how much room is left (D83). What stands in front comes with its choices (D279),
        // and recovers Antigravity's hidden command lines from its open database.
        small(listOf("Antigravity page"), 9)
        small(listOf("Codex page"), 10)
        small(listOf("look"), 16)
        // One for each tap. Each looks at the terminal itself, right before the key.
        small(listOf("keys"), 9)
        small(listOf("permit", "choose", "answer", "menuKey"), 12)
        // Pastes words too, and reads the row that they come to stand in.
        small(listOf("answerText"), 14)
        // It reads what every agent's box holds: a prompt that comes back is taken out of it, words that stood there are not.
        small(listOf("stop"), 24)
        // Asked whenever the phone has connected, also while it lies in a pocket.
        SessionSystems.KNOWN.here.length.let { assertTrue(it < 3 * 1024, "which systems there are: $it") }
    }

    /** The script as it stands in the [command], packed, and as it is read there. */
    private fun script(command: String) = command.split(' ').first { it.length > 1000 }
    private fun text(command: String) = InflaterInputStream(Base64.getDecoder().decode(script(command)).inputStream()).readBytes().decodeToString()
}
