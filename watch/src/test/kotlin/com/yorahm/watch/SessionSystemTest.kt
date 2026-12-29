package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcCommands
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.hc.TerminalChange
import com.yorahm.core.hc.TerminalInfo
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.ownerOf
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.SessionSystems
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One supervisor over machines whose sessions are not kept by the same system ([SessionSystem]): desk has hc, server has another. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionSystemTest {
    /** Nothing like hc, in its commands or in its lines: 「all o.1=working」 for the terminals there are, 「o.1=blocked」 for a change. */
    private object Other : SessionSystem {
        override val name = "other"
        override val letter = "o"
        override val adapter = Adapter("/systems/other.py")
        override val full = "other everything"
        override fun background(includeWorking: Boolean) = if (includeWorking) "other alerts and work" else "other alerts"
        override fun parse(line: String): HcMessage {
            val (terminal, state) = line.removePrefix("all ").split('=').takeIf { it.size == 2 } ?: return HcMessage.Malformed(line, "not a line of this system")
            val status = AgentStatus("claude-code", state)
            return if (line.startsWith("all ")) HcMessage.Snapshot(0, listOf(TerminalInfo(terminal, state = "live", status = status)))
            else HcMessage.Event(0, terminal, TerminalChange.Status(status))
        }
    }

    /** One that tells whole records, as all of them do but hc. */
    private val Whole = WholeRecords("yorahm", "y")

    private val hosts = FakeSsh.hosts.take(2)
    private val everything = mapOf("desk" to HcCommands.full, "server" to Other.full)

    /** A phone that knows hc and [other], and three machines of which [with] has only the other one. */
    private fun ssh(other: SessionSystem, with: String) = FakeSsh(SessionSystems(listOf(HcSystem, other))).apply { has[with] = FakeSsh.there(other) }
    private fun TestScope.supervisor(ssh: FakeSsh, config: WatchConfig, other: SessionSystem = Other, clock: () -> Long = { testScheduler.currentTime }) =
        Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock, systems = SessionSystems(listOf(HcSystem, other)))

    @Test
    fun `each machine is asked and understood by its own system, and both stand in one list and ring`() = runTest {
        val ssh = ssh(Other, with = "server")
        val sup = supervisor(ssh, WatchConfig(hosts))
        val rang = mutableListOf<String>()
        backgroundScope.launch { sup.alerts.collect { rang += it.address } }
        sup.start(Mode.FOREGROUND); runCurrent()
        assertEquals(everything, ssh.live.mapValues { it.value.streams.last().command })
        ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("t4", "working")))
        ssh.stream("server").say("all o.1=working")
        runCurrent()
        assertEquals(mapOf("desk/t4" to DisplayState.WORKING, "server/o.1" to DisplayState.WORKING), sup.state.value.sessions.mapValues { it.value.state })
        ssh.stream("desk").say(Hc.status(2, "t4", "blocked"))
        ssh.stream("server").say("o.1=blocked")
        runCurrent()
        assertEquals(listOf("desk/t4", "server/o.1"), rang.sorted())
        assertEquals(mapOf("desk" to 0, "server" to 0), sup.state.value.skippedLines)
    }

    @Test
    fun `a machine keeps its system in the background, over a drop and back in front`() = runTest {
        for ((machine, alerts) in listOf("desk" to HcCommands::background, "server" to Other::background)) for (working in listOf(true, false)) {
            val ssh = ssh(Other, with = "server")
            val sup = supervisor(ssh, WatchConfig(hosts, backgroundHost = machine, workingInBackground = working))
            sup.start(Mode.BACKGROUND); runCurrent()
            assertEquals(mapOf(machine to alerts(working)), ssh.live.mapValues { it.value.streams.last().command })
            ssh.stream(machine).drop(); advanceTimeBy(2_001); runCurrent()
            assertEquals(2, ssh.connects[machine])
            assertEquals(alerts(working), ssh.stream(machine).command)
            sup.setMode(Mode.FOREGROUND); runCurrent()
            assertEquals(everything, ssh.live.mapValues { it.value.streams.last().command })
        }
    }

    @Test
    fun `whole records - a stop rings once, over a drop, in the background and back in front`() = runTest {
        val ssh = ssh(Whole, with = "server")
        val sup = supervisor(ssh, WatchConfig(hosts, backgroundHost = "server"), Whole)
        val rang = mutableListOf<Alert>()
        backgroundScope.launch { sup.alerts.collect { rang += it } }
        sup.start(Mode.FOREGROUND); runCurrent()
        fun hears(vararg lines: String): List<Pair<DisplayState, Long?>> {
            ssh.stream("server").say(*lines); runCurrent()
            return rang.map { it.state to it.turn }.also { rang.clear() }
        }
        fun drops() { ssh.stream("server").drop(); advanceTimeBy(70_000); runCurrent() }

        assertEquals(emptyList(), hears(Whole.list(Whole.record("y.a", "working", 1), Whole.record("y.b", "done", 3))), "the first list is no news")
        assertEquals(listOf(DisplayState.DONE to 1798004901100), hears(Whole.session("y.a", "done", 1798004901100)))
        drops()
        assertEquals(emptyList(), hears(Whole.list(Whole.record("y.a", "done", 1798004901100), Whole.record("y.b", "idle", 4))))
        drops()
        assertEquals(listOf(DisplayState.DONE to 1798004901200, DisplayState.BLOCKED to 5L), hears(Whole.list(Whole.record("y.a", "done", 1798004901200), Whole.record("y.b", "blocked", 5))))
        sup.setMode(Mode.BACKGROUND); runCurrent()
        assertEquals("yorahm, what may ring, and work", ssh.stream("server").command)
        assertEquals(emptyList(), hears(Whole.list(Whole.record("y.a", "done", 1798004901200), Whole.record("y.b", "blocked", 5))))
        assertEquals(listOf(DisplayState.BLOCKED to 6L), hears(Whole.session("y.b", "blocked", 6)))
        sup.setMode(Mode.FOREGROUND); runCurrent()
        assertEquals(emptyList(), hears(Whole.list(Whole.record("y.a", "background", 1798004901200), Whole.record("y.b", "blocked", 6)), "garbage"))
        assertEquals(mapOf("server" to 1), sup.state.value.skippedLines)

        // It is there and does not run: no sessions, and the machine is linked all the same. What was known before is known after.
        assertEquals(emptyList(), hears(Whole.list(running = false)))
        assertEquals(emptyMap<String, DisplayState>() to Link.UP, sup.state.value.sessions.mapValues { it.value.state } to sup.state.value.links["server"])
        assertEquals(listOf(DisplayState.DONE to 7L), hears(Whole.list(Whole.record("y.a", "background", 1798004901200), Whole.record("y.b", "done", 7))))
        assertEquals(emptyList(), hears("""{"removed":"y.b"}"""))
        assertEquals(setOf("server/y.a"), sup.state.value.sessions.keys)
    }

    /**
     * Two machines have hc and pass on each other's sessions, the third has a system that tells whole records; links fall and come back.
     * [heard] = whose lines arrive. All else is the same each time.
     */
    private fun TestScope.day(run: Int, heard: Set<SessionSystem>): Pair<List<Alert>, Map<String, Any?>> {
        val random = Random(run.toLong())
        val ssh = ssh(Whole, with = "nas")
        val sup = supervisor(ssh, WatchConfig(FakeSsh.hosts, backgroundHost = "server"), Whole, clock = { testScheduler.currentTime - begun })
        begun = testScheduler.currentTime
        val rang = mutableListOf<Alert>()
        val listening = backgroundScope.launch { sup.alerts.collect { rang += it } }
        sup.start(Mode.FOREGROUND); runCurrent()
        val states = listOf("working", "blocked", "done", "idle")
        repeat(60) { i ->
            val host = FakeSsh.hosts[random.nextInt(3)].name
            val (state, terminal, turn) = Triple(states[random.nextInt(4)], random.nextInt(2), random.nextInt(9))
            val system = if (host == "nas") Whole else HcSystem
            val name = if (host == "nas") "y.$terminal" else if (random.nextBoolean()) "t$terminal" else (if (host == "desk") "server" else "desk") + "/t$terminal"
            val lists = random.nextInt(6) == 0
            val line = when {
                host == "nas" -> if (random.nextInt(8) == 0) "garbage" else if (lists) Whole.list(Whole.record(name, state, turn.toLong())) else Whole.session(name, state, turn.toLong())
                lists -> Hc.snapshot(i.toLong(), Hc.terminal(name, state, turn))
                else -> Hc.status(1_000L + i, name, state)
            }
            if (random.nextInt(8) == 0) ssh.stream(host).drop() else if (system in heard) ssh.stream(host).say(line)
            runCurrent()
            if (random.nextInt(10) == 0) advanceTimeBy(65_000)
            runCurrent()
        }
        val times = sup.state.value.workTimes
        sup.stop(); listening.cancel(); runCurrent()
        return rang to times
    }

    private var begun = 0L

    @Test
    fun `nothing that one system says makes a session of another one ring, or keeps it from ringing`() = runTest {
        var rings = 0
        for (run in 1..150) {
            val (all, times) = day(run, setOf(HcSystem, Whole))
            for (system in listOf(HcSystem, Whole)) {
                fun Map<String, Any?>.own() = filterKeys { (ownerOf(it) == "nas") == (system == Whole) }
                val (alone, ownTimes) = day(run, setOf(system))
                assertEquals(alone, all.filter { (ownerOf(it.address) == "nas") == (system == Whole) }, "run $run")
                assertEquals(ownTimes.own(), times.own(), "run $run, at work")
            }
            rings += all.size
        }
        assertTrue(rings > 1_000, "$rings")
    }
}
