package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.LaunchTicket
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import com.yorahm.core.system.Can.END
import com.yorahm.core.system.Can.KEYS
import com.yorahm.core.system.Can.LABEL
import com.yorahm.core.system.Can.READ
import com.yorahm.core.system.Can.REMOVE
import com.yorahm.core.system.Can.WORDS
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.Prompt
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.Base64
import java.util.zip.InflaterInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the phone does to sessions ([SessionControl]) on a machine with several session systems: each is asked for its own, and by its own ways (D264). */
@OptIn(ExperimentalCoroutinesApi::class)
class SeveralSystemsTest {
    /** One that the phone can only look at, and one that it types in. */
    private val shown = WholeRecords("shown", "s")
    private val typed = WholeRecords("typed", "t", types = true)
    private val systems = SessionSystems(listOf(HcSystem, shown, typed))
    private val desk = FakeSsh().Conn("desk").apply { reply = { """{"sct":"done","ok":true,"address":"t1z","text":"$","dialog":"$id","menu":true,"files":[]}""" } }
    private val id get() = "0123456789abcdef.fedcba9876543210"

    private fun TestScope.control(startsIn: SessionSystem? = null, state: WatchState = WatchState(known = systems)) =
        SessionControl({ host -> desk.takeIf { host == "desk" } }, testScheduler.timeSource, { startsIn }, systems, { state })

    /** What stands behind the script. */
    private fun words(command: String) = command.substringAfter(packed(command) + " ").substringBefore("; kill 0")
    private fun packed(command: String) = command.split(' ').first { it.length > 1000 }

    /** Whose files a command goes out with. */
    private fun whose(command: String): List<String> {
        val script = InflaterInputStream(Base64.getDecoder().decode(packed(command)).inputStream()).readBytes().decodeToString()
        return mapOf("hc" to ".local/bin/hc", "other" to "class Other(System)", "types" to "class Types").filterValues { it in script }.keys.toList()
    }

    /** Everything that somebody can do to one session, by its name here; the second value: it types something. */
    private fun SessionControl.everything(at: String): List<Triple<String, Boolean, suspend () -> Any?>> {
        val (question, request) = Prompt.Question(7, "Which?") to Prompt.Request(7, id, Prompt.Request.Act.RUN, "ls")
        val launch = LaunchTicket.of("codex", 0)!!
        return listOf(
            Triple("screen", false) { screen(at) }, Triple("agentScreen", false) { agentScreen(at) }, Triple("claudeScreen", false) { claudeScreen(at) }, Triple("menuOnScreen", false) { menuOnScreen(at) },
            Triple("codexPage", false) { codexPage(at, null, -1) }, Triple("agyPage", false) { agyPage(at, null, -1) }, Triple("lastAnswer", false) { lastAnswer(at, null) },
            Triple("send", true) { send(at, "hello") }, Triple("sendFiles", true) { sendFiles(at, listOf("/h/a.jpg"), "") }, Triple("command", true) { command(at, "/compact") },
            Triple("keys", true) { keys(at, listOf("esc")) }, Triple("menuKey", true) { menuKey(at, id, "down") }, Triple("stop", true) { stop(at, 3) },
            Triple("kill", true) { kill(at, alsoRemove = true) }, Triple("rm", true) { rm(at) }, Triple("startup", true) { startup(at, launch) }, Triple("restart", true) { restart(at, launch, launch) },
            Triple("permit", true) { permit(at, Prompt.Permission(7, "Bash: x"), allow = true) }, Triple("choose", true) { choose(at, question, id, "1", null) },
            Triple("answer", true) { answer(at, question, id, "esc") }, Triple("answerText", true) { answerText(at, question, id, "3", "teal") },
            Triple("codexAnswer", true) { codexAnswer(at, request, allow = true) }, Triple("codexPick", true) { codexPick(at, "Select Model and Effort", "GPT-6") },
            Triple("codexKeys", true) { codexKeys(at, id, listOf("down")) }, Triple("codexCommand", true) { codexCommand(at, "/model") }, Triple("link", true) { linkCodexConversation(at) },
            Triple("agyAnswer", true) { agyAnswer(at, request, allow = true) }, Triple("agyKeys", true) { agyKeys(at, id, listOf("down")) },
        )
    }

