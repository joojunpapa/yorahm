package com.yorahm.watch

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState.BLOCKED
import com.yorahm.core.state.DisplayState.DONE
import com.yorahm.core.state.DisplayState.WORKING
import com.yorahm.core.system.SessionSystems
import com.yorahm.watch.SystemState.NOT_RUNNING
import com.yorahm.watch.SystemState.SILENT
import com.yorahm.watch.SystemState.THERE
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A machine with several session systems: a stream for each, all over one connection, and none of them costs the others anything (D264). */
@OptIn(ExperimentalCoroutinesApi::class)
class MachineStreamsTest {
    private val herdr = WholeRecords("herdr", "h")
    private val own = WholeRecords("yorahm", "y")
    private val both = listOf(HcSystem, herdr)

    /** desk has hc and another system, server hc alone unless a test says otherwise. */
    private inner class Rig(private val scope: TestScope, mode: Mode = Mode.FOREGROUND, background: String = "server", systems: Map<String, List<SessionSystem>> = mapOf("desk" to both)) {
        private val known = SessionSystems(listOf(HcSystem, herdr, own))
        val config = WatchConfig(FakeSsh.hosts.take(2), background)
        val ssh = FakeSsh(known).apply { systems.forEach { (host, all) -> has[host] = FakeSsh.there(*all.toTypedArray()) } }
        var asClockIsRead: () -> Unit = {}
        val sup = Supervisor(
            ssh, FakeSsh.credentials, config, scope.backgroundScope, clock = { asClockIsRead(); scope.testScheduler.currentTime },
            systems = known,
        )
        private val alerts = mutableListOf<Alert>()
        private val listening = scope.backgroundScope.launch { sup.alerts.collect { alerts += it } }

        init { sup.start(mode); scope.runCurrent() }

        fun command(system: SessionSystem) = if (sup.state.value.mode == Mode.FOREGROUND) system.full else system.background(includeWorking = true)
        fun stream(system: SessionSystem, host: String = "desk") = ssh.stream(host, command(system))
        fun says(system: SessionSystem, vararg lines: String, host: String = "desk") { stream(system, host).say(*lines); scope.runCurrent() }

        /** How many streams there have been on the machine's connection. */
        fun begun(system: SessionSystem, host: String = "desk") = ssh.live.getValue(host).streams.count { it.command == command(system) }
        fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }
        fun mode(mode: Mode) { scope.backgroundScope.launch { sup.setMode(mode) }; scope.runCurrent() }

        val state get() = sup.state.value
        val sessions get() = state.sessions.mapValues { it.value.state }
        val link get() = state.links["desk"]
        val desk get() = state.systems["desk"].orEmpty()

        /** What went over the connection beside the streams. */
        val asked get() = ssh.live.getValue("desk").execs

