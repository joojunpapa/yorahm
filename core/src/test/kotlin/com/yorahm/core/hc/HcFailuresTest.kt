package com.yorahm.core.hc

import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.TranscriptCommands
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the phone hears when hc is slow, says something else than it should, refuses, or is not there. Whatever is looked at is asked of
 * its adapter, for which most of this is no answer (NoAnswer), and each takes that its own way: an action has a word for it after 30 s,
 * what reads a conversation gives up after 5 s and says 「unavailable」. That keeps the conversation on the phone, 「empty」 and 「none」
 * clear it: only hc's record may come out so, where another program is in front, or the agent has no conversation yet.
 */
class HcFailuresTest {
    private val id = "0123456789abcdef.0123456789abcdef"
    private val ticket = "a".repeat(32)
    private val next = "b".repeat(32)
    private val refusal = """{"error":{"kind":"finished","message":"t5 has finished","data":{"kind":"finished"}}}"""
    /** hc's own way to refuse: what is wrong goes to stderr, with an exit code. */
    private fun FakeHome.refuses(code: Int = 3) = program("hc", "#!/bin/sh\necho '$refusal' >&2\nexit $code\n")
    private fun record(program: String, pid: Long) = """{"state":"live","foreground":{"name":"$program","pid":$pid},"status":{"state":"idle"}}"""
    private fun sideBySide(cases: MutableList<() -> Unit>.() -> Unit) = buildList(cases).parallelStream().map { runCatching(it).exceptionOrNull()?.message }.toList().filterNotNull().let { assertEquals(emptyList(), it, it.joinToString("\n")) }

    /** Without Python's own account of why it broke off, which goes to stderr: the app never sees that. */
    private fun String.quietly() = "$this 2>/dev/null"

    /** What an action comes to on the phone: its reason, the phase of a start, 「ok」, or 「nothing」 where the helper broke off. */
    private fun said(lines: List<String>) = if (lines.isEmpty()) "nothing" else ActionResult.parse(lines.joinToString("\n")).let { it.why ?: it.startup ?: if (it.ok) "ok" else "?" }

    /** [slow] = what comes of [command] when no call is answered in time, and [given] how long each had; then when hc says no JSON, when it refuses, when there is none. */
    private class Case(val command: String, val slow: String, val given: List<String>, val rubbish: String = "output", val refused: String = "gone", val missing: String = "nothing")