    @Test
    fun `whatever is done to a session goes out with the files of its own system - and nothing is typed where the phone cannot yet`() = runTest {
        val control = control()
        for ((at, files) in listOf("desk/t5" to listOf("hc"), "desk/s.5" to listOf("other"), "desk/t.5" to listOf("other", "types"))) {
            for ((name, types, act) in control.everything(at)) {
                desk.execs.clear()
                val came = act()
                if (types && at == "desk/s.5") {
                    assertEquals(emptyList(), desk.execs, "$name: $at")
                    assertEquals("cannot", (came as com.yorahm.core.hc.ActionResult).why, "$name: $at")
                } else {
                    assertEquals(files, whose(desk.execs.single()).let { found -> if (types || at != "desk/t.5") found else found + "types" }, "$name: $at")
                    assertEquals(at.substringAfter('/'), words(desk.execs.single()).split(' ')[1], "$name: $at")
                }
            }
        }
    }

    /** What has to be possible with a session for each of [everything]; without a word here nothing beside telling of it. */
    private val takes = mapOf(
        "screen" to setOf(READ), "agentScreen" to setOf(READ), "claudeScreen" to setOf(READ), "menuOnScreen" to setOf(READ), "startup" to setOf(READ),
        "send" to setOf(WORDS), "sendFiles" to setOf(WORDS), "command" to setOf(WORDS), "codexCommand" to setOf(WORDS), "restart" to setOf(WORDS, KEYS), "answerText" to setOf(WORDS, KEYS),
        "keys" to setOf(KEYS), "menuKey" to setOf(KEYS), "stop" to setOf(KEYS), "permit" to setOf(KEYS), "choose" to setOf(KEYS), "answer" to setOf(KEYS),
        "codexAnswer" to setOf(KEYS), "codexPick" to setOf(KEYS), "codexKeys" to setOf(KEYS), "agyAnswer" to setOf(KEYS), "agyKeys" to setOf(KEYS),
        "kill" to setOf(END), "rm" to setOf(REMOVE), "link" to setOf(LABEL, WORDS, KEYS),
    )

    @Test
    fun `what cannot be done with a session is not asked of its machine, whatever a screen still offers`() = runTest {
        for (at in listOf("desk/t.5", "desk/t5")) for (missing in Can.entries) {
            val control = control(state = WatchState(known = systems, sessions = mapOf(at to Session(at, can = Can.ALL - missing))))
            for ((name, _, act) in control.everything(at)) {
                desk.execs.clear()
                val came = act()
                if (missing in takes[name].orEmpty()) {
                    assertEquals(emptyList(), desk.execs, "$name without $missing")
                    if (came is ActionResult) assertEquals(false to "cannot", came.ok to came.why, "$name without $missing") else assertEquals(null, came, "$name without $missing")
                } else assertEquals(1, desk.execs.size, "$name without $missing")
            }
        }
        assertEquals(takes.keys, control().everything("desk/t.5").map { it.first }.toSet() - setOf("codexPage", "agyPage", "lastAnswer"), "each is in the table")
    }

    @Test
    fun `one that leaves the list by itself is not asked to be taken off it`() = runTest {
        for ((can, also) in listOf(Can.ALL to "1", Can.ALL - REMOVE to "0")) {
            val control = control(state = WatchState(known = systems, sessions = mapOf("desk/t.5" to Session("desk/t.5", can = can))))
            desk.execs.clear()
            control.kill("desk/t.5", alsoRemove = true); control.kill("desk/t.5", alsoRemove = false)
            assertEquals(listOf("kill t.5 $also", "kill t.5 0"), desk.execs.map(::words))
        }
    }