        /** Since the last look. */
        fun rang() = alerts.map { "${it.address} ${it.state} ${it.turn}" }.also { alerts.clear() }
        fun end() { sup.stop(); listening.cancel(); scope.runCurrent() }
    }

    private fun hc(vararg terminals: String, seq: Long = 1) = Hc.snapshot(seq, *terminals)
    private val words = AppStrings.notificationWords("values")

    // ── one list ─────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `each system has a stream of its own over the one connection, and all their sessions stand in one list`() = runTest {
        val r = Rig(this)
        assertEquals(listOf(HcSystem.full, herdr.full), r.ssh.live.getValue("desk").streams.map { it.command })
        assertEquals(listOf(emptyMap(), mapOf("desk" to Link.UP, "server" to Link.UP), emptyMap<String, Any>()), listOf(r.sessions, r.state.links, r.state.systems), "nobody has said a word yet")
        r.says(herdr, herdr.list(herdr.record("h.a", "done", 5), herdr.record("h.b", "working", 1)))
        assertEquals(mapOf("herdr" to THERE), r.desk, "hc may take its time")
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        assertEquals(mapOf("desk/h.a" to DONE, "desk/h.b" to WORKING, "desk/t4" to WORKING), r.sessions)
        assertEquals(mapOf("hc" to THERE, "herdr" to THERE), r.desk)
        r.says(HcSystem, hc(Hc.terminal("t1", "done"), Hc.terminal("desk/t4", "done"), Hc.terminal("desk/t5", "done")), host = "server")
        assertEquals(WORKING, r.sessions["desk/t4"], "what the machine tells itself comes before the word of another one")
        assertEquals(setOf("desk/h.a", "desk/h.b", "desk/t4", "desk/t5", "server/t1"), r.sessions.keys)
        r.says(herdr, herdr.removed("h.a"))
        r.says(HcSystem, Hc.removed(2, "t4"))
        assertEquals(setOf("desk/h.b", "desk/t4", "desk/t5", "server/t1"), r.sessions.keys, "only server still tells of t4")
        r.says(HcSystem, "garbage", Hc.status(3, "h.b", "blocked"))
        r.says(herdr, "garbage", herdr.session("t9", "blocked", 9), own.list(own.record("y.a", "blocked", 9)))
        assertEquals(setOf("desk/h.b", "desk/t4", "desk/t5", "server/t1") to WORKING, r.sessions.keys to r.sessions["desk/h.b"], "neither has a say about what is another's")
        assertEquals(mapOf("desk" to 5, "server" to 0), r.state.skippedLines)
        assertEquals(mapOf("desk" to 1, "server" to 1), r.ssh.connects)
    }

    @Test
    fun `one that does not run has no sessions, and is not silent`() = runTest {
        val r = Rig(this)
        r.says(herdr, herdr.list(running = false))
        assertEquals(mapOf("herdr" to NOT_RUNNING) to Link.UP, r.desk to r.link)
        r.says(herdr, herdr.list(herdr.record("h.a", "working", 1)))
        assertEquals(mapOf("herdr" to THERE) to setOf("desk/h.a"), r.desk to r.sessions.keys)
        r.says(herdr, herdr.list(running = false))
        assertEquals(mapOf("herdr" to NOT_RUNNING) to emptySet(), r.desk to r.sessions.keys)
        r.pass(3_600_000)
        assertEquals(1, r.begun(herdr), "its stream goes on")
    }

    // ── one ends ─────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `one ends or fails - its sessions leave the list, the others and the connection stay, and it is begun again`() = runTest {
        for (gone in both) for (how in listOf<(FakeSsh.Stream) -> Unit>({ it.ends() }, { it.fails() })) {
            val r = Rig(this)
            val stays = both.single { it != gone }
            val list = mapOf(HcSystem to hc(Hc.terminal("t4", "working")), herdr to herdr.list(herdr.record("h.a", "working", 1)))
            both.forEach { r.says(it, list.getValue(it)) }
            how(r.stream(gone)); runCurrent()
            assertEquals(setOf("desk/" + if (stays == herdr) "h.a" else "t4"), r.sessions.keys)
            assertEquals(mapOf(gone.name to SILENT, stays.name to THERE) to Link.UP, r.desk to r.link)
            r.pass(1_999)
            assertEquals(1 to 1, r.begun(gone) to r.begun(stays))
            r.pass(1)
            assertEquals(2 to 1, r.begun(gone) to r.begun(stays))
            assertEquals(SILENT, r.desk[gone.name], "it has not said a word yet")
            r.says(gone, "garbage")
            assertEquals(SILENT, r.desk[gone.name], "nor is this one")
            r.says(gone, list.getValue(gone))
            assertEquals(setOf("desk/h.a", "desk/t4") to mapOf("hc" to THERE, "herdr" to THERE), r.sessions.keys to r.desk)
            assertEquals(1, r.ssh.connects["desk"])
            assertEquals(emptyList(), r.asked, "whether the machine is still there is no question")
            r.end()
        }
    }

    @Test
    fun `each waits on its own, ever longer up to a minute and in a pocket up to five but for hc, and from the beginning once it has held`() = runTest {
        val r = Rig(this, background = "desk")
        fun waits(system: SessionSystem): Long {
            r.stream(system).ends()
            val (from, before) = testScheduler.currentTime to r.begun(system)
            while (r.begun(system) == before) r.pass(500)
            return (testScheduler.currentTime - from) / 1000
        }
        assertEquals(listOf(2L, 4, 8, 16, 32, 60, 60), List(7) { waits(herdr) })
        assertEquals(2, waits(HcSystem))
        r.pass(57_000)
        assertEquals(60, waits(herdr), "it has run for 59 seconds")
        r.pass(60_000)
        assertEquals(listOf(2L, 4), List(2) { waits(herdr) })
        assertEquals(1, r.ssh.connects["desk"])

        // Nobody looks while the app is closed, and each try costs packets. But hc's alerts are what people have the app for.
        r.mode(Mode.BACKGROUND)
        assertEquals(listOf(2L, 4, 8, 16, 32, 64, 128, 256, 300, 300), List(10) { waits(herdr) })
        assertEquals(listOf(2L, 4, 8, 16, 32, 60, 60), List(7) { waits(HcSystem) })
        for (somebody in listOf<() -> Unit>({ r.sup.retry(listOf("desk")) }, { r.sup.wake() }, { r.mode(Mode.FOREGROUND) })) {
            repeat(8) { waits(herdr) }
            r.stream(herdr).ends(); r.pass(3_000)
            assertEquals(SILENT, r.desk["herdr"])
            somebody(); runCurrent()
            assertTrue(r.stream(herdr).heard, "but at once when somebody asks, the phone wakes up or the app is opened")
        }
    }

    @Test
    fun `one that hangs keeps nobody waiting, whether it has ever said anything or not`() = runTest {
        val r = Rig(this)
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        for (minute in 1..3) {
            r.pass(60_000)
            r.says(HcSystem, Hc.status(1L + minute, "t4", if (minute % 2 == 1) "blocked" else "working"))
            assertEquals(mapOf("desk/t4" to if (minute % 2 == 1) BLOCKED else WORKING), r.sessions)
        }
        assertEquals(mapOf("hc" to THERE), r.desk)
        r.mode(Mode.BACKGROUND); r.mode(Mode.FOREGROUND)
        r.says(HcSystem, hc(Hc.terminal("t4", "done", turn = 9)))
        assertEquals(mapOf("desk/t4" to DONE), r.sessions)
    }

    // ── none is left ─────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `when none is left the machine is asked - one that answers counts as down until a system speaks, and keeps its connection`() = runTest {
        val r = Rig(this)
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        r.says(HcSystem, hc(Hc.terminal("desk/t4", "blocked")), host = "server")
        r.stream(herdr).ends(); r.pass(1_000)
        assertEquals(Link.UP to 0, r.link to r.asked.size)
        r.stream(HcSystem).ends(); runCurrent()
        assertEquals(listOf("true"), r.asked)
        assertEquals(listOf(Link.DOWN, mapOf("hc" to SILENT, "herdr" to SILENT), mapOf("desk/t4" to BLOCKED)), listOf(r.link, r.desk, r.sessions), "server still passes it on")
        r.pass(1_000)
        assertEquals(Triple(Link.DOWN, 2, 1), Triple(r.link, r.begun(herdr), r.begun(HcSystem)), "one is being tried")
        r.pass(1_000)
        assertEquals(2, r.begun(HcSystem))
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        assertEquals(mapOf("desk/t4" to WORKING) to Link.UP, r.sessions to r.link)
        assertEquals(1, r.ssh.connects["desk"])
    }

    @Test
    fun `a machine whose systems are all silent counts as down until one of them has said something - that one is being tried is no word of it`() = runTest {
        for (mode in Mode.entries) for (all in listOf(listOf(HcSystem), listOf(own), listOf(HcSystem, herdr, own))) {
            val r = Rig(this, mode, background = "desk", systems = mapOf("desk" to all))
            all.forEach { r.stream(it).ends() }; runCurrent()
            var tried = 0
            // A system has five seconds for its first word: for so long its stream goes on, and says nothing.
            repeat(600) { second ->
                r.pass(1_000)
                val heard = all.filter { r.stream(it).heard }
                if (heard.isNotEmpty()) tried++
                assertEquals(Triple(Link.DOWN, all.associate { it.name to SILENT }, emptyList<String>()), Triple(r.link, r.desk, r.state.silent("desk")), "$mode, ${all.map { it.name }}, second $second")
                assertEquals(listOf(LinkNote(Link.DOWN, listOf("desk"))), r.state.notes, "the machine is told of once, and nobody takes this for an empty list")
                assertEquals(mode == Mode.BACKGROUND, NotificationPlan.ongoing(r.state, r.config, Toggles(), words).warning != null)
                if (second % 5 == 4) heard.forEach { r.stream(it).ends() }
            }
            assertTrue(tried > 20, "it was tried all the time: $tried")
            r.sup.retry(listOf("desk")); runCurrent()
            val last = all.last()
            r.says(last, "garbage")
            assertEquals(Link.DOWN, r.link)
            r.says(last, if (last == own) own.list(own.record("y.a", "working", 1)) else hc(Hc.terminal("t4", "working")))
            assertEquals(Link.UP to 1, r.link to r.sessions.size)
            assertEquals(all - last, all.filter { it.name in r.state.silent("desk") }, "from here on each of the others is told of by itself")
            r.end()
        }
    }

    @Test
    fun `the last one that spoke is over while another is only being tried - the machine is down from then on`() = runTest {
        val r = Rig(this)
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        r.stream(herdr).ends(); r.pass(2_001)
        assertEquals(Triple(Link.UP, true, mapOf("hc" to THERE, "herdr" to SILENT)), Triple(r.link, r.stream(herdr).heard, r.desk))
        r.stream(HcSystem).ends(); runCurrent()
        assertEquals(Link.DOWN to listOf(LinkNote(Link.DOWN, listOf("desk"))), r.link to r.state.notes)
        r.says(herdr, herdr.list())
        assertEquals(Link.UP to listOf(LinkNote(Link.DOWN, listOf("desk"), "hc")), r.link to r.state.notes)
    }

    @Test
    fun `one is silent before the other has said its first word - that is told at once`() = runTest {
        val r = Rig(this)
        r.stream(HcSystem).ends(); runCurrent()
        assertEquals(Triple(Link.UP, mapOf("hc" to SILENT), listOf(LinkNote(Link.DOWN, listOf("desk"), "hc"))), Triple(r.link, r.desk, r.state.notes))
    }

    @Test
    fun `a tap while the machine is asked whether it still answers is not lost`() = runTest {
        for (ask in listOf<(Supervisor) -> Unit>({ it.retry(listOf("desk")) }, { it.wake() })) {
            val r = Rig(this, systems = emptyMap())
            repeat(5) { r.stream(HcSystem).ends(); r.pass(60_001) }
            r.ssh.live.getValue("desk").answerMs = 5_000
            val before = r.begun(HcSystem)
            r.stream(HcSystem).ends(); r.pass(1_000)
            ask(r.sup); runCurrent()
            assertEquals(before, r.begun(HcSystem), "it has not answered yet")
            r.pass(4_001)
            assertEquals(before + 1 to 1, r.begun(HcSystem) to r.ssh.connects["desk"], "and not a minute later")
            r.end()
        }
    }

    @Test
    fun `all are silent for hours, and one after the other is there - the connection has stayed`() = runTest {
        val r = Rig(this)
        repeat(200) { both.forEach { r.stream(it).ends() }; r.pass(60_001) }
        assertEquals(1, r.ssh.connects["desk"])
        r.says(herdr, herdr.list(herdr.record("h.a", "working", 1)))
        assertEquals(setOf("desk/h.a") to mapOf("hc" to SILENT, "herdr" to THERE), r.sessions.keys to r.desk)
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        assertEquals(setOf("desk/h.a", "desk/t4"), r.sessions.keys)
        assertEquals(1, r.ssh.connects["desk"])
    }

    @Test
    fun `one that says nothing when it is asked is dialled again after ten seconds, one whose connection breaks as soon as ever`() = runTest {
        val r = Rig(this)
        r.ssh.live.getValue("desk").answerMs = 3_600_000 // silence
        both.forEach { r.stream(it).ends() }; r.pass(11_999)
        assertEquals(1, r.ssh.connects["desk"])
        r.pass(2)
        assertEquals(2 to Link.UP, r.ssh.connects["desk"] to r.link)
        r.pass(60_000)
        r.stream(herdr).drop(); runCurrent()
        assertEquals(Link.DOWN to emptyMap<String, SystemState>(), r.link to r.desk)
        r.pass(2_001)
        assertEquals(Triple(3, 1, 1), Triple(r.ssh.connects["desk"], r.begun(HcSystem), r.begun(herdr)))
    }

    @Test
    fun `a machine that answers but lets no stream begin gets a new connection, unless one is still running`() = runTest {
        val r = Rig(this)
        r.ssh.live.getValue("desk").takesStreams = false
        r.stream(herdr).ends(); r.pass(600_000)
        assertEquals(1 to Link.UP, r.ssh.connects["desk"] to r.link, "hc goes on, and nothing may take it along")
        assertTrue(r.begun(herdr) > 10)
        val alone = Rig(this, systems = emptyMap())
        val desk = alone.ssh.live.getValue("desk")
        // Once may be a moment's want of room, however often that comes.
        for (then in listOf<(FakeSsh.Stream) -> Unit>({ it.ends() }, { it.say(hc()); runCurrent(); it.fails() }, { it.ends() })) {
            desk.takesStreams = false
            then(alone.stream(HcSystem)); alone.pass(2_001)
            assertEquals(1 to Link.DOWN, alone.ssh.connects["desk"] to alone.link)
            desk.takesStreams = true; alone.sup.wake(); runCurrent()
            alone.says(HcSystem, hc())
            assertEquals(1 to Link.UP, alone.ssh.connects["desk"] to alone.link)
        }
        desk.takesStreams = false
        alone.stream(HcSystem).ends(); alone.pass(5_999)
        assertEquals(1, alone.ssh.connects["desk"])
        alone.pass(2_001)
        assertEquals(2 to Link.UP, alone.ssh.connects["desk"] to alone.link, "twice in a row")
    }

    @Test
    fun `as long as one of them is still being tried that one would tell whether the machine is there, and the connection is left to it`() = runTest {
        val r = Rig(this)
        both.forEach { r.stream(it).ends() }; r.pass(2_001)
        assertEquals(listOf(true, true), both.map { r.stream(it).heard })
        val asked = r.asked.size
        repeat(3) { r.stream(HcSystem).fails(); r.pass(20_000) } // it cannot be had, again and again
        assertEquals(Triple(1, asked, true), Triple(r.ssh.connects["desk"], r.asked.size, r.stream(herdr).heard))
        r.stream(herdr).ends(); r.stream(HcSystem).fails(); r.pass(2_001)
        assertEquals(2, r.ssh.connects["desk"], "nobody is left who could tell, and one of them could not be had twice in a row")
    }

    // ── all of them ──────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a change of mode begins all of them anew on the same connection, and in the background one machine is asked, with all its systems`() = runTest {
        val r = Rig(this, background = "desk", systems = mapOf("desk" to listOf(HcSystem, herdr, own), "server" to both))
        r.says(HcSystem, hc(Hc.terminal("t4", "working")))
        r.says(herdr, herdr.list(herdr.record("h.a", "working", 1)))
        r.stream(own).ends(); runCurrent()
        val everything = r.ssh.live.getValue("desk").streams.size
        r.mode(Mode.BACKGROUND)
        assertEquals(listOf(HcSystem, herdr, own).map { it.background(includeWorking = true) }, r.ssh.live.getValue("desk").streams.drop(everything).map { it.command }, "the silent one too")
        assertEquals(Link.CLOSED to true, r.state.links["server"] to r.ssh.live.getValue("server").closed)
        assertEquals(setOf("desk/h.a", "desk/t4"), r.sessions.keys, "what is known stays until the new streams speak")
        r.mode(Mode.FOREGROUND)
        assertEquals(listOf(HcSystem, herdr, own).map { it.full }, r.ssh.live.getValue("desk").streams.takeLast(3).map { it.command })
        assertEquals(both.map { it.full }, r.ssh.live.getValue("server").streams.map { it.command })
        assertEquals(mapOf("desk" to 1, "server" to 2), r.ssh.connects)
    }

    @Test
    fun `what a machine has is still known when it is linked again, and also what it had`() = runTest {
        val r = Rig(this)
        r.says(HcSystem, hc(Hc.terminal("t4", "working"))); r.says(herdr, herdr.list(herdr.record("h.a", "working", 1)))
        r.ssh.answersMs = 3_000
        val old = mutableListOf<WatchState>() // each state is looked at, also one that lasts for no time at all
        r.mode(Mode.BACKGROUND); r.pass(3_600_000)
        val looking = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.sup.state.collect { if (it.sessions.isNotEmpty() || it.systems.isNotEmpty()) old += it } }
        r.mode(Mode.FOREGROUND)
        assertEquals(both.map { it.full }, r.ssh.live.getValue("desk").streams.map { it.command }, "each has its stream at once, and need not be found again")
        assertEquals(Link.UP to 0, r.link to old.size, "but nothing that it told an hour ago holds any more: ${old.firstOrNull()}")
        looking.cancel()
        // The app is opened just while hc's program is missing there. Nothing of this machine was heard while the app was closed.
        r.pass(3_000); r.mode(Mode.BACKGROUND); r.ssh.has["desk"] = FakeSsh.there(herdr)
        r.mode(Mode.FOREGROUND); r.says(herdr, herdr.list(herdr.record("h.a", "working", 1))); r.pass(3_000)
        assertEquals(mapOf("hc" to SILENT, "herdr" to THERE) to listOf(LinkNote(Link.DOWN, listOf("desk"), "hc")), r.desk to r.state.notes)
        // The next time as well, and before the machine has answered: nobody has to find that out anew, nor to try it in vain.
        r.mode(Mode.BACKGROUND); r.mode(Mode.FOREGROUND)
        assertEquals(Triple(mapOf("hc" to SILENT), listOf(LinkNote(Link.DOWN, listOf("desk"), "hc")), 0), Triple(r.desk, r.state.notes, r.begun(HcSystem)))
        r.ssh.has["desk"] = FakeSsh.there(HcSystem, herdr); r.pass(8_001)
        assertTrue(r.stream(HcSystem).heard)
    }

    @Test
    fun `whatever a day brings, each system of a linked machine has one stream and never two, and gets a new one within a minute, or five in a pocket`() {
        var ended = 0
        for (run in 1..300) runTest {
            val random = Random(run * 17L)
            val systems = listOf(HcSystem, herdr, own).let { mapOf("desk" to it, "server" to it.take(1 + random.nextInt(3))) }
            val r = Rig(this, background = "desk", systems = systems)
            fun linked() = if (r.state.mode == Mode.FOREGROUND) listOf("desk", "server") else listOf("desk")
            fun heard(host: String) = r.ssh.live.getValue(host).streams.filter { it.heard }

            /** Streams are over, somebody asks, time goes by: all of that is no reason for another connection. */
            fun small(host: String) = when (random.nextInt(5)) {
                0, 1 -> heard(host).let { if (it.isNotEmpty()) it[random.nextInt(it.size)].run { ended++; say("a word"); runCurrent(); if (random.nextBoolean()) ends() else fails() } }
                2 -> r.sup.retry(listOf(host))
                3 -> r.sup.wake()
                else -> r.pass(random.nextInt(40_000).toLong())
            }
            fun large(host: String) = when (random.nextInt(3)) {
                0 -> r.ssh.live.getValue(host).breaks()
                1 -> r.mode(if (random.nextBoolean()) Mode.FOREGROUND else Mode.BACKGROUND)
                else -> { r.ssh.live.getValue(host).takesStreams = false; heard(host).forEach { it.ends() }; r.pass(random.nextInt(9_000).toLong()) }
            }
            fun holds(what: String) {
                for (host in listOf("desk", "server")) {
                    val streams = heard(host).map { it.command }
                    val silent = r.state.systems[host].orEmpty().filterValues { it == SILENT }.keys
                    val speaks = systems.getValue(host).any { it.name !in silent && r.command(it) in streams } // or may be about to: it has just begun
                    assertEquals(streams.distinct(), streams, what)
                    assertTrue(systems.getValue(host).map(r::command).containsAll(streams), "$what: not in the words of the mode: $streams")
                    assertEquals(host in linked() && speaks, r.state.links[host] == Link.UP, "$what: $host is ${r.state.links[host]} with $streams, silent: $silent")
                }
            }
            repeat(12) { round ->
                val connects = r.ssh.connects.toMap()
                repeat(6) {
                    small(linked()[random.nextInt(linked().size)]); runCurrent()
                    holds("run $run, round $round")
                }
                assertEquals(connects, r.ssh.connects, "run $run, round $round")
                large(linked()[random.nextInt(linked().size)]); runCurrent()
                r.pass(if (r.state.mode == Mode.FOREGROUND) 130_000 else 310_000)
                holds("run $run, after round $round")
                for (host in linked()) assertEquals(systems.getValue(host).size, heard(host).size, "run $run, after round $round: all are there again on $host")
            }
            r.end()
        }
        assertTrue(ended > 3_000, "$ended")
    }

    @Test
    fun `a machine that was let go has no say any more, though its last word may be on the way just then`() = runTest {
        val r = Rig(this)
        r.stream(herdr).ends(); r.pass(1_999)
        // The app leaves the screen in the very moment in which a stream is begun again. On the phone these are two threads.
        r.asClockIsRead = { r.asClockIsRead = {}; runBlocking { r.sup.setMode(Mode.BACKGROUND) } }
        r.pass(1)
        assertEquals(Mode.BACKGROUND to Link.CLOSED, r.state.mode to r.link)
        r.pass(120_000)
        assertEquals(Link.CLOSED, r.link)
        r.mode(Mode.FOREGROUND)
        assertEquals(Triple(Link.UP, 1, 1), Triple(r.link, r.begun(HcSystem), r.begun(herdr)))
    }

    @Test
    fun `a tap and the end of a long sleep try the silent ones at once, and leave the others alone`() = runTest {
        for (ask in listOf<(Supervisor) -> Unit>({ it.retry(listOf("desk")) }, { it.wake() })) {
            val r = Rig(this)
            repeat(6) { r.stream(herdr).ends(); r.pass(60_001) }
            r.stream(herdr).ends(); runCurrent()
            val before = r.begun(herdr)
            ask(r.sup); runCurrent()
            assertEquals(before + 1 to 1, r.begun(herdr) to r.begun(HcSystem))
            r.stream(herdr).ends(); r.pass(2_001)
            assertEquals(before + 2, r.begun(herdr), "and its waits begin anew")
            ask(r.sup); r.stream(herdr).ends(); runCurrent()
            assertEquals(before + 2, r.begun(herdr), "what was asked while it ran is no reason to hurry afterwards")
            r.end()
        }
    }

    @Test
    fun `a check that comes to nothing takes all of them along`() = runTest {
        val r = Rig(this)
        both.forEach { r.says(it, if (it == herdr) herdr.list(herdr.record("h.a", "working", 1)) else hc(Hc.terminal("t4", "working"))) }
        val old = r.ssh.live.getValue("desk").also { it.probeOk = false }
        r.sup.networkChanged(PhoneNetwork(joined = 1, local = true)); runCurrent()
        assertEquals(Triple(2, 1, 1), Triple(r.ssh.connects["desk"], r.begun(HcSystem), r.begun(herdr)))
        assertEquals(listOf(true, emptyMap<String, Any>(), emptyMap<String, Any>()), listOf(old.closed, r.sessions, r.desk), "nothing is known from before")
    }

    @Test
    fun `the end of hc is no sign that the phone cuts the app off, the end of the connection is (D95)`() = runTest {
        for ((ends, cutOff) in listOf<Pair<(FakeSsh.Stream) -> Unit, Boolean>>({ s: FakeSsh.Stream -> s.ends() } to false, { s: FakeSsh.Stream -> s.drop() } to true)) {
            val r = Rig(this, Mode.BACKGROUND, systems = emptyMap())
            repeat(3) {
                assertEquals(false, r.state.repeatedDrops)
                ends(r.stream(HcSystem, "server")); runCurrent()
                assertEquals(true, r.state.backgroundBlind(WatchConfig(FakeSsh.hosts, "server")), "nothing can ring either way, and that is said")
                r.pass(5 * 60_000)
            }
            assertEquals(cutOff, r.state.repeatedDrops)
            r.end()
        }
    }

    // ── what rings ───────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `each stop rings once, over the end of its own stream, of the other one and of the connection, in front and in the background`() = runTest {
        val r = Rig(this, background = "desk")
        fun hcSays(state: String, turn: Int) = r.says(HcSystem, hc(Hc.terminal("t4", state, turn)))
        fun herdrSays(state: String, turn: Long) = r.says(herdr, herdr.list(herdr.record("h.a", state, turn)))
        hcSays("done", 1); herdrSays("done", 100)
        assertEquals(emptyList(), r.rang(), "the first lists are no news")
        r.says(herdr, herdr.session("h.a", "working", 100)); r.says(herdr, herdr.session("h.a", "done", 200))
        assertEquals(listOf("desk/h.a DONE 200"), r.rang())
        r.says(HcSystem, Hc.status(2, "t4", "working"), Hc.status(3, "t4", "blocked"))
        assertEquals(listOf("desk/t4 BLOCKED 1"), r.rang())
        r.stream(herdr).ends(); r.pass(2_001)
        r.says(HcSystem, Hc.status(4, "t4", "blocked"))
        herdrSays("done", 200)
        assertEquals(emptyList(), r.rang(), "both are as they were")
        r.stream(herdr).ends(); r.stream(HcSystem).ends(); r.pass(60_001)
        herdrSays("blocked", 300); hcSays("done", 2)
        assertEquals(listOf("desk/h.a BLOCKED 300", "desk/t4 DONE 2"), r.rang())
        r.mode(Mode.BACKGROUND)
        hcSays("done", 2); herdrSays("blocked", 300)
        assertEquals(emptyList(), r.rang())
        r.says(herdr, herdr.session("h.a", "blocked", 400))
        assertEquals(listOf("desk/h.a BLOCKED 400"), r.rang())
        r.stream(HcSystem).drop(); r.pass(60_001)
        hcSays("done", 3); herdrSays("done", 500)
        assertEquals(listOf("desk/t4 DONE 3", "desk/h.a DONE 500"), r.rang())
        r.mode(Mode.FOREGROUND)
        herdrSays("done", 500); hcSays("done", 3)
        assertEquals(emptyList(), r.rang())
    }

    @Test
    fun `one that comes while the phone listens and asks something at once rings, in whole records as in hc's lines`() = runTest {
        val r = Rig(this, background = "desk")
        for ((i, mode) in listOf(Mode.FOREGROUND, Mode.BACKGROUND).withIndex()) {
            r.mode(mode)
            r.says(HcSystem, hc()); r.says(herdr, herdr.list())
            r.says(HcSystem, Hc.created(2, "t$i"), Hc.status(3, "t$i", "blocked")); r.says(herdr, herdr.session("h.$i", "blocked", 1))
            assertEquals(listOf("desk/t$i BLOCKED 0", "desk/h.$i BLOCKED 1"), r.rang(), "$mode")
        }
    }

    @Test
    fun `a session that began while nobody told of it rings at the first look, in whole records as in hc's lines, and the first list of a system never does`() = runTest {
        val gaps = listOf<Rig.() -> Unit>(
            { both.forEach { stream(it).ends() }; pass(60_001) }, { stream(HcSystem).drop(); pass(60_001) },
            { mode(Mode.BACKGROUND); pass(8 * 3_600_000); mode(Mode.FOREGROUND) },
        )
        for (gap in gaps) {
            val r = Rig(this)
            fun here(vararg more: String) = herdr.list(herdr.record("h.old", "done", 5), herdr.record("h.unknown", "unknown", 3), *more)
            r.says(HcSystem, hc(Hc.terminal("t1", "done")))
            r.says(herdr, own.list(own.record("y.a", "done", 1)), here())
            assertEquals(emptyList(), r.rang(), "hc's list was no first one of the other system, and nor is a line that speaks for a third")
            r.gap()
            r.says(HcSystem, hc(Hc.terminal("t1", "done"), Hc.terminal("t2", "blocked"), Hc.terminal("t3", "working"), Hc.terminal("t4", "done"), seq = 9))
            assertEquals(listOf("desk/t2 BLOCKED 1", "desk/t4 DONE 1"), r.rang())
            val new = arrayOf(
                herdr.record("h.asks", "blocked", 7), herdr.record("h.answered", "done", 8), herdr.record("h.left", "background", 9), herdr.record("h.busy", "working", 10),
                herdr.record("h.rests", "idle", 11), herdr.record("h.asked", "blocked", 12, alive = false), herdr.record("h.ended", "done", 13, alive = false),
            )
            r.says(herdr, here(*new))
            assertEquals(listOf("desk/h.answered DONE 8", "desk/h.asks BLOCKED 7", "desk/h.ended DONE 13", "desk/h.left BACKGROUND 9"), r.rang().sorted())
            r.gap()
            r.says(herdr, here(*new).replace(""""state":"unknown"""", """"state":"done""""), herdr.session("h.busy", "done", 14))
            assertEquals(listOf("desk/h.busy DONE 14"), r.rang(), "each of them once, and none that was there before though nobody knew its state")
            r.end()
        }
        // It is known as well when there was nothing in its list, or when it did not run.
        for (running in listOf(true, false)) {
            val r = Rig(this)
            r.says(HcSystem, hc()); r.says(herdr, herdr.list(running = running))
            both.forEach { r.stream(it).ends() }; r.pass(60_001)
            r.says(HcSystem, hc(Hc.terminal("t2", "blocked"))); r.says(herdr, herdr.list(herdr.record("h.asks", "blocked", 7)))
            assertEquals(listOf("desk/t2 BLOCKED 1", "desk/h.asks BLOCKED 7"), r.rang())
            r.end()
        }
    }

    /**
     * Two machines, each with hc and another system, hc passes on the sessions of the other machine; streams end, connections break, the app comes
     * and goes. [heard] = whose lines arrive. All else is the same each time.
     */
    private fun TestScope.day(run: Int, heard: Set<SessionSystem>): Pair<List<Alert>, Map<String, Any?>> {
        val random = Random(run * 31L)
        val r = Rig(this, background = "desk", systems = mapOf("desk" to both, "server" to both))
        val alerts = mutableListOf<Alert>()
        val listening = backgroundScope.launch { r.sup.alerts.collect { alerts += it } }
        repeat(70) { i ->
            val host = FakeSsh.hosts[random.nextInt(2)].name.takeIf { r.state.mode == Mode.FOREGROUND } ?: "desk"
            val system = both[random.nextInt(2)]
            val (state, terminal, turn) = Triple(listOf("working", "blocked", "done", "idle")[random.nextInt(4)], random.nextInt(2), random.nextInt(9))
            val (what, lists, passedOn) = Triple(random.nextInt(24), random.nextInt(6) == 0, random.nextInt(3) == 0)
            val line = if (system == herdr) {
                if (lists) herdr.list(herdr.record("h.$terminal", state, turn.toLong())) else herdr.session("h.$terminal", state, turn.toLong())
            } else {
                val name = if (passedOn) (if (host == "desk") "server" else "desk") + "/t$terminal" else "t$terminal"
                if (lists) hc(Hc.terminal(name, state, turn), seq = i.toLong()) else Hc.status(1_000L + i, name, state)
            }
            when (what) {
                0 -> r.stream(system, host).drop()
                1 -> r.stream(system, host).ends()
                2 -> r.mode(if (random.nextBoolean()) Mode.BACKGROUND else Mode.FOREGROUND)
                else -> if (system in heard) r.stream(system, host).say(line)
            }
            runCurrent()
            if (what < 3 || random.nextInt(12) == 0) r.pass(65_000)
        }
        val times = r.state.workTimes
        r.end(); listening.cancel(); runCurrent()
        return alerts to times
    }

    @Test
    fun `two systems on one machine ring just as each of them does alone`() {
        var rings = 0
        for (run in 1..150) {
            val days = mutableListOf<Pair<List<Alert>, Map<String, Any?>>>()
            for (heard in listOf(both, listOf(HcSystem), listOf(herdr))) runTest { days += day(run, heard.toSet()) } // each on a clock of its own
            val (all, times) = days.first()
            for ((system, alone) in both.zip(days.drop(1))) {
                fun mine(address: String) = address.substringAfter('/').startsWith("h.") == (system == herdr)
                assertEquals(alone.first, all.filter { mine(it.address) }, "run $run, ${system.name}")
                assertEquals(alone.second.filterKeys(::mine), times.filterKeys(::mine), "run $run, ${system.name}, at work")
            }
            rings += all.size
        }
        assertTrue(rings > 1_000, "$rings")
    }
}