    /** Every action of [ActionCommands], by its name there. */
    private fun actions(folder: String): Map<String, Case> {
        fun plain(command: String, call: String) = Case(command, "timeout", listOf(call), missing = if (call == "read 30") "output" else "nothing")
        fun quiet(command: String) = plain(command, "connect 20")
        fun guarded(command: String) = Case(command, "timeout", listOf("connect 20", "get 30"), missing = "output")
        /** One word for all of it, which says nothing of hc. */
        fun blunt(command: String, word: String, vararg given: String) = Case(command, word, given.toList(), word, word, word)
        /** Asks hc for nothing. */
        fun apart(command: String) = Case(command, "ok", emptyList(), "ok", "ok", "ok")
        return mapOf(
            "read" to plain(ActionCommands.read("t5"), "read 30"),
            "send" to guarded(ActionCommands.send("t5", "hello")),
            "sendFiles" to guarded(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look")),
            "look" to plain(ActionCommands.look("t5"), "read 30"),
            "keys" to guarded(ActionCommands.keys("t5", listOf("down"))),
            "stop" to guarded(ActionCommands.stop("t5", 3)),
            "kill" to Case(ActionCommands.kill("t5", alsoRemove = true), "timeout", listOf("get 30"), missing = "output"),
            "rm" to Case(ActionCommands.rm("t5"), "timeout", listOf("rm 30"), missing = "output"),
            "menuKey" to guarded(ActionCommands.menuKey("t5", id, "down")),
            "command" to guarded(ActionCommands.command("t5", "/compact")),
            "permit" to guarded(ActionCommands.permit("t5", 4, "approve Bash: ls", allow = true)),
            "choose" to guarded(ActionCommands.choose("t5", 4, "question", id, "1", "3")),
            "answer" to guarded(ActionCommands.answer("t5", 4, "question", id, "esc", listOf("teal"))),
            "answerText" to guarded(ActionCommands.answerText("t5", 4, "question", id, "3", "teal")),
            "codexAnswer" to guarded(ActionCommands.codexAnswer("t5", id, allow = true)),
            "codexKeys" to guarded(ActionCommands.codexKeys("t5", id, listOf("down"))),
            "codexCommand" to guarded(ActionCommands.codexCommand("t5", "/model")),
            "codexPick" to guarded(ActionCommands.codexPick("t5", "Select Model and Effort", "GPT-6")),
            "agyAnswer" to guarded(ActionCommands.agyAnswer("t5", id, allow = true)),
            "agyKeys" to guarded(ActionCommands.agyKeys("t5", id, listOf("down"))),
            "agyCommand" to guarded(ActionCommands.agyCommand("t5", "/model")),
            "codexStartup" to blunt(ActionCommands.codexStartup("t5", ticket), "unavailable", "get 30", "read 30", "get 30"),
            "restartCodex" to guarded(ActionCommands.restartCodex("t5", ticket, next, "codex")),
            "agyStartup" to blunt(ActionCommands.agyStartup("t5", ticket), "unavailable", "read 30"),
            "restartAgy" to guarded(ActionCommands.restartAgy("t5", ticket, next, "agy")),
            // Whether a session of that name lives is asked first. Without an answer a new one is tried for.
            "create" to Case(ActionCommands.create(HcSystem, "demo", folder, "claude"), "timeout", listOf("get 30", "run 30"), missing = "output"),
            // The sessions' own folders are missing then, without a word of why.
            "folders" to blunt(ActionCommands.folders(HcSystem, emptyList()), "ok", "connect 30"),
            "mcps" to apart(ActionCommands.mcps()), "agents" to apart(ActionCommands.agents(null)), "files" to apart(ActionCommands.files(folder, "a")),
            "commands" to apart(ActionCommands.commands(null)), "usage" to apart(ActionCommands.usage()), "skill" to apart(ActionCommands.skill("status")),
        )
    }

    @Test
    fun `actions - the same word for the same trouble, after half a minute at most, 20 s where hc waits for a person too`() {
        if (!FakeHome.available) return
        /** Where agents and MCP servers are looked for. */
        fun machine() = FakeHome().apply { file(".claude/settings.json", "{}"); file(".cache/claude-usage/week.json", "{}") }
        val names = actions("/").keys
        // A new action has to say here what it does when hc fails.
        assertEquals(ActionCommands::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && it.returnType == String::class.java && '$' !in it.name }.map { it.name }.toSet(), names)
        sideBySide {
            for (name in names) {
                fun case(what: String, expected: (Case) -> Any, seen: FakeHome.(Case) -> Any) = add { machine().run { val case = actions(dir.path).getValue(name); assertEquals(expected(case), seen(case), "$name, $what") } }
                case("slow", { it.slow to it.given }) { recordingHc(); slow(it.command).let { (lines, given) -> said(lines) to given } }
                for (rubbish in listOf("Segmentation fault", "")) case("「$rubbish」", { it.rubbish }) { hc(rubbish); said(run(it.command)) }
                case("crashed", { it.rubbish }) { hc("Segmentation fault", code = 139); said(run(it.command)) }
                case("refused", { it.refused }) { hc(refusal, code = 1); said(run(it.command)) }
                // Of hc's API a refusal comes as an answer. Where it is the API that cannot be reached nobody knows more than that.
                case("refused on stderr", { if (it.given.firstOrNull() == "connect 20") "output" else it.refused }) { refuses(); said(run(it.command)) }
                case("no hc", { it.missing }) { said(run(it.command.quietly())) }
            }
        }
        assertEquals("output", ActionResult.parse("").why, "how the phone takes 「nothing」")
    }

