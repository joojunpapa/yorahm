package com.yorahm.core.system

import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.StreamState
import com.yorahm.core.system.TestSystems.noted
import com.yorahm.core.system.TestSystems.small
import com.yorahm.core.transcript.FakeHome
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/** Which session systems there are: on the phone, and on a machine, by the very command that asks it (system/here.py). */
class SessionSystemsTest {
    private val systems = SessionSystems(listOf(HcSystem, small, noted))

    @Test
    fun `a terminal's system is the one with its letter, and there is none for a name that is none`() {
        val names = mapOf<String, SessionSystem?>(
            "t5" to HcSystem, "t1m" to HcSystem, "7" to HcSystem, "a_b.c" to HcSystem, "s.1" to small, "n.term_66346a82108602" to noted,
            "h.term_1" to null, "S.1" to null, "s.1;reboot" to null, ".s" to null, "" to null, "s." + "1".repeat(31) to null, "desk/t5" to null,
        )
        assertEquals(names, names.mapValues { systems.find(it.key) })
        for ((name, system) in names) if (system == null) assertFailsWith<IllegalArgumentException>(name) { systems.terminal(name) } else assertEquals(name to system, systems.terminal(name).let { "$it" to it.system })
        assertEquals(listOf(HcSystem, null), listOf("t5", "s.1").map(SessionSystems.KNOWN::find))
        // Two with one letter could not be told apart, nor two with one name.
        for (other in listOf(ListedSystem("other", "", small.adapter), ListedSystem("hc", "x", small.adapter))) assertFailsWith<IllegalArgumentException> { SessionSystems(listOf(HcSystem, other)) }
        assertFailsWith<IllegalArgumentException> { SessionSystems(emptyList()) }
    }

    @Test
    fun `an answer names those that are there, silent or not, and whatever else comes is none`() {
        fun found(vararg systems: String) = this.systems.found("""{"systems":[${systems.joinToString(",")}]}""")
        val (hc, other) = """{"system":"hc","version":"0.1.21","running":true}""" to """{"system":"noted","running":false}"""
        // The line of the contract, as it stands there.
        assertEquals(listOf<SessionSystem>(HcSystem), systems.found("""{"systems": [{"system": "hc", "version": "0.1.21", "running": true}, {"system": "herdr", "no_answer": "timeout"}]}"""))
        assertEquals(listOf(HcSystem, noted), found(other, hc), "in the phone's order, whichever answers first")
        assertEquals(listOf<SessionSystem>(small), found("""{"system":"small","no_answer":"timeout"}"""))
        assertEquals(emptyList(), found())
        for (none in listOf("", "Welcome to desk", "[]", "7", "{}", """{"systems":null}""", """{"systems":{"system":"hc"}}""", """{"systems":["hc"]}""", """{"systems":[{"version":"1"}]}""", """{"systems":[{"system":7}]}""", """{"systems":[{"system":"hc"}"""))
            assertEquals(null, systems.found(none), none)
    }

    @Test
    fun `a machine says which it has - not those that are missing, but those that are silent, broken or off`() {
        if (!FakeHome.available) return
        val phone = SessionSystems(listOf(HcSystem, small))
        assertEquals("""{"systems":[]}""", FakeHome().run(phone.here).single())
        fun home(vararg files: Pair<String, String>) = FakeHome().apply { files.forEach { (name, text) -> file(name, text) } }
        fun hc(says: String) = arrayOf(".local/bin/hc" to "#!/bin/sh\n$says\n").let { files -> { home(*files).apply { File(dir, ".local/bin/hc").setExecutable(true) } } }
        assertEquals("""{"systems":[{"version":"0.1.23","running":true,"system":"hc"}]}""", hc("[ \$1 = --version ] && echo 'hc 0.1.23 (abc)'")().run(phone.here).single())
        assertEquals("""{"systems":[{"system":"hc","no_answer":"output"}]}""", hc("exit 1")().run(phone.here).single(), "its program is there and broken")
        assertEquals(listOf("""{"systems":[{"system":"hc","no_answer":"timeout"}]}""") to listOf("--version 5"), hc("sleep 60")().slow(phone.here))
        assertEquals("""{"systems":[{"running":false,"system":"small"}]}""", home(".small/keeper" to "").run(phone.here).single(), "installed, and off")
        assertEquals("""{"systems":[]}""", home(".small/something" to "").run(phone.here).single(), "only its folder is left")

        // All three, of which one has a fault in its adapter: it takes none of the others along.
        val all = hc("echo hc 0.1.21")().apply { file(".small/keeper", ""); file("here.json", "[1") }
        val said = all.run(systems.here).single()
        assertEquals(listOf(HcSystem, small, noted), systems.found(said))
        assertTrue("""{"system":"noted","no_answer":"JSONDecodeError"}""" in said, said)
    }

