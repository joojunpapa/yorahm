package com.yorahm.watch

import com.yorahm.core.hc.HcCommands
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SupervisorTest {
    private val config = WatchConfig(FakeSsh.hosts, backgroundHost = "server")

    private class Rig(val ssh: FakeSsh, val sup: Supervisor, val alerts: MutableList<Alert>)

    private fun TestScope.rig(mode: Mode = Mode.FOREGROUND): Rig {
        val ssh = FakeSsh()
        val sup = Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock = { testScheduler.currentTime })
        val alerts = mutableListOf<Alert>()
        backgroundScope.launch { sup.alerts.collect { alerts += it } }
        sup.start(mode)
        runCurrent()
        return Rig(ssh, sup, alerts)
    }

    @Test
    fun `foreground holds all three machines on the full stream`() = runTest {
        val r = rig()
        assertEquals(setOf("desk", "server", "nas"), r.ssh.live.keys)
        assertTrue(r.ssh.live.values.all { it.streams.single().command == HcCommands.full })
        assertTrue(r.sup.state.value.links.values.all { it == Link.UP })
    }

    @Test
    fun `background keeps only server, on the filtered stream, without reconnecting it (D47·D53)`() = runTest {
        val r = rig()
        r.sup.setMode(Mode.BACKGROUND)
        runCurrent()
        assertEquals(1, r.ssh.connects["server"])
        assertEquals(HcCommands.background(includeWorking = true), r.ssh.stream("server").command)
        assertTrue(r.ssh.live.getValue("desk").closed && r.ssh.live.getValue("nas").closed)
        assertEquals(Link.CLOSED, r.sup.state.value.links["desk"])
    }

    @Test
    fun `background - three drops of server within 30 minutes say the phone may be cutting the app off (D95)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        repeat(2) { r.ssh.stream("server").drop(); advanceTimeBy(5 * 60_000); runCurrent() }
        assertFalse(r.sup.state.value.repeatedDrops)
        r.ssh.stream("server").drop(); runCurrent()
        assertTrue(r.sup.state.value.repeatedDrops)
        r.sup.setMode(Mode.FOREGROUND); runCurrent()
        assertFalse(r.sup.state.value.repeatedDrops) // back in front: seen, counted afresh
    }

    @Test
    fun `keepalive switch reaches the live link and the reconnect after a drop (D86)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        assertEquals(60, r.ssh.live.getValue("server").keepAliveSec)
        r.sup.setKeepAlive(300); runCurrent()
        assertEquals(300, r.ssh.live.getValue("server").keepAliveSec)
        assertEquals(1, r.ssh.connects["server"]) // switched in place, no reconnect
        r.ssh.stream("server").drop(); advanceTimeBy(5_000); runCurrent()
        assertEquals(2, r.ssh.connects["server"])
        assertEquals(300, r.ssh.live.getValue("server").keepAliveSec)
    }

    @Test
    fun `drops spread over more than 30 minutes are not repeated drops`() {
        val w = DropWatch()
        assertFalse(w.drop(0)); assertFalse(w.drop(20 * 60_000)); assertFalse(w.drop(45 * 60_000))
        assertTrue(w.drop(46 * 60_000))
    }

    @Test
    fun `two quick mode requests - the last one wins, applied before either runs, nothing closes in between`() = runTest {
        val r = rig()
        r.sup.request(Mode.BACKGROUND)
        r.sup.request(Mode.FOREGROUND)
        runCurrent()
        assertEquals(Mode.FOREGROUND, r.sup.state.value.mode)
        assertEquals(1, r.ssh.connects["desk"]) // never closed and reopened
        assertTrue(r.sup.state.value.links.values.all { it == Link.UP })
    }

    @Test
    fun `back to foreground reopens the others and restarts server's stream on the same connection`() = runTest {
        val r = rig(Mode.BACKGROUND)
        r.sup.setMode(Mode.FOREGROUND)
        runCurrent()
        assertEquals(1, r.ssh.connects["server"])
        assertEquals(HcCommands.full, r.ssh.stream("server").command)
        assertEquals(1, r.ssh.connects["desk"])
    }

    @Test
    fun `first snapshot never alerts, a blocked event does`() = runTest {
        val r = rig()
        r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t5", "done"), Hc.terminal("t6", "working")))
        runCurrent()
        assertEquals(emptyList(), r.alerts)
        r.ssh.stream("server").say(Hc.status(2, "t6", "blocked"))
        runCurrent()
        assertEquals(listOf("server/t6" to DisplayState.BLOCKED), r.alerts.map { it.address to it.state })
    }

    @Test
    fun `the same blocked seen through two machines rings once`() = runTest {
        val r = rig()
        r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t6", "working")))
        r.ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("server/t6", "working")))
        runCurrent()
        r.ssh.stream("server").say(Hc.status(2, "t6", "blocked"))
        r.ssh.stream("desk").say(Hc.status(2, "server/t6", "blocked"))
        runCurrent()
        assertEquals(1, r.alerts.size)
    }

    @Test
    fun `after a real drop it waits, reconnects, and reports what happened in between (D85)`() = runTest {
        val r = rig()
        r.ssh.stream("nas").say(Hc.snapshot(1, Hc.terminal("t8", "working", turn = 3)))
        runCurrent()
        r.ssh.stream("nas").drop()
        runCurrent()
        assertEquals(Link.DOWN, r.sup.state.value.links["nas"])
        advanceTimeBy(1_999); runCurrent()
        assertEquals(1, r.ssh.connects["nas"])
        advanceTimeBy(2); runCurrent()
        assertEquals(2, r.ssh.connects["nas"])
        r.ssh.stream("nas").say(Hc.snapshot(9, Hc.terminal("t8", "blocked", turn = 4)))
        runCurrent()
        assertEquals(listOf("nas/t8" to DisplayState.BLOCKED), r.alerts.map { it.address to it.state })
    }

    @Test
    fun `a whole turn finished during the drop still rings after reconnect`() = runTest {
        val r = rig()
        r.ssh.stream("nas").say(Hc.snapshot(1, Hc.terminal("t8", "done", turn = 3)))
        runCurrent()
        r.ssh.stream("nas").drop(); runCurrent()
        advanceTimeBy(2_001); runCurrent()
        // done → working → done happened while away: same state, turn moved on.
        r.ssh.stream("nas").say(Hc.snapshot(9, Hc.terminal("t8", "done", turn = 5)))
        runCurrent()
        assertEquals(listOf("nas/t8" to DisplayState.DONE), r.alerts.map { it.address to it.state })
    }

    @Test
    fun `failed connects back off 2, 4, 8 seconds`() = runTest {
        val ssh = FakeSsh().apply { failNext["nas"] = 3 }
        val sup = Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock = { testScheduler.currentTime })
        sup.start(Mode.FOREGROUND)
        runCurrent()
        assertEquals(1, ssh.connects["nas"])
        advanceTimeBy(2_001); runCurrent(); assertEquals(2, ssh.connects["nas"])
        advanceTimeBy(4_001); runCurrent(); assertEquals(3, ssh.connects["nas"])
        // Third failure was at t = 6 s; the next try is 8 s later, at 14 s (now ≈ 6.002 s).
        advanceTimeBy(7_990); runCurrent(); assertEquals(3, ssh.connects["nas"])
        advanceTimeBy(20); runCurrent(); assertEquals(4, ssh.connects["nas"])
        assertEquals(Link.UP, sup.state.value.links["nas"])
    }

    @Test
    fun `a network change only probes - a healthy connection is kept, a dead one is replaced`() = runTest {
        val r = rig()
        r.sup.networkChanged(); runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(1, r.ssh.connects["server"])
        r.ssh.live.getValue("server").probeOk = false
        r.sup.networkChanged(); runCurrent()
        advanceTimeBy(2_001); runCurrent()
        assertEquals(2, r.ssh.connects["server"])
    }

    @Test
    fun `a machine that is down leaves the merge, its sessions fall back to a relay copy`() = runTest {
        val r = rig()
        r.ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("t4", "working")))
        r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("desk/t4", "done")))
        runCurrent()
        assertEquals(DisplayState.WORKING, r.sup.state.value.sessions.getValue("desk/t4").state)
        r.ssh.stream("desk").drop(); runCurrent()
        assertEquals(DisplayState.DONE, r.sup.state.value.sessions.getValue("desk/t4").state)
    }

    @Test
    fun `background without server is blind and says so (D47)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        assertFalse(r.sup.state.value.backgroundBlind(config))
        r.ssh.stream("server").drop(); runCurrent()
        assertTrue(r.sup.state.value.backgroundBlind(config))
    }

    @Test
    fun `background machine defaults to the first one, not a fixed name`() {
        // D171: someone else's machines are not called server.
        assertEquals("desk", WatchConfig(FakeSsh.hosts).backgroundHost)
        assertEquals("", WatchConfig(emptyList()).backgroundHost)
    }
}