    /** Claude Code's terminal in the state it reports, or another program's. */
    private fun terminal(screen: String, state: String = "idle", kind: String? = null, program: String = "claude", later: List<String> = emptyList()) = FakeHome().apply {
        fun read(text: String) = "{\"text\":" + JsonPrimitive(text) + "}"
        val status = if (program == "claude") """{"app":"claude-code","state":"$state"${kind?.let { ",\"kind\":\"$it\"" }.orEmpty()}}""" else "null"
        recordingHc(mapOf("read" to read(screen), "get" to """{"address":"t5","state":"live","turn":4,"foreground":{"name":"$program","pid":1},"status":$status}"""), later = mapOf("read" to later.map(::read)).filterValues { it.isNotEmpty() })
    }
    private val FakeHome.typed get() = hcCalls.map { call -> (Json.parseToJsonElement(call) as JsonArray).map { (it as JsonPrimitive).content } }
        .filter { it[0] in setOf("keys", "send") && "--if" !in it }.map { if (it[0] == "send") "> " + it[it.size - 2] else it.subList(2, it.size - 1).joinToString(" ") }

    private val idle = Dialogs.screen("2.1.355-120", "idle")
    private val question = Dialogs.screen("2.1.355-120", "single")
    private fun dialog(screen: String) = ActionResult.parse(terminal(screen).run(ActionCommands.read("t5")).single()).screen!!.dialog
    private fun launched(what: String, vararg lines: String) = (listOf("Yorahm $what launch $ticket") + lines + "demo$").joinToString("\n")
    private val updated = launched("Codex", "Updating Codex via installer...", "Codex CLI 0.179.0 installed successfully.", "🎉 Update ran successfully! Please restart Codex.")

    /** Claude Code at work, that rests after a key, with what it was asked back in its box. */
    private fun atWork() = FakeHome().apply {
        fun read(screen: String) = """{"text":${JsonPrimitive(screen)}}"""
        fun get(state: String) = """{"state":"live","foreground":{"name":"claude","pid":1},"status":{"app":"claude-code","state":"$state"}}"""
        recordingHc(mapOf("read" to read(idle), "get" to get("working")), afterKeys = mapOf("read" to listOf(read(idle.replaceFirst("❯", "❯ the stopped prompt"))), "get" to listOf(get("idle"))))
    }

    /** A look that has what is left of half a second or of ten is another number each time. */
    private fun named(call: String): String = call.substringAfter(' ').toDoubleOrNull().let { given ->
        if (given == null || given == 20.0 || given == 30.0) call else call.substringBefore(' ') + if (given <= 0.5) " redraw" else if (given <= 5) " rest" else " $given"
    }