    @Test
    fun `what the window for ending it has offered is done, though the session has gone on since - and where it offered nothing no machine is asked`() = runTest {
        for (alive in listOf(true, false)) {
            val control = control(state = WatchState(known = systems, sessions = mapOf("desk/t.5" to Session("desk/t.5", alive = alive))))
            desk.execs.clear()
            for (entry in EndRule.Entry.entries) for (also in listOf(true, false)) assertEquals("cannot".takeIf { !entry.offered }, control.end("desk/t.5", entry, also).why, "$entry")
            assertEquals(listOf("kill t.5 1", "kill t.5 0", "rm t.5", "rm t.5"), desk.execs.map(::words))
        }
    }

    @Test
    fun `no step on the way to another model is taken where one of them cannot be`() = runTest {
        for (missing in listOf(READ, WORDS)) {
            val control = control(state = WatchState(known = systems, sessions = mapOf("desk/t.5" to Session("desk/t.5", can = Can.allowed(Can.ALL - missing)))))
            desk.execs.clear()
            for (act in listOf<suspend () -> ActionResult>({ control.setModel("desk/t.5", "Opus", "Opus") }, { control.setEffort("desk/t.5", "high") })) assertEquals("cannot", act().why, "$missing")
            if (missing == READ) assertEquals("cannot", control.confirmSwitch("desk/t.5", "Opus", yes = true).why)
            assertEquals(setOf("read t.5").takeIf { missing == WORDS }.orEmpty(), desk.execs.map(::words).toSet(), "$missing")
        }
    }

    @Test
    fun `a menu for the model or the effort is not opened where the phone cannot type`() = runTest {
        val control = control()
        for (ask in listOf<suspend () -> Any?>({ control.models("desk/s.5") }, { control.agyModelMenu("desk/s.5") })) assertEquals(null, ask())
        for (ask in listOf<suspend () -> com.yorahm.core.hc.ActionResult>({ control.setModel("desk/s.5", "Opus", "Opus") }, { control.setEffort("desk/s.5", "high") }, { control.setAgyModel("desk/s.5", "x") }, { control.setAgyEffort("desk/s.5", "low") }))
            assertEquals("cannot", ask().why)
        assertEquals(setOf(listOf("other") to "read s.5"), desk.execs.map { whose(it) to words(it) }.toSet(), "looked at, and nothing else")
    }

    @Test
    fun `a new session goes to the system that the machine has, and to none where it has none or the phone cannot start one there`() = runTest {
        suspend fun new(system: SessionSystem?) = control(system).create("desk", "MyApp", null, "claude").also { r -> assertEquals(r.ok, desk.execs.isNotEmpty()) }
        desk.reply = { """{"sct":"done","ok":true,"address":"t.1z"}""" }
        assertEquals("desk/t.1z", new(typed).address)
        assertEquals(listOf("other", "types"), whose(desk.execs.single()))
        desk.execs.clear()
        assertEquals("cannot", new(shown).why)
        assertEquals("no-system", new(null).why)
        // Its form asks where the sessions of that same system work.
        assertEquals(true, control(shown).folders("desk", emptyList()) != null)
        assertEquals(listOf("other"), whose(desk.execs.single()))
        assertEquals(null, control(null).folders("desk", emptyList()))
        assertEquals(1, desk.execs.size)
    }

    @Test
    fun `none is begun on a machine of which it is known that none can be`() = runTest {
        for ((can, now, why) in listOf(
            Triple(Can.ALL - Can.START, SystemState.THERE, "cannot"), Triple(Can.ALL, SystemState.NOT_RUNNING, "not_running"), Triple(Can.ALL, SystemState.SILENT, null), Triple(Can.ALL, SystemState.THERE, null),
        )) {
            desk.execs.clear()
            val state = WatchState(known = systems, systems = mapOf("desk" to mapOf("typed" to now)), systemsCan = mapOf("desk" to mapOf("typed" to can)))
            assertEquals(why, control(typed, state).create("desk", "MyApp", null, "claude").why)
            assertEquals(if (why == null) 1 else 0, desk.execs.size, "$why")
        }
        desk.execs.clear()
        assertEquals("no-system", control(typed, WatchState(systemsCan = mapOf("desk" to emptyMap()))).create("desk", "MyApp", null, "claude").why, "it has gone since")
        assertEquals(emptyList(), desk.execs)
    }

