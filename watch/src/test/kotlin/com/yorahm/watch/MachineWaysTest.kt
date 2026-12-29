package com.yorahm.watch

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState.WORKING
import com.yorahm.core.system.SessionSystems
import com.yorahm.ssh.Address
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A machine with several session systems (D264) that the phone reaches by way of the background machine (D180): the way is one thing, what speaks on it another. */
@OptIn(ExperimentalCoroutinesApi::class)
class MachineWaysTest {
    private val herdr = WholeRecords("herdr", "h")
    private val own = WholeRecords("yorahm", "y")
    private val known = SessionSystems(listOf(HcSystem, herdr, own))
    private val wifi = PhoneNetwork(joined = 1, local = true)
    private val mobile = PhoneNetwork(joined = 2, local = false)
    private val list = Hc.snapshot(1, Hc.terminal("t4", "working"))

    /** Away from home. desk has [systems] and only an address at home, server hc and one that is reached from everywhere. */
    private inner class Rig(private val scope: TestScope, vararg systems: SessionSystem, private val mark: String? = null) {
        private val house = WatchConfig(FakeSsh.hosts.take(2).map { if (it.name == "server") it else it.copy(addresses = listOf(Address("192.168.0.1"))) }, "server")
        val ssh = FakeSsh(known).apply { beyond += "desk"; has["desk"] = FakeSsh.there(*systems) }
        val sup = Supervisor(ssh, FakeSsh.credentials, house, scope.backgroundScope, clock = { scope.testScheduler.currentTime }, systems = known, mark = mark)
        val alerts = mutableListOf<Alert>()

        /** Every way that desk was linked by, and whether its sessions were in the list, also for no time at all. */
        val seen = mutableSetOf<Triple<Link?, String?, Set<String>>>()

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { sup.alerts.collect { alerts += it } }
            sup.networkChanged(mobile); sup.start(Mode.FOREGROUND); scope.runCurrent()
        }