    @Test
    fun `actions - how long each call of hc's is given when all is well`() {
        if (!FakeHome.available) return
        val own = Dialogs.screen("2.1.355-120", "single-own-row")
        val look = listOf("connect 20", "read 30", "get 30")
        fun read(screen: String) = """{"text":${JsonPrimitive(screen)}}"""
        // A key: once more a look right before it, then until the terminal has changed.
        val key = listOf("read 30", "get 30", "keys 20", "read redraw")
        fun FakeHome.then(vararg screens: String, get: String? = null) = apply { recordingHc(afterKeys = mapOf("read" to screens.map(::read)) + listOfNotNull(get?.let { "get" to listOf(it) })) }
        val cases = listOf<Triple<FakeHome, String, List<String>>>(
            Triple(terminal(idle), ActionCommands.send("t5", "hello"), listOf("connect 20", "connect None", "get 30", "connect None", "get 30", "connect None", "connect None", "get 30", "connect None", "get 30", "keys 20", "connect None", "get 30")),
            Triple(terminal("demo$ ", program = "bash"), ActionCommands.send("t5", "ls"), listOf("connect 20", "connect None", "get 30", "get 30", "connect None", "connect None", "get 30", "get 30", "keys 20")),
            Triple(terminal(question, "blocked", "question").then(idle), ActionCommands.choose("t5", 4, "question", dialog(question), "1", "3"), look + key),
            // A look at the row, its number, the row once it has the cursor, the words, and Enter once they stand there: each with one more look right before.
            Triple(terminal(question, "blocked", "question").then(own).apply { recordingHc(afterPastes = listOf(read(own.replace(Regex("(❯ 3\\. ).*"), "$1teal")))) }, ActionCommands.answerText("t5", 4, "question", dialog(question), "3", "teal"),
                listOf("connect 20") + List(2) { listOf("connect None", "get 30") }.flatten() + "keys 20" + List(2) { listOf("connect None", "get 30") }.flatten() + "connect None" + List(2) { listOf("connect None", "get 30") }.flatten() + "keys 20"),
            // What it still looks for shares ten seconds; then what has come back is taken out, if nobody types.
            Triple(atWork(), ActionCommands.stop("t5", 3), look + key + listOf("read rest", "get rest", "connect redraw", "read 30", "get 30", "keys 20")),
            Triple(FakeHome().apply { recordingHc(mapOf("kill" to """{"state":"finished"}""")) }, ActionCommands.kill("t5", alsoRemove = true), listOf("get 30", "kill 30", "rm 30")),
            Triple(FakeHome().apply { recordingHc(mapOf("run" to """{"address":"t9"}""", "read" to read("demo$")), later = mapOf("get" to listOf("""{"address":"t9","state":"live","foreground":{"name":"bash"}}"""))) }, ActionCommands.create(HcSystem, "demo", "/", "claude"), listOf("get 30", "run 30", "read 30", "get 30", "read 30", "get 30", "connect None", "read 30", "get 30", "read 30", "get 30", "keys 20")),
            Triple(FakeHome().apply { recordingHc(mapOf("read" to read(updated), "get" to """{"address":"t5","state":"live","foreground":{"name":"bash"}}""")); program("codex", "#!/bin/sh\necho codex-cli 0.179.0\n") }, ActionCommands.restartCodex("t5", ticket, next, "codex"), listOf("connect 20", "get 30", "get 30", "read 30", "read 30", "get 30", "read 30", "get 30", "read 30", "get 30", "connect None", "read 30", "get 30", "read 30", "get 30", "keys 20")),
            Triple(FakeHome().apply { recordingHc(mapOf("read" to read(launched("AGY", "Updated to 1.6.3. Please restart.")), "get" to """{"address":"t5","state":"live","foreground":{"name":"bash"}}""")); program("agy", "#!/bin/sh\necho 1.6.3\n") }, ActionCommands.restartAgy("t5", ticket, next, "agy"), listOf("connect 20", "get 30", "read 30", "get 30", "read 30", "get 30", "read 30", "get 30", "connect None", "read 30", "get 30", "read 30", "get 30", "keys 20")),
        )
        sideBySide { for ((home, command, given) in cases) add { assertEquals("ok" to given, home.slow(command, "none").let { (lines, times) -> said(lines) to times.map(::named) }, "$given") } }
    }