    @Test
    fun `the name of a new session is only taken where it is one, and of the system that it was started in`() = runTest {
        for ((system, said, taken) in listOf(
            Triple(HcSystem, "t1z", true), Triple(typed, "t.1z", true),
            // From here on it would go into commands: a machine that means harm could stop the app, or have another one's session shown.
            Triple(HcSystem, "t1;reboot", false), Triple(HcSystem, "server/t1", false), Triple(HcSystem, "s.1", false), Triple(HcSystem, "x.1", false), Triple(HcSystem, "", false), Triple(typed, "t1z", false),
        )) {
            desk.reply = { """{"sct":"done","ok":true,"address":"$said"}""" }
            val r = control(system).create("desk", "MyApp", null, "claude")
            assertEquals(true to ("desk/$said".takeIf { taken }), r.ok to r.address, "${system.name}: $said")
        }
    }

    // ── what is left of the accounts' limits ─────────────────────────────────────────────────────────────────

    private fun codex(profiles: String, terminals: String = "{}", recent: String = "{}") = """{"defaultProfile":"p","profiles":$profiles,"terminals":$terminals,"recent":$recent}"""

    @Test
    fun `the accounts are asked for of each system apart, and stand together`() = runTest {
        val control = control()
        // Both ask the usual account, p, and one of them gets an answer.
        for ((first, second) in listOf("retry" to "ready", "ready" to "retry")) {
            desk.streams.clear()
            val asked = async { control.codexUsage("desk", listOf("s.1", "t5", "s.2", "t6")) }
            runCurrent()
            val (one, other) = desk.streams
            assertEquals(listOf(listOf("other"), listOf("hc")), listOf(whose(one.command), whose(other.command)))
            assertEquals(listOf("account_usage s.1 s.2", "account_usage t5 t6"), desk.streams.map { words(it.command) })
            one.say(codex("""{"p":{"status":"$first"},"q":{"status":"ready"}}""", """{"s.1":"p","s.2":"q"}"""))
            advanceTimeBy(5_000)
            other.say(codex("""{"p":{"status":"$second"}}""", """{"t5":"p"}""", """{"t6":{"limits":[]}}"""))
            val both = asked.await()!!
            assertEquals(mapOf("p" to "ready", "q" to "ready"), both.profiles.mapValues { it.value.status })
            assertEquals(Triple(mapOf("s.1" to "p", "s.2" to "q", "t5" to "p"), setOf("t6"), false), Triple(both.terminals, both.recent.keys, both.retryable))

            desk.streams.clear()
            val agy = async { control.agyUsage("desk", listOf("s.1", "t5")) }
            runCurrent()
            for ((stream, said) in desk.streams.zip(listOf(first to "s.1", second to "t5"))) stream.say(codex("""{"p":{"status":"${said.first}"}}""", """{"${said.second}":"p"}"""))
            assertEquals("ready" to mapOf("s.1" to "p", "t5" to "p"), agy.await()!!.run { profiles.getValue("p").status to terminals })
        }
    }

    @Test
    fun `without an answer from one of them there is none, and without a session no system is asked`() = runTest {
        val control = control()
        for (ask in listOf<suspend (List<String>) -> Any?>({ control.codexUsage("desk", it) }, { control.agyUsage("desk", it) })) {
            desk.streams.clear()
            val asked = async { ask(listOf("t5", "s.1")) }
            runCurrent()
            desk.streams.first().say(codex("""{"p":{"status":"ready"}}"""))
            val from = testScheduler.currentTime
            assertEquals(null, asked.await(), "half of it would pass for all there is")
            assertTrue(testScheduler.currentTime - from in 17_000L..20_000L, "both at the same time")
            desk.streams.clear()
            val usual = async { ask(emptyList()) }
            runCurrent()
            assertEquals(emptyList(), whose(desk.streams.single().command))
            desk.streams.single().say(codex("""{"p":{"status":"ready"}}"""))
            assertEquals(listOf("p"), when (val it = usual.await()) { is CodexTranscript.AccountUsageBatch -> it.profiles.keys.toList(); is AgyTranscript.AccountUsageBatch -> it.profiles.keys.toList(); else -> null })
        }
    }
}
