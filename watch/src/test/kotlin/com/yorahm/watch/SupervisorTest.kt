package com.yorahm.watch

import com.yorahm.core.hc.HcCommands
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import com.yorahm.core.system.SessionSystems
import com.yorahm.ssh.Address
import com.yorahm.ssh.IpRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SupervisorTest {
    private val config = WatchConfig(FakeSsh.hosts, backgroundHost = "server")

    /** A VPN with a route for each of these machines. Made of bytes: written out they would read as real tailnet addresses to the public-export leak check. */
    private fun tailnetOf(vararg last: Int) = PhoneNetwork.Vpn(7, last.map { PhoneNetwork.Route(IpRange.of(byteArrayOf(100, 64, 1, it.toByte()), 32)) })
    private val wifi = PhoneNetwork(joined = 1, local = true)
    private val mobile = PhoneNetwork(joined = 2, local = false)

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
    fun `hc has ended, and with it the stream - no error, and the machine counts as down until it is back`() = runTest {
        for (mode in Mode.entries) {
            val r = rig(mode)
            r.ssh.stream("server").say(Hc.snapshot(900, Hc.terminal("t8", "working", turn = 3)))
            r.ssh.stream("server").channel.close()
            runCurrent()
            assertEquals(Link.DOWN, r.sup.state.value.links["server"], "$mode")
            advanceTimeBy(2_001); runCurrent()
            assertEquals(1 to Link.DOWN, r.ssh.connects["server"] to r.sup.state.value.links["server"], "$mode: it is being tried, and has not said a word yet")
            // It is another hc by now, which counts from the beginning.
            r.ssh.stream("server").say(Hc.snapshot(2, Hc.terminal("t8", "working", turn = 3)), Hc.status(3, "t8", "blocked"))
            runCurrent()
            assertEquals(Link.UP, r.sup.state.value.links["server"], "$mode")
            assertEquals(listOf("server/t8" to DisplayState.BLOCKED), r.alerts.map { it.address to it.state }, "$mode")
        }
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
    fun `changes that hc left out ring once its new list is there, in front and in the background`() = runTest {
        for (mode in Mode.entries) {
            val r = rig(mode)
            r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t5", "working"), Hc.terminal("t6", "done", turn = 3), Hc.terminal("t7", "done", turn = 8)))
            runCurrent()
            r.ssh.stream("server").say(Hc.missed(90, Hc.terminal("t5", "blocked"), Hc.terminal("t6", "done", turn = 5), Hc.terminal("t7", "done", turn = 8)))
            runCurrent()
            assertEquals(listOf("server/t5" to DisplayState.BLOCKED, "server/t6" to DisplayState.DONE), r.alerts.map { it.address to it.state }.sortedBy { it.first }, "$mode")
            assertEquals(1, r.ssh.connects["server"])
        }
    }

    @Test
    fun `failed connects back off 2, 4, 8 seconds`() = runTest {
        val ssh = FakeSsh().apply { failNext["server"] = 3 }
        val sup = Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock = { testScheduler.currentTime })
        sup.start(Mode.FOREGROUND)
        runCurrent()
        assertEquals(1, ssh.connects["server"])
        advanceTimeBy(2_001); runCurrent(); assertEquals(2, ssh.connects["server"])
        advanceTimeBy(4_001); runCurrent(); assertEquals(3, ssh.connects["server"])
        // Third failure was at t = 6 s; the next try is 8 s later, at 14 s (now ≈ 6.002 s).
        advanceTimeBy(7_990); runCurrent(); assertEquals(3, ssh.connects["server"])
        advanceTimeBy(20); runCurrent(); assertEquals(4, ssh.connects["server"])
        assertEquals(Link.UP, sup.state.value.links["server"])
    }

    @Test
    fun `a network change only probes - a healthy connection is kept, a dead one is replaced`() = runTest {
        val r = rig()
        r.sup.networkChanged(wifi); runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(1, r.ssh.connects["server"])
        r.ssh.live.getValue("server").probeOk = false
        r.sup.networkChanged(wifi); runCurrent() // Android calls back for less than a change
        assertEquals(1, r.ssh.connects["server"])
        r.sup.networkChanged(mobile); runCurrent()
        advanceTimeBy(2_001); runCurrent()
        assertEquals(2, r.ssh.connects["server"])
    }

    @Test
    fun `the phone goes on before the check is over - the machine gets its ten seconds from there`() = runTest {
        val r = rig()
        r.ssh.live.getValue("server").answerMs = 3_600_000 // silence
        r.sup.networkChanged(mobile); advanceTimeBy(8_000)
        r.sup.networkChanged(wifi); advanceTimeBy(9_000); runCurrent()
        assertEquals(1, r.ssh.connects["server"])
        advanceTimeBy(1_001); runCurrent()
        assertEquals(2, r.ssh.connects["server"])
    }

    /** The commands of the streams on that machine's connection, in their order. */
    private fun Rig.streams(host: String) = ssh.live.getValue(host).streams.map { it.command }

    @Test
    fun `without a network no stream is ended - the connection would be cut for it, and the photo on its way over it as well`() = runTest {
        // In a lift, with a VPN on: the connection lives. To end a stream one has to hear from the machine, and its silence cost the connection after some seconds.
        for ((first, then) in listOf(Mode.FOREGROUND to Mode.BACKGROUND, Mode.BACKGROUND to Mode.FOREGROUND)) {
            val r = rig(first)
            val background = HcCommands.background(includeWorking = true)
            val before = if (first == Mode.FOREGROUND) HcCommands.full else background
            r.sup.networkChanged(PhoneNetwork.NONE); runCurrent()
            r.sup.setMode(then); advanceTimeBy(20_000); runCurrent()
            assertEquals(listOf(before), r.streams("server"))
            // Back again, the connection is asked first: whether anything comes through is just being found out.
            r.ssh.live.getValue("server").answerMs = 3_000
            r.sup.networkChanged(mobile); advanceTimeBy(2_900); runCurrent()
            assertEquals(listOf(before), r.streams("server"))
            advanceTimeBy(200); runCurrent()
            assertEquals(listOf(before, if (then == Mode.FOREGROUND) HcCommands.full else background), r.streams("server"))
            assertEquals(1, r.ssh.connects["server"])
            // And from then on as ever.
            r.sup.setMode(first); runCurrent()
            assertEquals(3, r.streams("server").size)
        }
    }

    @Test
    fun `the network goes while a connection is being checked - nobody is judged by that, and each connection knows of it`() = runTest {
        val r = rig()
        r.ssh.live.getValue("server").answerMs = 3_600_000 // silence
        r.sup.networkChanged(mobile); advanceTimeBy(3_000); runCurrent()
        r.sup.networkChanged(PhoneNetwork.NONE); advanceTimeBy(60_000); runCurrent()
        assertEquals(1 to Link.UP, r.ssh.connects["server"] to r.sup.state.value.links["server"])
        assertTrue(r.ssh.live.values.none { it.hasNetwork }) // a stream of a conversation that ends now is not to cost it either
        r.sup.networkChanged(wifi); advanceTimeBy(9_900); runCurrent()
        assertTrue(r.ssh.live.values.all { it.hasNetwork })
        assertEquals(1, r.ssh.connects["server"])
        advanceTimeBy(200); runCurrent()
        assertEquals(2, r.ssh.connects["server"]) // from here on it has its ten seconds
        r.sup.networkChanged(wifi.copy(blocked = true)); runCurrent()
        assertTrue(r.ssh.live.values.none { it.hasNetwork })
    }

    @Test
    fun `the app is opened while a connection is being checked - with nothing on its way the new stream begins at once`() = runTest {
        // Whether the connection is dead shows soonest by that. It waited for the end of the check, and the list stood still for ten seconds instead of three.
        val r = rig(Mode.BACKGROUND)
        r.ssh.live.getValue("server").answerMs = 4_000
        for (change in listOf({ r.sup.networkChanged(mobile) }, { r.sup.wake() })) {
            r.sup.setMode(Mode.BACKGROUND); advanceTimeBy(20_000); runCurrent()
            val before = r.streams("server").size
            change(); advanceTimeBy(300)
            r.sup.setMode(Mode.FOREGROUND); runCurrent()
            assertEquals(listOf(HcCommands.full), r.streams("server").drop(before))
        }
        assertEquals(1, r.ssh.connects["server"])
    }

    @Test
    fun `the end of a long sleep and other routes in the VPN do not begin a check again that is under way`() = runTest {
        // While they kept coming a dead connection stood as linked for minutes.
        val r = rig()
        r.sup.networkChanged(wifi.copy(vpn = tailnetOf(1))); advanceTimeBy(12_000)
        r.ssh.live.getValue("server").answerMs = 3_600_000 // silence
        r.sup.wake(); runCurrent()
        for (n in 2..4) { advanceTimeBy(2_500); r.sup.networkChanged(wifi.copy(vpn = tailnetOf(1, n))); r.sup.wake() }
        val server = r.ssh.made("server").first()
        advanceTimeBy(2_400); runCurrent()
        assertFalse(server.closed)
        advanceTimeBy(200); runCurrent()
        assertTrue(server.closed)
    }

    @Test
    fun `with a photo on its way a machine may stay silent for as long again as it has been, half a minute at most`() = runTest {
        // TCP tries again at ever longer intervals. After a gap of fifteen seconds the check was over just before that.
        for ((quietMs, busy, patienceMs) in listOf(Triple(14_000L, true, 16_000L), Triple(14_000L, false, 10_000L), Triple(3_000L, true, 10_000L), Triple(3_600_000L, true, 30_000L))) {
            val r = rig()
            val server = r.ssh.live.getValue("server").apply { answerMs = 3_600_000; this.quietMs = quietMs }
            if (busy) backgroundScope.launch { runCatching { r.sup.connection("server")?.upload("/photo", "a".byteInputStream()) } }
            runCurrent()
            r.sup.networkChanged(mobile); advanceTimeBy(patienceMs - 1); runCurrent()
            assertFalse(server.closed, "$quietMs $busy")
            advanceTimeBy(2); runCurrent()
            assertTrue(server.closed, "$quietMs $busy")
        }
    }

    @Test
    fun `the app is opened with a photo on its way while the connection is being checked - the new stream begins once it has answered, or on the next connection`() = runTest {
        val r = rig(Mode.BACKGROUND)
        fun photo() { backgroundScope.launch { runCatching { r.sup.connection("server")?.upload("/photo", "a".byteInputStream()) } }; runCurrent() }
        r.sup.networkChanged(wifi); advanceTimeBy(11_000)
        r.ssh.live.getValue("server").answerMs = 3_600_000
        photo()
        r.ssh.live.getValue("server").answerMs = 4_000
        r.sup.networkChanged(mobile); advanceTimeBy(1_000)
        r.sup.setMode(Mode.FOREGROUND); advanceTimeBy(1_000)
        r.sup.networkChanged(wifi); advanceTimeBy(3_900); runCurrent() // it has gone on meanwhile, and the check begins anew
        assertEquals(1, r.streams("server").size)
        advanceTimeBy(200); runCurrent()
        assertEquals(listOf(HcCommands.background(true), HcCommands.full), r.streams("server"))
        // It does not answer: then there is another connection, whose stream is the right one from the start, and no second one is begun on it.
        r.ssh.live.getValue("server").answerMs = 3_600_000
        photo()
        r.sup.networkChanged(mobile); runCurrent()
        r.sup.setMode(Mode.BACKGROUND); advanceTimeBy(13_000); runCurrent()
        assertEquals(2, r.ssh.connects["server"])
        assertEquals(listOf(HcCommands.background(true)), r.streams("server"))
        r.sup.networkChanged(wifi); advanceTimeBy(60_000); runCurrent() // nor when that one is asked in its turn
        assertEquals(1, r.streams("server").size)
        // It has ended by itself while it was being asked, and the next one is there before that question is over.
        r.ssh.live.getValue("server").answerMs = 3_600_000
        photo()
        r.sup.networkChanged(mobile); advanceTimeBy(1_000)
        r.ssh.stream("server").drop(); advanceTimeBy(3_000); runCurrent()
        assertEquals(3, r.ssh.connects["server"])
        r.sup.setMode(Mode.FOREGROUND); advanceTimeBy(7_000); runCurrent()
        assertEquals(HcCommands.full, r.streams("server").last())
    }

    @Test
    fun `the check of a connection that has ended meanwhile leaves the next one alone`() = runTest {
        val r = rig()
        r.ssh.live.getValue("server").answerMs = 3_600_000 // silence
        r.sup.networkChanged(mobile); runCurrent()
        r.ssh.stream("server").drop(); advanceTimeBy(3_000); runCurrent()
        assertEquals(2, r.ssh.connects["server"])
        advanceTimeBy(20_000); runCurrent()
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

    // ── where the phone is (D180) ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a machine that waits for its next try is dialled at once on another network`() = runTest {
        val ssh = FakeSsh().apply { failNext["server"] = 6 }
        val sup = Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock = { testScheduler.currentTime })
        sup.start(Mode.FOREGROUND)
        advanceTimeBy(70_000); runCurrent()
        assertEquals(6 to Link.DOWN, ssh.connects["server"] to sup.state.value.links["server"]) // the next one would be a minute away
        sup.networkChanged(wifi); runCurrent()
        assertEquals(7 to Link.UP, ssh.connects["server"] to sup.state.value.links["server"])
    }

    @Test
    fun `without a network nobody is dialled and no connection is judged, and all goes on when there is one`() = runTest {
        val r = rig()
        r.ssh.live.getValue("server").probeOk = false
        r.sup.networkChanged(PhoneNetwork.NONE); runCurrent()
        r.ssh.stream("nas").drop()
        advanceTimeBy(3_600_000); runCurrent()
        assertEquals(mapOf("desk" to Link.UP, "server" to Link.UP, "nas" to Link.OFFLINE), r.sup.state.value.links)
        assertEquals(1, r.ssh.connects["nas"])
        r.sup.networkChanged(mobile); runCurrent()
        assertEquals(Link.UP, r.sup.state.value.links["nas"])
        assertEquals(2, r.ssh.connects["nas"])
        advanceTimeBy(2_001); runCurrent()
        assertEquals(2, r.ssh.connects["server"]) // checked now, and found dead
    }

    @Test
    fun `without a network no machine is asked whether it lives, nor is one whose connection was being made as the network went`() = runTest {
        // Three questions without an answer cut the connection in the VPN, with nobody to blame for the silence.
        val r = rig()
        r.sup.networkChanged(PhoneNetwork.NONE); runCurrent()
        assertEquals(setOf(0), r.ssh.live.values.map { it.keepAliveSec }.toSet())
        r.sup.networkChanged(wifi); runCurrent()
        assertEquals(setOf(60), r.ssh.live.values.map { it.keepAliveSec }.toSet())
        r.ssh.stream("server").drop()
        r.ssh.onConnect = { r.sup.networkChanged(wifi.copy(blocked = true)) }
        advanceTimeBy(3_000); runCurrent()
        r.ssh.made("server").filter { !it.closed }.forEach { assertEquals(0 to false, it.keepAliveSec to it.hasNetwork) }
    }

    @Test
    fun `while Android holds the app back no machine is asked whether it lives - afterwards all are`() = runTest {
        val r = rig(Mode.BACKGROUND)
        r.sup.networkChanged(wifi); runCurrent()
        val server = r.ssh.live.getValue("server")
        r.sup.networkChanged(wifi.copy(blocked = true)); runCurrent()
        assertEquals(0, server.keepAliveSec)
        r.sup.setKeepAlive(300); runCurrent()
        assertEquals(0, server.keepAliveSec)
        server.execs.clear()
        r.sup.networkChanged(wifi); runCurrent()
        assertEquals(300, server.keepAliveSec)
        assertEquals(listOf("true"), server.execs)
    }

    @Test
    fun `a VPN whose routes come and go - its connections are asked once for all of a burst, and nobody is dialled for it`() = runTest {
        fun at(vararg last: Int) = wifi.copy(vpn = tailnetOf(*last))
        val r = rig()
        r.sup.networkChanged(at(1)); advanceTimeBy(15_000)
        r.ssh.failNext["server"] = 100
        r.ssh.stream("server").drop(); advanceTimeBy(65_000); runCurrent()
        val before = r.ssh.connects["server"]
        val desk = r.ssh.live.getValue("desk")
        desk.execs.clear()
        for (n in 2..11) { r.sup.networkChanged(at(1, n)); advanceTimeBy(100) }
        assertEquals(0, desk.execs.size)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(1, desk.execs.count { it == "true" })
        advanceTimeBy(5_000); runCurrent()
        assertEquals(1 to before, desk.execs.count { it == "true" } to r.ssh.connects["server"])
        // Another network counts at once, in the middle of a burst as well, and the routes of the one before come too late.
        desk.execs.clear()
        r.sup.networkChanged(at(1, 20)); advanceTimeBy(100)
        r.ssh.failNext["server"] = 0
        r.sup.networkChanged(mobile); runCurrent()
        assertEquals(1, desk.execs.count { it == "true" })
        assertEquals(Link.UP, r.sup.state.value.links["server"])
        advanceTimeBy(5_000); runCurrent()
        assertEquals(1, desk.execs.count { it == "true" })
        // There and back within the burst is nothing at all.
        r.sup.networkChanged(at(1)); advanceTimeBy(15_000); desk.execs.clear()
        r.sup.networkChanged(at(1, 2)); r.sup.networkChanged(at(1)); advanceTimeBy(5_000); runCurrent()
        assertEquals(0, desk.execs.size)
    }

    @Test
    fun `routes that come and go are no move - what falls then counts as cut off (D95)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        r.sup.networkChanged(wifi.copy(vpn = tailnetOf(1))); advanceTimeBy(70_000)
        for (n in 2..4) {
            r.sup.networkChanged(wifi.copy(vpn = tailnetOf(n))); advanceTimeBy(5_000)
            r.ssh.stream("server").drop(); advanceTimeBy(70_000); runCurrent()
        }
        assertTrue(r.sup.state.value.repeatedDrops)
    }

    @Test
    fun `the end of a long sleep - connections are checked and who waits is dialled`() = runTest {
        val r = rig()
        r.ssh.failNext["nas"] = 5
        r.ssh.stream("nas").drop(); advanceTimeBy(64_000); runCurrent()
        assertEquals(Link.DOWN, r.sup.state.value.links["nas"])
        val before = r.ssh.connects.getValue("nas")
        r.ssh.live.getValue("server").execs.clear()
        r.sup.wake(); runCurrent()
        assertEquals(before + 1, r.ssh.connects["nas"])
        assertEquals(listOf("true"), r.ssh.live.getValue("server").execs)
    }

    @Test
    fun `a tap asks for the machine now, and coming to the front for all of them`() = runTest {
        for (ask in listOf<suspend (Supervisor) -> Unit>({ it.retry(listOf("nas")) }, { it.setMode(Mode.FOREGROUND) })) {
            val r = rig()
            r.ssh.failNext["nas"] = 100
            r.ssh.stream("nas").drop(); advanceTimeBy(125_000); runCurrent()
            assertEquals(Link.DOWN, r.sup.state.value.links["nas"])
            r.ssh.failNext["nas"] = 0
            advanceTimeBy(1_000); runCurrent()
            assertEquals(Link.DOWN, r.sup.state.value.links["nas"])
            ask(r.sup); runCurrent()
            assertEquals(Link.UP, r.sup.state.value.links["nas"])
            assertEquals(1, r.ssh.made("server").count { it.keepAliveSec > 0 }) // its own link; the others were on their way to nas
        }
    }

    @Test
    fun `a machine whose key nobody has checked holds up no other`() = runTest {
        val ssh = FakeSsh()
        val hosts = FakeSsh.hosts.map { if (it.name == "desk") it.copy(hostKeys = emptyList()) else it }
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(hosts, "server"), backgroundScope, clock = { testScheduler.currentTime })
        sup.start(Mode.FOREGROUND)
        advanceTimeBy(600_000); runCurrent()
        assertEquals(mapOf("desk" to Link.UNCHECKED, "server" to Link.UP, "nas" to Link.UP), sup.state.value.links)
        assertEquals(null, ssh.connects["desk"])
    }

    @Test
    fun `only links that were up count as cut off, and not those that fell with the phone's network (D95)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        r.ssh.failNext["server"] = 5
        r.ssh.stream("server").drop(); advanceTimeBy(5 * 60_000); runCurrent() // one drop, and five tries that came to nothing
        assertFalse(r.sup.state.value.repeatedDrops)
        for (at in listOf(wifi, mobile, wifi.copy(joined = 3), mobile.copy(joined = 4))) { // in and out of the house
            r.sup.networkChanged(at); r.ssh.stream("server").drop(); advanceTimeBy(2 * 60_000); runCurrent()
            assertEquals(Link.UP, r.sup.state.value.links["server"])
        }
        assertFalse(r.sup.state.value.repeatedDrops)
        // Held back by Android, on the same network: that is the battery's care.
        for (blocked in listOf(true, false)) {
            advanceTimeBy(60_000); r.sup.networkChanged(mobile.copy(joined = 4, blocked = blocked)); runCurrent()
            if (blocked) r.ssh.stream("server").drop()
        }
        advanceTimeBy(60_000); runCurrent()
        assertFalse(r.sup.state.value.repeatedDrops)
        r.ssh.stream("server").drop(); runCurrent()
        assertTrue(r.sup.state.value.repeatedDrops)
    }

    @Test
    fun `a link that falls while the phone has no network was not cut off (D95)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        repeat(4) { tunnel ->
            r.sup.networkChanged(PhoneNetwork.NONE); advanceTimeBy(4 * 60_000) // so long a silent machine is waited for
            r.ssh.stream("server").drop(); advanceTimeBy(60_000)
            r.sup.networkChanged(mobile.copy(joined = 10L + tunnel)); advanceTimeBy(60_000); runCurrent()
            assertEquals(Link.UP, r.sup.state.value.links["server"])
        }
        assertFalse(r.sup.state.value.repeatedDrops)
    }

    @Test
    fun `what began while the phone was away rings when it is back - the first list of all does not`() = runTest {
        val r = rig(Mode.BACKGROUND)
        r.sup.networkChanged(wifi)
        r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t1", "done"), Hc.terminal("desk/t1", "working")))
        runCurrent()
        r.sup.networkChanged(PhoneNetwork.NONE)
        r.ssh.stream("server").drop()
        advanceTimeBy(8 * 3_600_000); runCurrent()
        assertEquals(Link.OFFLINE, r.sup.state.value.links["server"])
        r.sup.networkChanged(wifi.copy(joined = 3)); runCurrent()
        r.ssh.stream("server").say(Hc.snapshot(90, Hc.terminal("t1", "done"), Hc.terminal("t2", "blocked"), Hc.terminal("desk/t1", "working"), Hc.terminal("desk/t2", "done"), Hc.terminal("nas/t1", "done")))
        runCurrent()
        assertEquals(listOf("desk/t2" to DisplayState.DONE, "server/t2" to DisplayState.BLOCKED), r.alerts.map { it.address to it.state }.sortedBy { it.first }) // nas is new here itself
    }

    @Test
    fun `at the start each machine's own list is no news, whatever the others had shown of it`() = runTest {
        val r = rig()
        r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t1", "done"), Hc.terminal("desk/t1", "done")))
        r.ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("t1", "done"), Hc.terminal("t2", "blocked")))
        runCurrent()
        assertEquals(emptyList(), r.alerts)
    }

    // ── letting go ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `what a link says that was let go does not count for the one that has followed it`() = runTest {
        // Its connection takes up to a second to close. Meanwhile the app is put away and opened again, and the machine is linked anew.
        val r = rig()
        r.ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("t1", "working"))); runCurrent()
        r.ssh.live.getValue("desk").onClose = {
            kotlinx.coroutines.runBlocking { r.sup.setMode(Mode.BACKGROUND); r.sup.setMode(Mode.FOREGROUND) }
            testScheduler.runCurrent()
            r.ssh.stream("desk").say(Hc.snapshot(2, Hc.terminal("t1", "working")))
            testScheduler.runCurrent()
            assertEquals(Link.UP, r.sup.state.value.links["desk"])
        }
        r.ssh.stream("desk").drop(); runCurrent()
        assertEquals(2, r.ssh.connects["desk"])
        assertEquals(Link.UP, r.sup.state.value.links["desk"])
        assertTrue("desk/t1" in r.sup.state.value.sessions)
        advanceTimeBy(10_000); runCurrent()
        assertEquals(2 to Link.UP, r.ssh.connects["desk"] to r.sup.state.value.links["desk"])
    }

    @Test
    fun `a line that was still being read as its machine was let go brings nothing back`() = runTest {
        // A long list takes a while to read. Put back, it stood in front of what the background machine tells of that one, and no alert of its came any more.
        var meanwhile: () -> Unit = {}
        val slow = object : SessionSystem by HcSystem {
            override fun parse(line: String) = HcSystem.parse(line).also { meanwhile.also { meanwhile = {} }() }
        }
        val ssh = FakeSsh()
        val sup = Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock = { testScheduler.currentTime }, systems = SessionSystems(listOf(slow)))
        val alerts = mutableListOf<Alert>()
        backgroundScope.launch { sup.alerts.collect { alerts += it } }
        sup.start(Mode.FOREGROUND); runCurrent()
        ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("desk/t1", "working"))); runCurrent()
        meanwhile = { kotlinx.coroutines.runBlocking { sup.setMode(Mode.BACKGROUND) } }
        ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("t1", "working"), Hc.terminal("t2", "working"))); runCurrent()
        assertEquals(setOf("desk/t1"), sup.state.value.sessions.keys)
        ssh.stream("server").say(Hc.snapshot(2, Hc.terminal("desk/t1", "working")), Hc.status(3, "desk/t1", "blocked")); runCurrent()
        assertEquals(listOf("desk/t1" to DisplayState.BLOCKED), alerts.map { it.address to it.state })
    }

    @Test
    fun `it is stopped while it is still beginning, from another thread - on the phone that one is the app's own`() = runBlocking<Unit> {
        // One in three hundred times it walked through the links while they were being made, and the app was gone.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val never = object : com.yorahm.ssh.SshConnector {
            override suspend fun connect(host: com.yorahm.ssh.SshHost, credentials: com.yorahm.ssh.SshCredentials, keepAliveSec: Int) = awaitCancellation()
            override suspend fun reach(host: com.yorahm.ssh.SshHost, at: Address) = awaitCancellation()
        }
        val random = java.util.Random(1)
        repeat(4_000) { n ->
            val sup = Supervisor(never, FakeSsh.credentials, config, scope)
            sup.start(Mode.FOREGROUND)
            if (n % 2 == 0) sup.request(Mode.BACKGROUND)
            val until = System.nanoTime() + random.nextInt(150_000)
            while (System.nanoTime() < until) Thread.onSpinWait()
            sup.stop()
        }
        scope.cancel()
    }

    /** On real threads, since the order of things is what this is about. [then] comes right behind the start; what is left dialling is counted when all is quiet. */
    private suspend fun startedOften(times: Int, first: Mode, quiet: (List<Supervisor>, dialling: Int) -> Boolean, then: (Supervisor, Int) -> Unit): Pair<List<Supervisor>, Int> = coroutineScope {
        val dialling = java.util.concurrent.atomic.AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val waits = object : com.yorahm.ssh.SshConnector {
            override suspend fun connect(host: com.yorahm.ssh.SshHost, credentials: com.yorahm.ssh.SshCredentials, keepAliveSec: Int) = awaitCancellation()
            override suspend fun reach(host: com.yorahm.ssh.SshHost, at: Address): com.yorahm.ssh.Reached {
                dialling.incrementAndGet()
                try { awaitCancellation() } finally { dialling.decrementAndGet() }
            }
        }
        val all = List(times) { n -> Supervisor(waits, FakeSsh.credentials, config, scope).also { it.start(first); then(it, n) } }
        delay(500)
        for (n in 1..200) if (quiet(all, dialling.get())) break else delay(50) // on a busy PC the last ones have not had their turn yet
        val left = dialling.get()
        scope.cancel()
        all to left
    }

    @Test
    fun `nobody is left dialling for one that was stopped in the moment it began`() = runBlocking<Unit> {
        // Such a one went on until the app's process ended, and ended the stream of its successor on the same machine again and again.
        val random = java.util.Random(1)
        val (_, left) = startedOften(20_000, Mode.FOREGROUND, quiet = { _, dialling -> dialling == 0 }) { sup, _ ->
            val until = System.nanoTime() + random.nextInt(150_000)
            while (System.nanoTime() < until) Thread.onSpinWait()
            sup.stop()
        }
        assertEquals(0, left)
    }

    @Test
    fun `started for the background and opened in the same moment, the app is in front`() = runBlocking<Unit> {
        // The system starts the service again while somebody opens the app: the other machines stayed closed until it was left once.
        fun Supervisor.front() = state.value.mode == Mode.FOREGROUND && state.value.links.size == 3
        val (all, _) = startedOften(3_000, Mode.BACKGROUND, quiet = { all, _ -> all.all { it.front() } }) { sup, _ -> sup.request(Mode.FOREGROUND) }
        assertEquals(0, all.count { !it.front() })
    }

    @Test
    fun `the connection goes in the moment its stream begins - whichever moment that is, there is another one`() = runTest {
        // Ended before its first step the stream told nobody, and the machine stood as linked, with nothing coming from it, until the app was opened.
        for (mode in Mode.entries) for (steps in 0..60) {
            val r = rig(mode)
            r.ssh.stream("server").drop()
            var first: FakeSsh.Conn? = null
            r.ssh.onConnect = {
                first = it
                backgroundScope.launch { repeat(steps) { yield() }; it.go(); r.sup.networkChanged(mobile) }
            }
            advanceTimeBy(60_000); runCurrent()
            val now = r.ssh.live.getValue("server")
            assertEquals(listOf(true, false, 1), listOf(now !== first, now.closed, now.streams.size), "$mode, $steps steps")
            r.sup.stop(); runCurrent()
        }
    }

    // ── by way of the background machine (D180) ───────────────────────────────────────────────────────────────

    /** desk and nas are at home; server has a port open to the outside. */
    private val house = WatchConfig(
        FakeSsh.hosts.map { if (it.name == "server") it else it.copy(addresses = listOf(Address(it.addresses.single().host.replace("100.0", "192.168")))) }, backgroundHost = "server",
    )

    private fun TestScope.away(script: FakeSsh.() -> Unit = {}): Rig {
        val ssh = FakeSsh().apply { beyond += listOf("desk", "nas") }.apply(script)
        val sup = Supervisor(ssh, FakeSsh.credentials, house, backgroundScope, clock = { testScheduler.currentTime })
        val alerts = mutableListOf<Alert>()
        backgroundScope.launch { sup.alerts.collect { alerts += it } }
        sup.networkChanged(mobile)
        sup.start(Mode.FOREGROUND)
        runCurrent()
        return Rig(ssh, sup, alerts)
    }

    private fun TestScope.home(r: Rig) { r.sup.networkChanged(wifi); runCurrent() }
    private val Rig.links get() = sup.state.value.run { links.mapValues { (host, link) -> listOfNotNull(link, via[host]) } }

    @Test
    fun `away from home the others are linked through the background machine, each over a connection of its own`() = runTest {
        val r = away()
        assertEquals(mapOf("desk" to listOf(Link.UP, "server"), "server" to listOf(Link.UP), "nas" to listOf(Link.UP, "server")), r.links)
        assertEquals(listOf(60, 0, 0), r.ssh.made("server").map { it.keepAliveSec }) // its own link, and two that lead on and ask nothing themselves
        assertEquals(1, r.ssh.live.getValue("server").streams.size)
        r.ssh.stream("desk").say(Hc.snapshot(1, Hc.terminal("t1", "working")), Hc.status(2, "t1", "blocked"))
        runCurrent()
        assertEquals(listOf("desk/t1"), r.alerts.map { it.address })
        // The app leaves the screen: only the background machine stays, and nothing of the ways through it.
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        assertEquals(listOf(false, true, true), r.ssh.made("server").map { it.closed })
        assertEquals(mapOf("desk" to listOf<Any>(Link.CLOSED), "server" to listOf(Link.UP), "nas" to listOf(Link.CLOSED)), r.links)
    }

    @Test
    fun `without the background machine the others say what they said before, and are linked as soon as it is back`() = runTest {
        val r = away { failNext["server"] = 3 }
        advanceTimeBy(13_000); runCurrent()
        assertEquals(mapOf("desk" to listOf<Any>(Link.AWAY), "server" to listOf(Link.DOWN), "nas" to listOf(Link.AWAY)), r.links)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(setOf<Any>(Link.UP), r.links.values.map { it.first() }.toSet())
        // It is started anew: its own link falls, and so do those that lead through it.
        advanceTimeBy(60_000)
        r.ssh.failNext["server"] = 2
        r.ssh.made("server").filter { !it.closed }.forEach { it.streams.forEach { s -> s.drop() } }
        r.ssh.stream("desk").drop(); r.ssh.stream("nas").drop()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(setOf(Link.DOWN), r.sup.state.value.links.values.toSet())
        advanceTimeBy(13_000); runCurrent()
        assertEquals(mapOf("desk" to listOf<Any>(Link.UP, "server"), "server" to listOf(Link.UP), "nas" to listOf(Link.UP, "server")), r.links)
        advanceTimeBy(1); runCurrent()
        assertEquals(setOf(listOf(Link.UP, "server"), listOf(Link.UP)), r.links.values.toSet())
    }

    @Test
    fun `while the background machine is on its way nobody says that the others are out of reach`() = runTest {
        val slow = object : com.yorahm.ssh.SshConnector by FakeSsh() {
            val ssh = FakeSsh().apply { beyond += listOf("desk", "nas") }
            override suspend fun reach(host: com.yorahm.ssh.SshHost, at: Address) = delay(500).let { ssh.reach(host, at) }
        }
        val sup = Supervisor(slow, FakeSsh.credentials, house, backgroundScope, clock = { testScheduler.currentTime })
        val said = mutableListOf<Link?>()
        backgroundScope.launch { sup.state.collect { s -> s.links["desk"].let { if (it != said.lastOrNull()) said += it } } }
        fun news(): List<Link?> { advanceTimeBy(2_000); runCurrent(); return said.toList().also { said.clear() } }
        sup.networkChanged(mobile); sup.start(Mode.FOREGROUND)
        assertEquals(listOf(null, Link.CONNECTING, Link.UP).filterNotNull(), news().filterNotNull())
        // Out of the tunnel, back in front, and by a tap.
        for (ask in listOf<suspend () -> Unit>({ sup.networkChanged(PhoneNetwork.NONE); runCurrent(); sup.networkChanged(mobile) }, { sup.setMode(Mode.FOREGROUND) }, { sup.retry(listOf("desk")) })) {
            slow.ssh.live.values.toList().forEach { it.streams.last().drop() }
            runCurrent(); said.clear()
            ask()
            assertEquals(listOf(Link.CONNECTING, Link.UP), news().filter { it != Link.OFFLINE }, "$said")
            advanceTimeBy(70_000)
        }
    }

    @Test
    fun `at home it moves to a way of its own - once the stream has begun there, and nobody sees a gap`() = runTest {
        val r = away()
        r.ssh.stream("desk").say(Hc.snapshot(5, Hc.terminal("t1", "working"))); runCurrent()
        val through = r.ssh.live.getValue("desk")
        val seen = mutableSetOf<Pair<Link?, Boolean>>()
        backgroundScope.launch { r.sup.state.collect { seen += it.links["desk"] to ("desk/t1" in it.sessions) } }
        home(r)
        val own = r.ssh.live.getValue("desk")
        assertTrue(own !== through && !through.closed && through.streams.size == 1, "the old one goes on until the other has said something")
        assertEquals("server", r.sup.state.value.via["desk"])
        through.streams.single().say(Hc.status(6, "t1", "blocked")); runCurrent()
        assertEquals(1, r.alerts.size)
        own.streams.last().say(Hc.snapshot(6, Hc.terminal("t1", "blocked"))); runCurrent()
        assertEquals(listOf(true, true, false), listOf(through.closed, through.through?.closed, own.closed))
        assertEquals(listOf<Any>(Link.UP), r.links["desk"])
        own.streams.last().say(Hc.snapshot(7, Hc.terminal("t1", "blocked"))); runCurrent()
        assertEquals(setOf<Pair<Link?, Boolean>>(Link.UP to true), seen)
        assertEquals(1, r.alerts.size) // and no alert came twice
        assertEquals(listOf("server"), r.sup.state.value.via.values.toList()) // nas has not said anything yet
    }

    @Test
    fun `put away in the very moment of a move - nothing is left open, whichever moment that is`() = runTest {
        for (steps in 0..80) {
            val r = away()
            home(r)
            r.ssh.stream("desk").say(Hc.snapshot(6, Hc.terminal("t1", "working")))
            backgroundScope.launch { repeat(steps) { yield() }; r.sup.setMode(Mode.BACKGROUND) }
            runCurrent(); advanceTimeBy(30_000); runCurrent()
            assertEquals(listOf("server"), r.ssh.made.filter { !it.closed }.map { it.host }, "$steps steps after the first line on the new way")
            assertEquals(Link.CLOSED, r.sup.state.value.links["desk"], "$steps")
            r.sup.stop(); runCurrent()
        }
    }

    @Test
    fun `the background machine's own list brings a session of a machine that did not answer - then that one is tried at once`() = runTest {
        // hc says nothing when a machine goes, and sends its whole list again when it is back (measured with hc 0.1.21).
        for (says in listOf(Hc.missed(90, Hc.terminal("t1", "working"), Hc.terminal("desk/t1", "working")), Hc.status(90, "desk/t1", "working"))) {
            val r = away { beyond -= "desk" }
            r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t1", "working"))); advanceTimeBy(500_000); runCurrent()
            assertEquals(listOf<Any>(Link.DOWN), r.links["desk"])
            r.ssh.beyond += "desk"
            r.ssh.stream("server").say(Hc.status(5, "t1", "working"), Hc.status(6, "nas/t1", "working"), """{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":6}}"""); advanceTimeBy(1_000); runCurrent()
            assertEquals(listOf<Any>(Link.DOWN), r.links["desk"]) // nothing of it so far
            r.ssh.stream("server").say(says); runCurrent()
            assertEquals(listOf(Link.UP, "server"), r.links["desk"], says)
        }
        // Another machine's list is not the background machine's.
        val r = away { beyond -= "desk" }
        advanceTimeBy(500_000)
        r.ssh.beyond += "desk"
        r.ssh.stream("nas").say(Hc.snapshot(1, Hc.terminal("desk/t1", "working"))); advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf<Any>(Link.DOWN), r.links["desk"])
    }

    @Test
    fun `the streams that stay end what this phone has left behind there, and the first look at another way does not`() = runTest {
        val ssh = FakeSsh().apply { beyond += listOf("desk", "nas") }
        val mark = "yorahm-0b5c2d1e"
        val sup = Supervisor(ssh, FakeSsh.credentials, house, backgroundScope, clock = { testScheduler.currentTime }, mark = mark)
        sup.networkChanged(mobile); sup.start(Mode.FOREGROUND); runCurrent()
        // Each entry of the list has a mark of its own, also where two of them are one machine, and so has each session system.
        fun full(name: String) = RemoteCommand.newest("$mark-hc-$name", HcCommands.full)
        assertEquals(listOf("desk", "nas", "server").associateWith { listOf(full(it)) }, ssh.live.mapValues { (_, c) -> c.streams.map { it.command } })
        // desk is at home now. Were its stream there marked before the other one has gone, it would end that one, and the list would lose desk for a moment.
        sup.networkChanged(wifi); runCurrent()
        assertEquals(listOf(HcCommands.full), ssh.live.getValue("desk").streams.map { it.command })
        ssh.stream("desk").say(Hc.snapshot(1)); runCurrent()
        assertEquals(listOf(HcCommands.full, full("desk")), ssh.live.getValue("desk").streams.map { it.command })
        sup.setMode(Mode.BACKGROUND); runCurrent()
        assertEquals(RemoteCommand.newest("$mark-hc-server", HcCommands.background(true)), ssh.stream("server").command)
    }

    @Test
    fun `a name from an older version that is no single word is no reason to have no stream`() = runTest {
        val ssh = FakeSsh()
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts.take(1).map { it.copy(name = "my desk; x") }), backgroundScope, clock = { testScheduler.currentTime }, mark = "yorahm-0b5c2d1e")
        sup.start(Mode.FOREGROUND); runCurrent()
        assertEquals(RemoteCommand.newest("yorahm-0b5c2d1e-hc-my-desk--x", HcCommands.full), ssh.stream("my desk; x").command)
    }

    @Test
    fun `a way of its own on which nothing is said is none`() = runTest {
        val r = away()
        val through = r.ssh.live.getValue("desk")
        home(r)
        val own = r.ssh.live.getValue("desk")
        advanceTimeBy(10_000); runCurrent()
        assertEquals(listOf(true, false), listOf(own.closed, through.closed))
        assertEquals("server", r.sup.state.value.via["desk"])
        advanceTimeBy(300_000); runCurrent()
        r.ssh.stream("desk").say(Hc.snapshot(1)); runCurrent() // the next look, five minutes later
        assertEquals(listOf(true, null), listOf(through.closed, r.sup.state.value.via["desk"]))
    }

    @Test
    fun `what is under way ends where it began, what begins later goes the new way, and only then the old one closes`() = runTest {
        for (what in listOf<suspend (com.yorahm.ssh.SshConnection) -> Any>(
            { it.exec("ls") }, { it.upload("/a", "a".byteInputStream()) }, { it.download("/f", java.io.ByteArrayOutputStream(), 9) }, { it.size("/f") }, { it.readRange("/f", 0, 1).size },
        )) {
            val r = away()
            val through = r.ssh.live.getValue("desk").apply { answerMs = 60_000; files["/f"] = byteArrayOf(1) }
            val before = checkNotNull(r.sup.connection("desk"))
            var ended: Any? = null
            backgroundScope.launch { ended = runCatching { what(before) } }
            runCurrent()
            home(r)
            r.ssh.live.getValue("desk").apply { files["/f"] = byteArrayOf(1); streams.last().say(Hc.snapshot(1)) }; runCurrent()
            assertEquals(null, r.sup.state.value.via["desk"])
            assertFalse(through.closed)
            what(before) // whoever got the connection before the move need not know of it
            assertEquals(null, ended)
            advanceTimeBy(60_000); runCurrent()
            assertTrue((ended as Result<*>).isSuccess, "$ended")
            assertTrue(through.closed)
        }
    }

    @Test
    fun `a conversation is not told that the connection broke when it was replaced`() = runTest {
        val r = away()
        val through = r.ssh.live.getValue("desk").apply { answerMs = 60_000 }
        val c = checkNotNull(r.sup.connection("desk"))
        var ended: Any? = null
        fun follow() = backgroundScope.launch { ended = runCatching { c.lines("follow").collect {} } }.let { runCurrent() }
        follow()
        backgroundScope.launch { c.exec("ls") } // so that the old connection stays for a while
        home(r)
        r.ssh.live.getValue("desk").streams.last().say(Hc.snapshot(1)); runCurrent()
        assertEquals(null, ended)
        through.streams.last { it.command == "follow" }.drop(); runCurrent()
        assertEquals(Result.success(Unit), ended)
        // One that breaks by itself does say so.
        follow()
        r.ssh.live.getValue("desk").streams.last { it.command == "follow" }.drop(); runCurrent()
        assertTrue((ended as Result<*>).isFailure)
    }

    @Test
    fun `an open conversation goes on over the new way, and its screen says nothing of it`() = runTest {
        fun FakeSsh.Conn.holds(vararg texts: String) = apply {
            reply = { command ->
                when (command.substringAfter("sys.argv[1])))' ").split(" ")[1]) {
                    "resolve" -> """{"sct":"resolved","pid":42,"sessionId":"aaaaaaaa-2222-3333-4444-555555555555","cwd":"/w","exists":true,"window":{"all":null,"models":{}}}"""
                    "page" -> (listOf("""{"sct":"page","from":0,"to":${texts.size * 100},"size":${texts.size * 100}}""") + texts.mapIndexed { i, t -> """{"sctOffset":${i * 100},"type":"user","message":{"content":"$t"}}""" }).joinToString("\n")
                    else -> """{"sct":"subagents","list":[]}"""
                }
            }
        }
        val r = away()
        r.ssh.live.getValue("desk").holds("one")
        val feed = ConversationFeed("desk/t5", r.sup::connection, backgroundScope)
        feed.start(); runCurrent()
        val phases = mutableSetOf<FeedPhase>()
        backgroundScope.launch { feed.view.collect { phases += it.phase } }
        home(r)
        val own = r.ssh.live.getValue("desk").holds("one", "two")
        own.streams.last().say(Hc.snapshot(1)); advanceTimeBy(3_100); runCurrent()
        assertEquals(listOf("one", "two"), feed.view.value.items.map { (it as com.yorahm.core.transcript.ChatItem.User).text })
        assertTrue(own.streams.last().command.contains(" follow "))
        assertEquals(setOf(FeedPhase.LIVE), phases.toSet())
    }

    @Test
    fun `it is looked for soon at first, then every five minutes, and only in front`() = runTest {
        val r = away { away += "desk" }
        home(r); advanceTimeBy(1_000_000)
        fun looks() = r.ssh.tried.count { it == "desk" }.also { r.ssh.tried.clear() }
        assertEquals(1 + 3, looks()) // coming home, and at 300, 600 and 900 seconds
        r.sup.setMode(Mode.BACKGROUND); r.sup.setMode(Mode.FOREGROUND); runCurrent()
        assertEquals(1, looks())
        advanceTimeBy(20_001)
        assertEquals(1, looks()) // linked through the other one just now: soon once more, for what was only slow to answer
        backgroundScope.launch { r.sup.holding("desk") { awaitCancellation() } }; runCurrent()
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        r.sup.networkChanged(mobile); r.sup.networkChanged(wifi.copy(joined = 5)); advanceTimeBy(800_000)
        assertEquals(0, looks()) // what keeps it linked now ends where it is
        assertEquals("server", r.sup.state.value.via["desk"])
        r.sup.setMode(Mode.FOREGROUND); runCurrent()
        assertEquals(1, looks()) // and at once when somebody looks
        // Other routes in the VPN are no other network for it.
        r.sup.networkChanged(wifi.copy(joined = 5, vpn = tailnetOf(1))); advanceTimeBy(1); runCurrent()
        assertEquals(1, looks())
        for (n in 2..9) { r.sup.networkChanged(wifi.copy(joined = 5, vpn = tailnetOf(1, n))); advanceTimeBy(3_000) }
        assertEquals(0, looks())
    }

    @Test
    fun `what a login's own scripts say first is no stream yet`() = runTest {
        // One such line, with nothing behind it, and the way through the background machine was given up for one on which no list came.
        val r = away()
        home(r)
        r.ssh.stream("desk").say("Welcome to desk!", "{}", """{"jsonrpc":"2.0"}"""); runCurrent()
        assertEquals("server", r.sup.state.value.via["desk"])
        r.ssh.stream("desk").say(Hc.snapshot(1)); runCurrent()
        assertEquals(listOf<Any>(Link.UP), r.links["desk"])
    }

    @Test
    fun `the end of a long sleep looks for it as well`() = runTest {
        val r = away { away += "desk" }
        home(r); advanceTimeBy(30_000); runCurrent()
        r.ssh.away -= "desk"
        r.sup.wake(); runCurrent()
        r.ssh.stream("desk").say(Hc.snapshot(1)); runCurrent()
        assertEquals(listOf<Any>(Link.UP), r.links["desk"])
    }

    @Test
    fun `what goes on over the old way hears of the phone's network as well`() = runTest {
        // Right after the way home, in the lift: the photo was cut off there, because nobody had told that connection.
        val r = away()
        val through = r.ssh.live.getValue("desk").apply { answerMs = 60_000 }
        backgroundScope.launch { runCatching { r.sup.connection("desk")?.upload("/photo", "a".byteInputStream()) } }; runCurrent()
        home(r)
        val own = r.ssh.live.getValue("desk").apply { streams.last().say(Hc.snapshot(1)) }; runCurrent()
        assertEquals(listOf<Any>(Link.UP), r.links["desk"])
        r.sup.networkChanged(PhoneNetwork.NONE); runCurrent()
        assertEquals(listOf(false, false, false), listOf(through.closed, through.hasNetwork, own.hasNetwork))
        r.sup.networkChanged(wifi.copy(blocked = true)); runCurrent()
        assertEquals(0, through.keepAliveSec)
        r.sup.networkChanged(wifi); r.sup.setKeepAlive(300); runCurrent()
        assertEquals(listOf(true, true, 300), listOf(through.hasNetwork, own.hasNetwork, through.keepAliveSec))
        advanceTimeBy(60_000); runCurrent()
        assertTrue(through.closed)
        r.sup.setKeepAlive(60); runCurrent()
        assertEquals(300, through.keepAliveSec) // and once it is done, nobody thinks of it any more
    }

    @Test
    fun `a way of its own that did not hold is looked for again after ten minutes only`() = runTest {
        val r = away()
        home(r)
        r.ssh.stream("desk").say(Hc.snapshot(1)); advanceTimeBy(59_000)
        assertEquals(null, r.sup.state.value.via["desk"])
        r.ssh.away += "desk"
        r.ssh.stream("desk").drop(); advanceTimeBy(2_001); runCurrent()
        assertEquals("server", r.sup.state.value.via["desk"])
        r.ssh.tried.clear()
        advanceTimeBy(599_000); assertEquals(0, r.ssh.tried.count { it == "desk" })
        advanceTimeBy(1_001); assertEquals(1, r.ssh.tried.count { it == "desk" })
        // One that held for a while is worth another look soon.
        r.ssh.away -= "desk"; advanceTimeBy(300_000); runCurrent()
        r.ssh.stream("desk").say(Hc.snapshot(1)); advanceTimeBy(61_000)
        assertEquals(null, r.sup.state.value.via["desk"])
        r.ssh.away += "desk"
        r.ssh.stream("desk").drop(); advanceTimeBy(2_001); runCurrent()
        r.ssh.tried.clear()
        advanceTimeBy(20_001); assertEquals(1, r.ssh.tried.count { it == "desk" })
    }

    @Test
    fun `what is still to be sent as the app goes is taken through the background machine too, and then that way closes`() = runTest {
        val r = away()
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        assertEquals(Link.CLOSED, r.sup.state.value.links["desk"])
        backgroundScope.launch { r.sup.holding("desk") { delay(1_000); checkNotNull(r.sup.connection("desk")).upload("/photo", "a".byteInputStream()) } }
        advanceTimeBy(500); runCurrent()
        assertEquals(listOf(Link.UP, "server"), r.links["desk"])
        advanceTimeBy(1_000); runCurrent()
        val used = r.ssh.live.getValue("desk")
        assertEquals(listOf(true, true, true), listOf("/photo" in used.files, used.closed, used.through?.closed))
        assertEquals(listOf<Any>(Link.CLOSED), r.links["desk"])
        assertFalse(r.ssh.live.getValue("server").closed)
    }

    @Test
    fun `everything is let go together, also what a move has left open`() = runTest {
        val r = away()
        val through = r.ssh.live.getValue("desk").apply { answerMs = 3_600_000 }
        backgroundScope.launch { runCatching { r.sup.connection("desk")?.exec("ls") } }; runCurrent()
        home(r)
        r.ssh.stream("desk").say(Hc.snapshot(1)); runCurrent()
        assertFalse(through.closed)
        r.sup.stop(); runCurrent()
        assertTrue(r.ssh.made.all { it.closed })
        assertTrue(through.through?.closed == true)
    }

    @Test
    fun `background machine defaults to the first one, not a fixed name`() {
        // D171: someone else's machines are not called server.
        assertEquals("desk", WatchConfig(FakeSsh.hosts).backgroundHost)
        assertEquals("", WatchConfig(emptyList()).backgroundHost)
    }

    @Test
    fun `background keepalive relaxes to 300 s when calm and returns to 60 s immediately on work or waiting (D280)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        val conn = r.ssh.live.getValue("server")
        // Before the first list arrives, state is unknown: stays at 60 s.
        assertEquals(60, conn.keepAliveSec)
        assertEquals(60, r.sup.keepAliveSec)

        // Empty list: calm -> 300 s.
        r.ssh.stream("server").say(Hc.snapshot(1)); runCurrent()
        assertEquals(300, conn.keepAliveSec)
        assertEquals(300, r.sup.keepAliveSec)

        // A relayed session on another machine starts working -> 60 s at once.
        r.ssh.stream("server").say(Hc.snapshot(2, Hc.terminal("desk/t1", "working"))); runCurrent()
        assertEquals(60, conn.keepAliveSec)
        assertEquals(60, r.sup.keepAliveSec)

        // Finishes -> back to 300 s.
        r.ssh.stream("server").say(Hc.status(3, "desk/t1", "done")); runCurrent()
        assertEquals(300, conn.keepAliveSec)

        // Waiting for an answer (blocked) -> 60 s.
        r.ssh.stream("server").say(Hc.status(4, "desk/t1", "blocked")); runCurrent()
        assertEquals(60, conn.keepAliveSec)

        // Idle -> 300 s.
        r.ssh.stream("server").say(Hc.status(5, "desk/t1", "idle")); runCurrent()
        assertEquals(300, conn.keepAliveSec)

        // Background task still running -> 60 s.
        r.ssh.stream("server").say(
            """{"jsonrpc":"2.0","method":"event","params":{"data":{"records":{},"reported":true,"status":{"app":"claude-code","state":"working","msg":"1 shell still running"}},"seq":6,"terminal":"desk/t1","type":"status"}}""",
        ); runCurrent()
        assertEquals(60, conn.keepAliveSec)

        // Calm again, then app opens -> 60 s; app closes -> 300 s.
        r.ssh.stream("server").say(Hc.status(7, "desk/t1", "done")); runCurrent()
        assertEquals(300, conn.keepAliveSec)
        r.sup.setMode(Mode.FOREGROUND); runCurrent()
        assertEquals(60, conn.keepAliveSec)
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        assertEquals(300, conn.keepAliveSec)
        assertEquals(listOf(60, 300, 60, 300, 60, 300, 60, 300, 60, 300), conn.keepAlives)
    }

    @Test
    fun `where work that begins is not told of the keepalive stays at 60 s (D280)`() = runTest {
        val ssh = FakeSsh()
        Supervisor(ssh, FakeSsh.credentials, config.copy(workingInBackground = false), backgroundScope, clock = { testScheduler.currentTime }).start(Mode.BACKGROUND); runCurrent()
        ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t1", "done"))); runCurrent()
        assertEquals(60, ssh.live.getValue("server").keepAliveSec)
    }

    @Test
    fun `background keepalive stays at 60 s for untold sessions and when stream ends (D280)`() = runTest {
        val own = WholeRecords("own", "y")
        val systems = SessionSystems(listOf(HcSystem, own))
        val ssh = FakeSsh(systems).apply { has["server"] = FakeSsh.there(own) }
        val sup = Supervisor(ssh, FakeSsh.credentials, config, backgroundScope, clock = { testScheduler.currentTime }, systems = systems)
        sup.start(Mode.BACKGROUND); runCurrent()
        val conn = ssh.live.getValue("server")

        // Untold session (status omitted) keeps it at 60 s.
        ssh.stream("server", own.background(true)).say(
            own.list("""{"address":"y.1","state":"live"}"""),
        ); runCurrent()
        assertEquals(60, conn.keepAliveSec)

        // Becomes calm -> 300 s.
        ssh.stream("server", own.background(true)).say(
            own.list(own.record("y.1", "idle", 1)),
        ); runCurrent()
        assertEquals(300, conn.keepAliveSec)

        // Stream fails (state unknown again) -> 60 s immediately.
        ssh.stream("server", own.background(true)).fails(); runCurrent()
        assertEquals(60, conn.keepAliveSec)
    }

    @Test
    fun `night measurement overrides automatic keepalive until cleared (D86·D280)`() = runTest {
        val r = rig(Mode.BACKGROUND)
        val conn = r.ssh.live.getValue("server")
        r.ssh.stream("server").say(Hc.snapshot(1, Hc.terminal("t1", "idle"))); runCurrent()
        assertEquals(300, conn.keepAliveSec)

        // Night measurement forces 60 s even while calm.
        r.sup.setKeepAlive(60); runCurrent()
        assertEquals(60, conn.keepAliveSec)
        assertEquals(60, r.sup.keepAliveForced)

        // Night measurement forces 300 s even when a session starts working.
        r.sup.setKeepAlive(300); runCurrent()
        r.ssh.stream("server").say(Hc.status(2, "t1", "working")); runCurrent()
        assertEquals(300, conn.keepAliveSec)

        // Night measurement ends (null): immediately returns to automatic 60 s for the working session.
        r.sup.setKeepAlive(null); runCurrent()
        assertEquals(null, r.sup.keepAliveForced)
        assertEquals(60, conn.keepAliveSec)

        // Session finishes -> automatic 300 s.
        r.ssh.stream("server").say(Hc.status(3, "t1", "done")); runCurrent()
        assertEquals(300, conn.keepAliveSec)
    }
}