    @Test
    fun `nobody waits for a silent one before he is asked`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        // Each has an answer only once the other one has been asked.
        home.program("hc", "#!/bin/sh\ntouch ~/hc-asked\nfor i in $(seq 40); do grep -qs here ~/asked.txt && exec echo hc 0.1.21; sleep 0.1; done\n")
        home.run("mkfifo ~/here.json; (for i in $(seq 100); do [ -e ~/hc-asked ] && break; sleep 0.1; done; [ -e ~/hc-asked ] && echo '{\"running\":true}' > ~/here.json || echo no > ~/here.json) > /dev/null 2>&1 &")
        assertEquals("""{"systems":[{"version":"0.1.21","running":true,"system":"hc"},{"running":true,"system":"noted"}]}""", home.run(systems.here).single())
    }

    // ── the stream that is made for those that have none ─────────────────────────────────────────────────────

    /** The phone, with the app open or closed, as it hears the stream of [noted] on this machine. */
    private inner class Phone(home: FakeHome, back: Boolean = false) {
        private val process = home.start(if (back) noted.background(includeWorking = true) else noted.full)
        private val lines = LinkedBlockingQueue<String>()
        var state = StreamState("desk", from = noted)

        init { thread(isDaemon = true) { runCatching { process.inputStream.bufferedReader().forEachLine(lines::put) } } }

        fun hears(): HcMessage = noted.parse(lines.poll(15, TimeUnit.SECONDS) ?: fail("it says nothing")).also { state = state.apply(it, 0) }
        fun goes() { process.outputStream.close() }
        fun over(withinSeconds: Long) = process.waitFor(withinSeconds, TimeUnit.SECONDS)
    }

    private fun told(id: Int, state: String, turn: Int = 1, title: String = "") = """{"address":"n.$id","state":"live","title":"$title","status":{"app":"claude-code","state":"$state"},"turn":$turn}"""
    private fun FakeHome.has(vararg sessions: String) { file("list.new", """{"terminals":[${sessions.joinToString(",")}]}""").renameTo(File(dir, "list.json")) }

    @Test
    fun `its sessions are told as they change, in words that the phone reads, until the phone has gone`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply { file("here.json", """{"running":true,"version":"7"}"""); has(told(1, "working"), told(2, "idle")) }
        val (open, closed) = Phone(home) to Phone(home, back = true)
        for (phone in listOf(open, closed)) {
            assertEquals(SystemInfo("noted", "7", setOf("read", "type", "start", "kill", "remove", "label"), running = true), (phone.hears() as HcMessage.Listed).system)
            assertEquals(mapOf("desk/n.1" to DisplayState.WORKING, "desk/n.2" to DisplayState.IDLE), phone.state.sessions.mapValues { it.value.state })
        }
        home.has(told(1, "working", title = "한글도 된다"), told(2, "idle"))
        assertEquals("desk/n.1 한글도 된다", open.run { hears(); state.sessions.getValue("desk/n.1").run { "$address $title" } })
        home.has(told(1, "done", turn = 2))
        open.hears(); open.hears()
        // To the one in a pocket the title was no news.
        closed.hears(); closed.hears()
        for (phone in listOf(open, closed)) assertEquals(mapOf("desk/n.1" to DisplayState.DONE) to 0, phone.state.sessions.mapValues { it.value.state } to phone.state.skippedLines)
        for (phone in listOf(open, closed)) phone.goes()
        for (phone in listOf(open, closed)) assertTrue(phone.over(withinSeconds = 2), "it goes on without anybody who listens")
    }

    /** Until the stream has looked at them [times] more: what it says nothing of leaves no other trace. */
    private fun FakeHome.looks(times: Int) {
        fun looks() = File(dir, "asked.txt").readLines().count { it == "list" }
        val (from, began) = looks() to System.nanoTime()
        while (looks() < from + times) { if (System.nanoTime() - began > 30_000_000_000) fail("it looks no more"); Thread.sleep(20) }
    }

    @Test
    fun `it is looked at once a second - a change is heard of soon, and the machine is left alone meanwhile`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply { file("here.json", """{"running":true}"""); has(told(1, "working")) }
        val phone = Phone(home)
        phone.hears()
        val began = System.nanoTime()
        home.has(told(1, "done", turn = 2))
        phone.hears()
        home.looks(2)
        val seconds = (System.nanoTime() - began) / 1e9
        assertEquals(DisplayState.DONE, phone.state.sessions.getValue("desk/n.1").state)
        assertTrue(seconds in 2.0..9.0, "three looks in $seconds s")
        phone.goes()
    }

    @Test
    fun `with the app closed a state is not told again when nobody has known it for a while in between`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply { file("here.json", """{"running":true}"""); has(told(1, "done"), told(2, "blocked")) }
        val phone = Phone(home, back = true)
        phone.hears()
        for ((one, other) in listOf("unknown" to "unknown", "background" to "blocked")) { home.has(told(1, one), told(2, other)); home.looks(1) }
        // So the next thing that it hears of is the next that is new.
        home.has(told(1, "done"), told(2, "blocked", turn = 2))
        phone.hears()
        assertEquals(listOf<Long?>(1, 2), listOf("desk/n.1", "desk/n.2").map { phone.state.sessions.getValue(it).turn })
        assertEquals(DisplayState.DONE to DisplayState.BLOCKED, phone.state.sessions.run { getValue("desk/n.1").state to getValue("desk/n.2").state })
        phone.goes()
    }

    @Test
    fun `one that begins to run just as it is asked is told with all its sessions, and none of them comes as news`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply { has() }
        home.run("mkfifo ~/here.json")
        val phone = Phone(home)
        // Whoever writes into this waits until somebody asks, and by then the empty list has been read.
        File(home.dir, "here.json").outputStream().use { home.has(told(1, "blocked")); it.write("""{"running":true}""".toByteArray()) }
        phone.hears()
        assertEquals(mapOf("desk/n.1" to DisplayState.BLOCKED), phone.state.sessions.mapValues { it.value.state })
        phone.goes()
    }

    @Test
    fun `it ends with the phone also while the system is silent`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply { file("here.json", """{"running":true}"""); has(told(1, "working")) }
        val phone = Phone(home)
        phone.hears()
        home.run("mkfifo ~/list.new; mv ~/list.new ~/list.json") // whoever opens this to read waits
        assertTrue(!phone.over(withinSeconds = 2), "it waits for an answer")
        phone.goes()
        assertTrue(phone.over(withinSeconds = 2))
    }
}