    @Test
    fun `actions - one call that is slow behind others that were not`() {
        if (!FakeHome.available) return
        val menu = Dialogs.screen("2.1.355-120", "help")
        /** A machine on which nothing is refused. */
        fun plain(more: Map<String, String> = emptyMap()) = FakeHome().apply { recordingHc(more) }
        fun FakeHome.but(command: String, call: String) = slow(command, call).let { (lines, given) -> Triple(said(lines), given, typed) }
        sideBySide {
            // Enter may have gone in all the same: hc was given up on, not stopped.
            add { assertEquals(Triple("unconfirmed", listOf("connect 20", "connect None", "get 30", "connect None", "get 30", "connect None", "connect None", "get 30", "connect None", "get 30", "keys 20"), emptyList()), terminal(idle).but(ActionCommands.send("t5", "hello"), "keys")) }
            // A key that hc took so long over may have landed anywhere.
            add { assertEquals(Triple("unconfirmed", listOf("connect 20", "read 30", "get 30", "read 30", "get 30", "keys 20"), emptyList()), terminal(question, "blocked", "question").but(ActionCommands.answer("t5", 4, "question", dialog(question), "esc"), "keys")) }
            add { assertEquals(Triple("unconfirmed", listOf("connect 20", "connect None", "get 30", "connect None", "get 30", "keys 20"), emptyList()), terminal(idle).but(ActionCommands.command("t5", "/compact"), "keys")) }
            // Without hc's record nothing is known to wait for an answer, so nothing is pressed.
            add { assertEquals(Triple("changed", listOf("connect 20", "read 30", "get 30"), emptyList()), terminal(question, "blocked", "question").but(ActionCommands.answer("t5", 4, "question", dialog(question), "esc"), "get")) }
            add { assertEquals(Triple("timeout", listOf("read 30", "get 30"), emptyList()), terminal(idle).but(ActionCommands.look("t5"), "get")) }
            add { assertEquals(Triple("timeout", listOf("connect 20", "connect None", "get 30"), emptyList()), terminal(idle).but(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), ""), "get")) }
            // Without that record nobody knows which program has the keys, or whether it asks something: the terminal was taken for any other
            // program's, and a message and its Enter went into a menu of Claude Code's. Nothing is typed, in whatever way.
            val look = listOf("read 30", "get 30")
            val styled = listOf("connect 20", "connect None", "get 30")
            for ((command, given) in listOf(
                ActionCommands.send("t5", "hello") to styled, ActionCommands.command("t5", "/compact") to styled, ActionCommands.codexCommand("t5", "/model") to styled,
                ActionCommands.menuKey("t5", dialog(menu), "enter") to listOf("connect 20") + look, ActionCommands.menuKey("t5", null, "down") to listOf("connect 20") + look,
                ActionCommands.codexKeys("t5", id, listOf("down")) to listOf("connect 20") + look, ActionCommands.agyKeys("t5", id, listOf("down")) to listOf("connect 20") + look,
            )) add { assertEquals(Triple("timeout", given, emptyList()), terminal(menu).but(command, "get")) }
            // Of an Esc nobody knows whether it is in. Stopped is stopped: the box that was not emptied is no reason to say otherwise.
            val stops = listOf("connect 20", "read 30", "get 30", "read 30", "get 30", "keys 20")
            add { assertEquals("unconfirmed" to stops, atWork().slow(ActionCommands.stop("t5", 3), "keys").let { (lines, given) -> said(lines) to given }) }
            add { assertEquals("ok" to stops + listOf("read redraw", "read rest", "get rest", "connect redraw", "read 30", "get 30", "keys 20"), atWork().slow(ActionCommands.stop("t5", 3), "keys 2").let { (lines, given) -> said(lines) to given.map(::named) }) }
            // Not known to live it is not ended, and not known to have ended it is not removed.
            add { assertEquals(Triple("timeout", listOf("get 30"), emptyList()), plain().but(ActionCommands.kill("t5", alsoRemove = true), "get")) }
            add { assertEquals(Triple("timeout", listOf("get 30", "kill 30", "get 30"), emptyList()), plain(mapOf("kill" to """{"state":"live"}""")).but(ActionCommands.kill("t5", alsoRemove = true), "get 2")) }
            // Odd: whether a session of that name lives is not known, and another one is made; get still fails when checking the new shell.
            add {
                val h = FakeHome().apply { recordingHc(mapOf("run" to """{"address":"t9"}""", "read" to """{"text":"demo$"}"""), later = mapOf("get" to listOf("""{"address":"t9","state":"live","foreground":{"name":"bash"}}"""))) }
                assertEquals(Triple("command-timeout", listOf("get 30", "run 30", "read 30", "get 30"), emptyList()), h.but(ActionCommands.create(HcSystem, "demo", "/", "claude"), "get"))
            }
            // The session is there, its command perhaps not: the phone hears of both.
            add {
                val h = FakeHome().apply { recordingHc(mapOf("run" to """{"address":"t9"}""", "read" to """{"text":"demo$"}"""), later = mapOf("get" to listOf("""{"address":"t9","state":"live","foreground":{"name":"bash"}}"""))) }
                assertEquals(Triple("command-unconfirmed", listOf("get 30", "run 30", "read 30", "get 30", "read 30", "get 30", "connect None", "read 30", "get 30", "read 30", "get 30", "keys 20"), emptyList()), h.but(ActionCommands.create(HcSystem, "demo", "/", "claude"), "keys"))
            }
        }
    }

    @Test
    fun `actions - no record of hc's, for whatever reason, and nothing is typed or pressed - the phone hears hc's own word`() {
        if (!FakeHome.available) return
        val menu = Dialogs.screen("2.1.355-120", "help")
        val commands = mapOf(
            "send" to ActionCommands.send("t5", "hello"), "sendFiles" to ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look"), "command" to ActionCommands.command("t5", "/compact"),
            "codexCommand" to ActionCommands.codexCommand("t5", "/model"), "menuKey" to ActionCommands.menuKey("t5", dialog(menu), "enter"), "codexKeys" to ActionCommands.codexKeys("t5", id, listOf("down")),
            "agyKeys" to ActionCommands.agyKeys("t5", id, listOf("down")), "codexAnswer" to ActionCommands.codexAnswer("t5", id, allow = false), "agyAnswer" to ActionCommands.agyAnswer("t5", id, allow = false),
            "codexPick" to ActionCommands.codexPick("t5", "Select Model and Effort", "GPT-6"),
        )
        sideBySide {
            for ((name, command) in commands) for ((get, code, word) in listOf(Triple(refusal, 1, "gone"), Triple(record("claude", 1), 139, "output"), Triple("Segmentation fault", 139, "output"), Triple("[]", 0, "output"))) add {
                val home = terminal(menu).apply { recordingHc(mapOf("get" to get), mapOf("get" to code)) }
                assertEquals(Triple(word, emptyList<String>(), ""), Triple(said(home.run(command)), home.typed, home.attached), "$name, $code 「$get」")
            }
            // The screen it is looked at again after the first picture: whether that has arrived is not known then, so no key takes it back.
            add {
                val home = terminal(idle, later = listOf(idle, "")).apply { File(dir, ".local/bin/reply-read.3.json").writeText(refusal) }
                assertEquals("gone", said(home.run(ActionCommands.sendFiles("t5", listOf("/h/a.jpg"), "look"))))
                assertEquals(emptyList<String>() to listOf("/h/a.jpg"), home.typed to home.hcCalls.filter { it.startsWith("[\"paste\"") }.map { it.split('"')[5] })
            }
        }
    }

    /** What a helper that reads conversations says came of it, 「nothing」 where it broke off. Of quotas: the sessions it found an account for. */
    private fun told(lines: List<String>): String = if (lines.isEmpty()) "nothing" else Json.parseToJsonElement(lines.single()).jsonObject.let { o ->
        fun text(name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        (o["terminals"] as? JsonObject)?.keys?.toString() ?: text("state") ?: text("why") ?: text("text") ?: text("sct") ?: "ok"
    }

    @Test
    fun `conversations - with an hc that is slow, broken or not there the phone keeps what it shows, of Codex and Antigravity also where it says no`() {
        if (!FakeHome.available) return
        /** [fine] = what comes of [command] when all is well with the [program] in front, then the same as in [Case]. [other] = hc says JSON, but no object. */
        data class Reader(val program: String, val command: String, val fine: String, val slow: String, val given: List<String>, val rubbish: String, val other: String, val refused: String, val missing: String)
        val sid = "11111111-2222-3333-4444-555555555555"
        val codex = "01234567-89ab-7cde-8f01-23456789abcd"
        val agy = "01234567-89ab-4cde-8f01-23456789abcd"
        fun usage(program: String, command: String) = Reader(program, command, "[t5, t6]", "[]", listOf("get 5", "get 5"), "[]", "[]", "[]", "[]")
        val readers = listOf(
            // Whatever comes in place of hc's record: nobody knows then what is in front, and that is no empty conversation.
            Reader("codex", CodexTranscript.page("t5", null, -1), "ready", "unavailable", listOf("get 5"), "unavailable", "unavailable", "unavailable", "unavailable"),
            Reader("agy", AgyTranscript.page("t5", null, -1), "ready", "unavailable", listOf("get 5"), "unavailable", "unavailable", "unavailable", "unavailable"),
            // The status page never opens at this terminal: how linking goes when it does is the next test.
            Reader("codex", CodexTranscript.link("t5"), "codex-link-failed", "codex-link-failed", listOf("get 5"), "codex-link-failed", "codex-link-failed", "codex-link-busy", "codex-link-failed"),
            // A session it hears nothing of is left out without a word. What the machine's own account has used comes all the same.
            usage("codex", CodexTranscript.accountUsage(listOf("t5", "t6"))), usage("agy", AgyTranscript.accountUsage(listOf("t5", "t6"))),
            // A no of hc's says that there is no such session: then there is no conversation either, and the phone has a sentence for that.
            Reader("claude", TranscriptCommands.resolve("t5"), "resolved", "unavailable", listOf("get 5"), "unavailable", "unavailable", "terminal", "unavailable"),
            // The alert goes without the line then.
            Reader("claude", TranscriptCommands.last("t5"), "Done.", "unavailable", listOf("get 5"), "unavailable", "unavailable", "last", "unavailable"),
        )
        sideBySide {
            for (r in readers) add {
                val home = FakeHome()
                val open = listOf(
                    home.file(".codex/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$codex.jsonl", """{"type":"session_meta","payload":{"id":"$codex","source":"cli"}}""" + "\n"),
                    home.file(".gemini/antigravity-cli/conversations/$agy.db", ""),
                )
                home.file(".gemini/antigravity-cli/brain/$agy/.system_generated/logs/transcript.jsonl", "{}\n")
                home.transcript(sid, """{"type":"assistant","message":{"content":[{"type":"text","text":"Done."}]}}""" + "\n")
                home.holding(open) { pid ->
                    home.session(pid, sid)
                    home.recordingHc(mapOf("get" to record(r.program, pid), "read" to """{"text":"› Ask Codex to do anything"}"""))
                    assertEquals(r.fine, told(home.run(r.command)), "all is well: $r")
                    assertEquals(r.slow to r.given, home.slow(r.command).let { (lines, given) -> told(lines) to given }, "slow: $r")
                    for ((text, expected) in listOf("Segmentation fault" to r.rubbish, "" to r.rubbish, "[]" to r.other, "null" to r.other)) { home.hc(text); assertEquals(expected, told(home.run(r.command)), "「$text」: $r") }
                    home.hc(refusal, code = 1)
                    assertEquals(r.refused, told(home.run(r.command)), "refused: $r")
                    // With an exit code it is no record, whatever stands there.
                    for (text in listOf("Segmentation fault", record(r.program, pid))) { home.hc(text, code = 139); assertEquals(r.rubbish, told(home.run(r.command)), "failed with 「$text」: $r") }
                    home.refuses()
                    assertEquals(r.refused, told(home.run(r.command)), "refused on stderr: $r")
                    // It says that all went well, and nothing else.
                    home.refuses(code = 0)
                    assertEquals(r.rubbish, told(home.run(r.command)), "nothing but a word on stderr: $r")
                    File(home.dir, ".local/bin/hc").delete()
                    assertEquals(r.missing, told(home.run(r.command.quietly())), "no hc: $r")
                }
            }
        }
    }

    @Test
    fun `a conversation with an hc that really hangs - unavailable after 5 s, as the app asks for it and by the helper's path`() {
        if (!FakeHome.available) return
        sideBySide {
            for ((agent, command) in listOf("codex" to CodexTranscript.page("t5", null, -1), "agy" to AgyTranscript.page("t5", null, -1), "claude" to TranscriptCommands.resolve("t5"))) {
                val file = File(CodexTranscript::class.java.getResource("$agent.py")!!.toURI())
                for (way in listOf(command) + listOf("python3 $file page t5 - -1 -1").filter { agent != "claude" }) add {
                    val home = FakeHome().apply { recordingHc(mapOf("get" to """{"state":"live","foreground":{"name":"$agent","pid":1}}"""), slow = mapOf("get" to listOf(20.0))) }
                    val began = System.nanoTime()
                    assertEquals(listOf("""{"state":"unavailable"}"""), home.run(way), agent)
                    assertTrue((System.nanoTime() - began) / 1e9 in 5.0..15.0, agent)
                }
            }
        }
    }

    @Test
    fun `linking a Codex conversation - each of its calls has 5 s, and a slow one ends it`() {
        if (!FakeHome.available) return
        val codex = "01234567-89ab-7cde-8f01-23456789abcd"
        val page = "  >_ Session status     v0.179.0\n\n  Session:   $codex\n\n  ←/→ tabs · esc close"
        /** [screens]: what stands there first, once words are typed there those, and after each further key the next. [odd] = hc has no answer to the first look
         *  after a key. [last] = its last word on who is in front. */
        fun link(vararg screens: String, slow: String = "none", last: String? = null, odd: Boolean = false) = FakeHome().run {
            file(".codex/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$codex.jsonl", """{"type":"session_meta","payload":{"id":"$codex","source":"cli"}}""" + "\n")
            holding(emptyList()) { pid ->
                fun get(labels: String) = """{"state":"live","foreground":{"name":"codex","pid":$pid},"status":{"state":"idle"},"labels":{$labels}}"""
                fun read(text: String) = "{\"text\":${JsonPrimitive(text)}}"
                val linked = get("\"sct.codex-thread\":\"$pid-${FakeHome.startTime(pid)}:$codex\"")
                val written = screens.first().replace("Ask Codex to do anything", "/status").takeIf { it != screens.first() }
                recordingHc(mapOf("get" to get(""), "read" to read(screens.first())), later = mapOf("get" to List(4) { linked } + (last ?: linked)),
                    afterKeys = mapOf("read" to (listOfNotNull(written) + screens.drop(1)).map(::read)), late = if (odd) 1 else 0, meanwhile = if (odd) mapOf("read" to "Segmentation fault") else emptyMap())
                slow(CodexTranscript.link("t5"), slow).let { (lines, given) -> told(lines) to given.map { named(it.removeSuffix(" 5")) }.fold(listOf<String>()) { all, call -> if (call == "read redraw" && all.lastOrNull() == call) all else all + call } }
            }
        }
        val failed = "codex-link-failed"
        val idle = "› Ask Codex to do anything"
        val look = listOf("read", "get")
        val key = look + "keys"
        val keyed = key + "read redraw"
        val begins = listOf("get", "connect") + look
        val keeps = look + listOf("get", "label", "get")
        sideBySide {
            add { assertEquals("ok" to begins + keeps + look + keyed, link(page, idle)) }
            // Once a look at it is slow the page stays open.
            add { assertEquals(failed to listOf("get", "connect", "read"), link(page, slow = "read")) }
            add { assertEquals(failed to begins + look + listOf("get", "label") + look + keyed, link(page, idle, slow = "label")) }
            // The Enter that opens it may have arrived all the same: then it is closed again too.
            add { assertEquals(failed to begins + keyed + look + key + look + key, link(idle, page, idle, slow = "keys 2")) }
            add { assertEquals(failed to begins + key + List(20) { look }.flatten(), link(idle, slow = "keys"), "of the words nobody knows whether they are in: no Enter") }
            // While it opens one look without an answer is followed by the next. But not a slow one: twenty of these would be a minute and a half.
            add { assertEquals("ok" to begins + keyed + look + keyed + keeps + look + keyed, link(idle, page, idle, odd = true)) }
            add { assertEquals(failed to begins + keyed + listOf("read", "read"), link(idle, page, slow = "read 4")) }
            // It is linked, and who is in front by now nobody knows: no key goes there, and linked it stays.
            add { assertEquals("ok" to begins + keeps + List(20) { look }.flatten(), link(page, last = "Segmentation fault")) }
        }
    }
}