        val desk get() = ssh.live.getValue("desk")
        val state get() = sup.state.value
        val way get() = state.links["desk"] to state.via["desk"]
        fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }
        fun says(system: SessionSystem, vararg lines: String) {
            val command = if (mark == null) system.full else RemoteCommand.newest("$mark-${system.name}-desk", system.full)
            desk.streams.last { it.command == command }.say(*lines); scope.runCurrent()
        }
        fun home() { sup.networkChanged(wifi); scope.runCurrent() }
        fun watch() { scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { sup.state.collect { seen += Triple(it.links["desk"], it.via["desk"], it.sessions.keys.filterTo(mutableSetOf()) { a -> a.startsWith("desk/") }) } } }
        fun upload(host: String) { scope.backgroundScope.launch { runCatching { sup.connection(host)?.upload("/photo", "a".byteInputStream()) } }; scope.runCurrent() }
    }

    @Test
    fun `all its systems are heard by way of the other machine, and what any of them says leaves the way as it is`() = runTest {
        val r = Rig(this, HcSystem, herdr)
        assertEquals(Link.UP to "server", r.way)
        r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.a", "working", 1)))
        assertEquals(setOf("desk/t4", "desk/h.a"), r.state.sessions.keys)
        assertEquals(Link.UP to "server", r.way)
        assertEquals(listOf(LinkNote(Link.UP, listOf("desk"), through = "server")), r.state.notes)
        // Both are silent: that is said, and it is still linked that way.
        r.desk.streams.forEach { it.ends() }; runCurrent()
        assertEquals(Link.DOWN to "server", r.way)
        r.pass(2_001); r.says(herdr, herdr.list())
        assertEquals(Link.UP to "server", r.way)
        assertEquals(1, r.ssh.connects["desk"])
    }

    @Test
    fun `a background machine whose session system is silent, or that has none, still leads to the others`() = runTest {
        val r = Rig(this, HcSystem)
        r.ssh.stream("server").ends(); runCurrent()
        assertEquals(Link.DOWN, r.state.links["server"])
        r.ssh.stream("desk").drop(); r.pass(1_999)
        assertEquals(Link.DOWN, r.state.links["server"], "nobody has said anything there")
        r.pass(1)
        assertEquals(2 to (Link.UP to "server"), r.ssh.connects["desk"] to r.way)
        // Somebody has taken hc off it, and it is linked anew: from the first moment on it is one that has none.
        r.ssh.has["server"] = FakeSsh.there()
        r.ssh.stream("server").ends(); r.sup.retry(listOf("server")); r.pass(6 * 60_000)
        val server = r.ssh.live.getValue("server")
        server.breaks(); r.pass(5_000)
        assertTrue(r.ssh.live.getValue("server") !== server)
        assertEquals(Link.NO_SYSTEM, r.state.links["server"])
        r.ssh.live.getValue("desk").breaks(); r.pass(60_000)
        assertEquals(Link.UP to "server", r.way)
    }

    @Test
    fun `whichever system of the background machine names a session of one that did not answer - that one is tried at once`() = runTest {
        for (word in listOf<(WholeRecords) -> String>({ it.list(it.record("desk/y.1", "working", 1)) }, { it.session("desk/y.1", "working", 1) })) {
            val r = Rig(this, HcSystem)
            r.ssh.has["server"] = FakeSsh.there(HcSystem, own); r.sup.retry(listOf("server")); runCurrent()
            r.ssh.stream("server", own.full).say(own.list()); runCurrent()
            r.ssh.beyond -= "desk"; r.desk.breaks(); r.pass(500_000)
            assertEquals(Link.DOWN, r.way.first)
            r.ssh.beyond += "desk"
            r.ssh.stream("server", own.full).say(word(own)); r.pass(1_000)
            assertEquals(Link.UP to "server", r.way)
            r.sup.stop(); runCurrent()
        }
    }

    @Test
    fun `at home it moves with all its systems, and nobody sees a gap`() = runTest {
        val r = Rig(this, HcSystem, herdr, mark = "yorahm-0b5c2d1e")
        val through = r.desk
        r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.a", "working", 1)))
        r.watch()
        r.home()
        val own = r.desk
        assertTrue(own !== through && !through.closed)
        assertEquals(listOf(HcSystem.full, herdr.full), own.streams.map { it.command }, "the first look ends nothing that goes on")
        own.streams.first().say("Welcome to desk!", list); runCurrent()
        assertEquals(Link.UP to null, r.way)
        assertTrue(through.closed && !own.closed)
        // Each has a stream of its own there, with a mark of its own: under the same one they would end each other's.
        val marked = listOf(HcSystem, herdr).map { RemoteCommand.newest("yorahm-0b5c2d1e-${it.name}-desk", it.full) }
        assertEquals(marked, own.streams.drop(2).map { it.command })
        assertEquals(marked, through.streams.map { it.command })
        r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.a", "done", 2)))
        assertEquals(setOf(setOf("desk/t4", "desk/h.a")), r.seen.map { it.third }.toSet())
        assertEquals(setOf<Link?>(Link.UP), r.seen.map { it.first }.toSet())
        assertEquals(listOf("desk/h.a"), r.alerts.map { it.address }, "what has stopped meanwhile rings, once")
    }

    @Test
    fun `the way of its own counts by one that speaks - not by hc, where that is silent or was never there`() = runTest {
        val silent = Rig(this, HcSystem, herdr)
        silent.desk.streams.first { it.command == HcSystem.full }.ends()
        silent.says(herdr, herdr.list()); silent.home()
        assertEquals(listOf(herdr.full), silent.desk.streams.map { it.command })
        silent.desk.streams.last().say(herdr.list()); runCurrent()
        assertEquals(Link.UP to null, silent.way)
        // Or by whichever says something first: one that hangs there keeps none of the others away.
        val slow = Rig(this, HcSystem, herdr)
        slow.says(HcSystem, list); slow.says(herdr, herdr.list()); slow.home()
        slow.desk.streams.last { it.command == herdr.full }.say(herdr.list()); runCurrent()
        assertEquals(Link.UP to null, slow.way)
        // Nothing keeps sessions there: that it says so is all that there is to hear. It never left the way through the other one.
        val none = Rig(this)
        assertEquals(Link.NO_SYSTEM to "server", none.way)
        none.home()
        assertEquals(Link.NO_SYSTEM to null, none.way)
        assertEquals(2, none.ssh.made("desk").size)
    }

    @Test
    fun `with a photo on its way none of the streams is ended until the machine has answered - then all of them begin anew`() = runTest {
        val r = Rig(this, HcSystem, herdr)
        r.home(); r.desk.streams.first().say(list); runCurrent()
        r.says(HcSystem, list); r.says(herdr, herdr.list())
        r.desk.answerMs = 4_000
        r.upload("desk")
        val before = r.desk.streams.size
        r.sup.networkChanged(wifi.copy(joined = 5)); runCurrent()
        backgroundScope.launch { r.sup.setMode(Mode.FOREGROUND) }; r.pass(3_900)
        assertEquals(before, r.desk.streams.size)
        r.pass(200)
        assertEquals(before + 2, r.desk.streams.size)
        assertEquals(setOf(HcSystem.full, herdr.full), r.desk.streams.drop(before).map { it.command }.toSet())
    }

    @Test
    fun `the last stream ends while the phone has no network - the machine is asked once there is one, and not judged before`() = runTest {
        for (first in listOf(true, false)) {
            val r = Rig(this, HcSystem)
            r.home(); r.desk.streams.last().say(list); runCurrent()
            val desk = r.desk.apply { answerMs = 3_600_000 } // silence
            if (first) { r.sup.networkChanged(PhoneNetwork.NONE); runCurrent() }
            desk.streams.last().ends(); r.pass(5_000)
            if (!first) r.sup.networkChanged(PhoneNetwork.NONE)
            r.pass(120_000)
            assertFalse(desk.closed, "$first")
            desk.answerMs = 0
            r.home(); r.pass(3_000)
            assertFalse(desk.closed, "$first")
            desk.streams.last().say(list); runCurrent()
            assertEquals(Link.UP to null, r.way)
            r.sup.stop(); runCurrent()
        }
    }

    @Test
    fun `a machine that has no room for a stream while a file goes there keeps its connection`() = runTest {
        // sshd allows so many commands at once on one connection. Two refusals in a row made a new one, and cut the file off.
        val r = Rig(this, HcSystem)
        r.home(); r.desk.streams.last().say(list); runCurrent()
        val desk = r.desk
        r.upload("desk").also { desk.answerMs = 0 }
        desk.answerMs = 100_000; r.upload("desk"); desk.answerMs = 0
        desk.takesStreams = false
        desk.streams.last().ends(); r.pass(60_000)
        assertFalse(desk.closed)
        r.pass(120_000) // it has arrived, and there is still no stream to be had: now a new one helps
        assertTrue(desk.closed)
        assertEquals(WORKING, r.apply { r.desk.streams.last().say(list); runCurrent() }.state.sessions.getValue("desk/t4").state)
    }
}
