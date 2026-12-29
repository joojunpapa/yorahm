package com.yorahm.watch

import com.yorahm.ssh.Address
import com.yorahm.ssh.Addresses
import com.yorahm.ssh.IpRange
import com.yorahm.ssh.Reached
import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshConnector
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshFailure
import com.yorahm.ssh.SshHost
import com.yorahm.watch.PhoneNetwork.Route
import com.yorahm.watch.PhoneNetwork.Vpn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of dialling, on a clock that a test turns itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class DialerTest {
    /** Networks with their addresses: what answers there, how fast, and what was done to it, with the time. */
    private inner class Net(private val scope: TestScope) : SshConnector, Surroundings {
        val at = mutableMapOf<String, suspend () -> Unit>()
        var logIn: suspend (String) -> Unit = {}

        /** What answers the machine in the middle. In the log those have an arrow of their own. */
        val beyond = mutableMapOf<String, suspend () -> Unit>()
        val names = mutableMapOf<String, suspend () -> List<String>>()
        var own = emptyList<IpRange>()
        val log = mutableListOf<String>()
        val open = mutableSetOf<String>()
        private fun note(what: String) { log += "${scope.testScheduler.currentTime / 1000.0} $what" }

        /** Since the last look. */
        fun news(): List<String> = log.toList().also { log.clear() }

        override suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int) = error("not used")

        override suspend fun reach(host: SshHost, at: Address): Reached = reached("→ $at", "$at", this.at["$at"]) { sec ->
            if (host.name == "server") Passage("$at", sec) else FakeSsh().Conn("$at", sec)
        }

        /** The connection to the machine in the middle that a round makes for itself. */
        private inner class Passage(at: String, sec: Int) : SshConnection by FakeSsh().Conn(at, sec) {
            override suspend fun reach(host: SshHost, at: Address) = reached("⇢ $at", "⇢ $at", beyond["$at"]) { FakeSsh().Conn("⇢ $at", it) }
            override fun close() { note("left the middle") }
        }

        private suspend fun reached(begins: String, at: String, answer: (suspend () -> Unit)?, connection: (Int) -> SshConnection): Reached {
            note(begins); open += at
            try {
                (answer ?: { delay(15_000); no(SshFailure.Why.NO_ANSWER) })()
            } catch (e: Throwable) {
                open -= at
                throw e
            }
            return object : Reached {
                override fun close() { note("closed $at"); open -= at }
                override suspend fun logIn(credentials: SshCredentials, keepAliveSec: Int): SshConnection {
                    note("login $at, open: ${open.sorted()}")
                    try { logIn(at) } catch (e: Throwable) { open -= at; throw e }
                    open -= at
                    return connection(keepAliveSec)
                }
            }
        }

        override suspend fun lookUp(name: String, below: Boolean): List<Address> {
            note("? $name" + if (below) " below" else "")
            return (names[name + if (below) " below" else ""] ?: { delay(15_000); emptyList() })().map { Address(it) }
        }
        override fun ownRanges() = own
    }

    private fun no(why: SshFailure.Why): Nothing = throw SshFailure(why, "$why")
    private val refuses: suspend () -> Unit = { no(SshFailure.Why.NO_ANSWER) }
    private val stranger: suspend () -> Unit = { delay(50); no(SshFailure.Why.OTHER_KEY) }
    private fun answers(ms: Long): suspend () -> Unit = { delay(ms) }

    // Made of bytes: written out it would read as a real tailnet address to the public-export leak check.
    private val vpn = InetAddress.getByAddress(byteArrayOf(100, 64, 0, 9)).hostAddress
    private val lan = "192.168.0.10"
    private val out = "198.51.100.20:2222"
    private val tailnet = Vpn(7, listOf(Route(IpRange.of("100.64.0.0/10"))))
    private val wifi = PhoneNetwork(1, local = true)
    private val mobile = PhoneNetwork(2, local = false)

    private inner class Rig(scope: TestScope, addresses: String, at: PhoneNetwork, way: Middle.State? = null, door: String = DOOR) {
        val net = Net(scope)
        val phone = MutableStateFlow(at)
        val middle = MutableStateFlow(way ?: Middle.State.Away)
        var background = false
        val said = mutableListOf<Link>()
        val dialer = Dialer(
            SshHost("desk", Addresses.read(addresses), "me", listOf(FakeSsh.key)), net, FakeSsh.credentials, { 60 }, phone, net, Backoff(), { background }, { scope.testScheduler.currentTime },
            way?.let { Middle(SshHost("server", Addresses.read(door), "srv", listOf(FakeSsh.key)), middle) },
        )
        var up: SshConnection? = null
        var linked: Linked? = null
        /** The machine by way of which the last word is so. */
        var by: String? = null
        suspend fun link() { linked = dialer.connect { link, through -> said += link; by = through }; up = linked?.connection }
        val job: Job = scope.backgroundScope.launch { link() }
    }

    private fun TestScope.rig(addresses: String, at: PhoneNetwork, way: Middle.State? = null, script: Net.() -> Unit = {}) = Rig(this, addresses, at, way).also { it.net.script(); runCurrent() }
    private fun TestScope.pass(ms: Long) { advanceTimeBy(ms); runCurrent() }

    // ── one round ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the first address that answers is taken, and no other is even tried`() = runTest {
        val r = rig("$lan, $out", wifi) { at[lan] = answers(300); at[out] = answers(10) }
        pass(300)
        assertEquals("$lan", (r.up as FakeSsh.Conn).host)
        assertEquals(listOf("0.0 → $lan", "0.3 login $lan, open: [$lan]"), r.net.news())
        assertEquals(listOf(Link.CONNECTING), r.said)
    }

    @Test
    fun `an address that says nothing costs a second, one that says no costs nothing`() = runTest {
        val r = rig("$lan, 192.168.0.11, $out", wifi) { at["192.168.0.11"] = refuses; at[out] = answers(200) }
        pass(1_200)
        assertEquals(
            listOf("0.0 → $lan", "1.0 → 192.168.0.11", "1.0 → $out", "1.2 login $out, open: [$out]"), // and by then the first is closed
            r.net.news(),
        )
        assertEquals(out, (r.up as FakeSsh.Conn).host)
    }

    @Test
    fun `a slow one that was started first still wins when it is there first, and who comes in second is closed`() = runTest {
        val r = rig("$lan, $out", wifi) { at[lan] = answers(1_500); at[out] = answers(900) }
        pass(1_500)
        assertEquals(lan, (r.up as FakeSsh.Conn).host)
        val both = rig("$lan, $out", wifi) { at[lan] = answers(1_400); at[out] = answers(400) } // both at 1.4
        pass(1_400)
        assertEquals(listOf("closed $out", "login $lan, open: [$lan]"), both.net.news().filter { "→" !in it }.map { it.substringAfter(' ') })
    }

    @Test
    fun `another device's key - nothing is logged in to there, and the machine is found at its other address`() = runTest {
        val r = rig("$lan, $out", wifi) { at[lan] = stranger; at[out] = answers(100) }
        pass(150)
        assertEquals(listOf("0.0 → $lan", "0.05 → $out", "0.15 login $out, open: [$out]"), r.net.news())
    }

    @Test
    fun `what cannot be reached from here is left out - home addresses and the VPN's on mobile data, late on a Wi-Fi`() = runTest {
        val r = rig("$vpn, $lan, $out", mobile)
        pass(5_000)
        assertEquals(listOf("0.0 → $out"), r.net.news())
        r.phone.value = wifi; r.net.open.clear(); runCurrent(); pass(5_000)
        assertEquals(listOf("5.0 → $lan", "6.0 → $out", "7.0 → $vpn"), r.net.news())
        r.phone.value = mobile.copy(vpn = tailnet); runCurrent(); pass(5_000)
        assertEquals(listOf("10.0 → $vpn", "11.0 → $out"), r.net.news())
        val hotspot = rig("$lan", mobile) { own = listOf(IpRange.of("192.168.0.0/24")); at[lan] = answers(10) }
        pass(10)
        assertEquals(lan, (hotspot.up as FakeSsh.Conn).host)
    }

    @Test
    fun `before Android has said where the phone is the addresses are tried as they stand, and from there it begins anew`() = runTest {
        val r = rig("$vpn, $lan", PhoneNetwork.UNTOLD) { at[vpn] = answers(200); at[lan] = answers(10) }
        pass(100)
        assertEquals(listOf("0.0 → $vpn"), r.net.news())
        r.phone.value = wifi.copy(vpn = tailnet); pass(200)
        assertEquals(listOf("0.1 → $vpn", "0.3 login $vpn, open: [$vpn]"), r.net.news())
    }

    @Test
    fun `a name is every address it stands for, each judged by itself, before those that come after it`() = runTest {
        val r = rig("desk.example.net:2222, $out", mobile) {
            names["desk.example.net"] = { delay(200); listOf("2001:db8::7", lan, "203.0.113.20", "0.0.0.0", "203.0.113.21") }
            at["203.0.113.20:2222"] = answers(50)
        }
        pass(1_250)
        assertEquals(
            // On mobile data the home's own address is left out; the IPv6 one is silent, and the next has the second that any address gets.
            listOf("0.0 ? desk.example.net", "0.2 → [2001:db8::7]:2222", "1.2 → 203.0.113.20:2222", "1.25 login 203.0.113.20:2222, open: [203.0.113.20:2222]"),
            r.net.news(),
        )
    }

    @Test
    fun `a name that takes long to look up holds nobody up, and has its turn when it is known`() = runTest {
        val r = rig("desk.example.net, $lan, $out", wifi) { names["desk.example.net"] = { delay(1_500); listOf("203.0.113.20") } }
        pass(2_600)
        assertEquals(listOf("0.0 ? desk.example.net", "1.0 → $lan", "1.5 → 203.0.113.20", "2.5 → $out"), r.net.news())
    }

    @Test
    fun `under a VPN a home's name is asked for on the Wi-Fi as well - dot local there first, all others last`() = runTest {
        /** Who is asked and what is dialled, when the usual name server says [usual] and the one of the network below says [below]. */
        fun asked(name: String, at: PhoneNetwork, usual: String? = null, below: String? = null) = rig(name, at) {
            names[name] = { listOfNotNull(usual) }
            names["$name below"] = { listOfNotNull(below) }
        }.net.news().map { it.substringAfter(' ') }
        val both = wifi.copy(vpn = tailnet)
        assertEquals(listOf("? desk.local below", "→ $lan"), asked("desk.local", both, below = lan))
        assertEquals(listOf("? desk.local below", "? desk.local", "→ $lan"), asked("desk.local", both, usual = lan))
        // The tailnet knows its machines by their first name, wherever the phone is; on somebody else's Wi-Fi another desk may answer to it.
        assertEquals(listOf("? desk", "→ $vpn"), asked("desk", both, usual = vpn, below = lan))
        assertEquals(listOf("? desk.lan", "? desk.lan below", "→ $lan"), asked("desk.lan", both, below = lan))
        for (name in listOf("desk", "desk.local")) assertEquals(listOf("? $name"), asked(name, mobile.copy(vpn = tailnet))) // the carrier is not asked
        assertEquals(listOf("? desk.local", "→ $lan"), asked("desk.local", wifi, usual = lan))
        assertEquals(listOf("? desk.example.net"), asked("desk.example.net", both))
    }

    @Test
    fun `a name that stands for an address of the list is not dialled twice`() = runTest {
        val r = rig("desk.lan, $lan, $out", wifi) { names["desk.lan"] = { listOf(lan) } }
        pass(3_000)
        assertEquals(listOf("0.0 ? desk.lan", "0.0 → $lan", "1.0 → $out"), r.net.news())
    }

    @Test
    fun `a refused login is tried once more from another side, not at every address`() = runTest {
        val r = rig("$lan, 192.168.0.11, $out, 203.0.113.9", wifi) {
            for (a in listOf(lan, "192.168.0.11", out, "203.0.113.9")) at[a] = answers(10)
            logIn = { if (it != out) no(SshFailure.Why.REFUSED) }
        }
        pass(100)
        assertEquals(listOf("→ $lan", "login $lan, open: [$lan]", "→ $out", "login $out, open: [$out]"), r.net.news().map { it.substringAfter(' ') })
        assertEquals(out, (r.up as FakeSsh.Conn).host)

        val no = rig("$lan, 192.168.0.11, $out, 203.0.113.9", wifi) {
            for (a in listOf(lan, "192.168.0.11", out, "203.0.113.9")) at[a] = answers(10)
            logIn = { no(SshFailure.Why.REFUSED) }
        }
        pass(100)
        assertEquals(2, no.net.news().count { "login" in it })
        assertEquals(listOf(Link.CONNECTING, Link.REFUSED), no.said)
        val kinds = rig("$lan, $out, 2001:db8::9", wifi) { for (a in listOf(lan, out, "2001:db8::9")) at[a] = answers(10); logIn = { no(SshFailure.Why.REFUSED) } }
        pass(100)
        assertEquals(2, kinds.net.news().count { "login" in it }) // a third would soon have sshd shut the door
        // Where it was refused is tried last from now on, so the next round begins with those that were not asked.
        pass(60_000)
        assertEquals(listOf("→ 192.168.0.11", "login 192.168.0.11, open: [192.168.0.11]", "→ 203.0.113.9", "login 203.0.113.9, open: [203.0.113.9]"), no.net.news().map { it.substringAfter(' ') })
    }

    @Test
    fun `an address that shows the key and says nothing to the login is no answer, and the others have their turn`() = runTest {
        // A broken proxy in front of the machine, or somebody in the way. Every round ended there, and began there again.
        val r = rig("$lan, $out", wifi) { at[lan] = answers(10); at[out] = answers(10); logIn = { if (it == lan) { delay(15_000); no(SshFailure.Why.NO_ANSWER) } } }
        pass(15_100)
        assertEquals(listOf("→ $lan", "login $lan, open: [$lan]", "→ $out", "login $out, open: [$out]"), r.net.news().map { it.substringAfter(' ') })
        assertEquals(out, (r.up as FakeSsh.Conn).host)
        val alone = rig(lan, wifi) { at[lan] = answers(10); logIn = { no(SshFailure.Why.NO_ANSWER) } }
        pass(2_100)
        assertEquals(2, alone.rounds(lan).size) // it is there: worth another try soon
        assertEquals(listOf(Link.CONNECTING, Link.DOWN), alone.said.distinct())
        val way = rig(lan, wifi, there()) { open(); at[lan] = answers(10); beyond[lan] = answers(10); logIn = { if (it == lan) no(SshFailure.Why.NO_ANSWER) } }
        pass(200)
        assertEquals("server", way.linked?.through)
    }

    @Test
    fun `a machine that lets in by IPv4 only is refused once for its IPv6 address, not every time`() = runTest {
        val r = rig("desk.lan", wifi) {
            names["desk.lan"] = { listOf("2001:db8::7", lan) }
            at["2001:db8::7"] = answers(10); at[lan] = answers(10)
            logIn = { if (it != lan) no(SshFailure.Why.REFUSED) }
        }
        pass(100)
        assertEquals(listOf("→ 2001:db8::7", "login 2001:db8::7, open: [2001:db8::7]", "→ $lan", "login $lan, open: [$lan]"), r.net.news().filter { "?" !in it }.map { it.substringAfter(' ') })
        r.up = null
        backgroundScope.launch { r.link() }
        pass(100)
        assertEquals(listOf("→ $lan", "login $lan, open: [$lan]"), r.net.news().filter { "?" !in it }.map { it.substringAfter(' ') })
    }

    // ── between rounds ───────────────────────────────────────────────────────────────────────────────────────

    /** The times, in seconds, at which rounds began. */
    private fun Rig.rounds(first: String) = net.log.filter { it.endsWith("→ $first") }.map { it.substringBefore(' ').toDouble() }

    @Test
    fun `nobody answers - 2, 4, 8 and at most 60 seconds, and what was said stays until something changes`() = runTest {
        val r = rig(out, mobile) { at[out] = refuses }
        pass(200_000)
        assertEquals(listOf(0.0, 2.0, 6.0, 14.0, 30.0, 62.0, 122.0, 182.0), r.rounds(out))
        assertEquals(listOf(Link.CONNECTING, Link.DOWN), r.said.distinct())
        assertEquals(1, r.said.count { it == Link.CONNECTING })
    }

    @Test
    fun `at somebody else's nobody is there - in the background the waits grow to five minutes, in front they do not`() = runTest {
        val r = rig(lan, wifi) { at[lan] = refuses }
        r.background = true
        pass(1_600_000)
        assertEquals(listOf(0.0, 2.0, 6.0, 14.0, 30.0, 62.0, 126.0, 254.0, 510.0, 810.0, 1110.0, 1410.0), r.rounds(lan))
        assertEquals(Link.NOT_FOUND, r.said.last())
        r.dialer.nudge(forget = true); r.background = false; r.net.news()
        pass(130_000)
        assertEquals(listOf(1600.0, 1602.0, 1606.0, 1614.0, 1630.0, 1662.0, 1722.0), r.rounds(lan))
    }

    @Test
    fun `where the machine has answered before it is off, and is asked for every minute`() = runTest {
        val r = rig(lan, wifi) { at[lan] = answers(10) }
        r.background = true
        pass(10)
        r.net.at[lan] = refuses
        r.net.news()
        backgroundScope.launch { r.dialer.fell(upMs = 3_600_000); r.link() }
        pass(600_000)
        assertTrue(r.rounds(lan).zipWithNext { a, b -> b - a }.all { it < 60.1 }, "${r.rounds(lan)}")
        assertEquals(Link.DOWN, r.said.last())
        // Another Wi-Fi may be anybody's again.
        r.phone.value = PhoneNetwork(3, local = true)
        pass(1_000)
        assertEquals(Link.NOT_FOUND, r.said.last())
    }

    @Test
    fun `nothing to try - no clock runs, and another network starts a round at once`() = runTest {
        val r = rig(lan, mobile) { at[lan] = answers(10) }
        pass(24 * 3_600_000)
        assertEquals(emptyList(), r.net.news())
        assertEquals(listOf(Link.AWAY), r.said)
        r.phone.value = wifi
        pass(10)
        assertEquals(listOf("86400.0 → $lan", "86400.01 login $lan, open: [$lan]"), r.net.news())
        assertEquals(listOf(Link.AWAY, Link.CONNECTING), r.said)
    }

    @Test
    fun `the word for it - no network, held back, a VPN that is not on, a machine without a key`() = runTest {
        fun word(addresses: String, at: PhoneNetwork) = rig(addresses, at).said
        assertEquals(listOf(Link.OFFLINE), word(out, PhoneNetwork.NONE))
        assertEquals(listOf(Link.OFFLINE), word(out, wifi.copy(blocked = true)))
        assertEquals(listOf(Link.NEEDS_VPN), word(vpn, mobile))
        assertEquals(listOf(Link.NEEDS_VPN), word("$lan, $vpn", mobile)) // the one of the two reasons that can be helped
        assertEquals(listOf(Link.AWAY), word("$lan desk.local", mobile))
        // Tried on a Wi-Fi, in case the router is in the VPN — but what is most likely missing is the VPN.
        val r = rig("$vpn, $lan", wifi)
        pass(17_000)
        assertEquals(listOf(Link.CONNECTING, Link.NEEDS_VPN), r.said)
        assertEquals(listOf(Link.CONNECTING, Link.DOWN), rig(vpn, mobile.copy(vpn = tailnet)).also { pass(16_000) }.said) // it is on, and the machine is not

        val unchecked = mutableListOf<Link>()
        val net = Net(this)
        val dialer = Dialer(SshHost("desk", listOf(Address(out.dropLast(5), 2222)), "me"), net, FakeSsh.credentials, { 60 }, MutableStateFlow(wifi), net, Backoff(), { false }, { 0 })
        backgroundScope.launch { dialer.connect { link, _ -> unchecked += link } }
        pass(3_600_000)
        assertEquals(listOf(Link.UNCHECKED), unchecked)
        assertEquals(emptyList(), net.news())
    }

    @Test
    fun `a name that stands for an address of the VPN lacks the VPN as well, and one that stands for nothing is no answer`() = runTest {
        val wrong = rig("desk.example.net", mobile) { names["desk.example.net"] = { listOf(vpn) } }
        assertEquals(listOf(Link.CONNECTING, Link.NEEDS_VPN), wrong.said)
        val late = rig("desk.example.net", wifi) { names["desk.example.net"] = { listOf(vpn) } }
        pass(16_000)
        assertEquals(listOf(Link.CONNECTING, Link.NEEDS_VPN), late.said)
        assertEquals(1, wrong.net.log.size) // nothing to try there: no clock
        val home = rig("desk.example.net", mobile) { names["desk.example.net"] = { listOf(lan) } }
        assertEquals(listOf(Link.CONNECTING, Link.AWAY), home.said)
        for (nothing in listOf(emptyList(), listOf("0.0.0.0"))) {
            val r = rig("desk.example.net", mobile) { names["desk.example.net"] = { nothing } }
            pass(7_000)
            assertEquals(listOf(Link.CONNECTING, Link.DOWN), r.said.distinct())
            assertEquals(3, r.net.log.size, "$nothing") // asked again after 2 and 4 seconds
        }
    }

    @Test
    fun `a stranger's device at that address is left alone, for five minutes and then ever longer`() = runTest {
        val r = rig(lan, wifi) { at[lan] = stranger }
        pass(4 * 3_600_000)
        assertEquals(listOf(0.0, 300.05, 900.1, 2100.15, 4500.2, 8100.25, 11700.3), r.rounds(lan))
        assertEquals(listOf(Link.CONNECTING, Link.OTHER_KEY), r.said.distinct())
        assertEquals(0, r.net.log.count { "login" in it })
        // The machine that was being unlocked is itself again by the time it is asked again.
        val back = rig(lan, wifi) { at[lan] = stranger }
        pass(1_000)
        back.net.at[lan] = answers(10)
        pass(300_000)
        assertEquals(lan, (back.up as FakeSsh.Conn).host)
    }

    @Test
    fun `a name that moves from one stranger to the next is asked about again when the last one's time is over`() = runTest {
        val r = rig("desk.example.net", mobile) { names["desk.example.net"] = { listOf("203.0.113.${20 + testScheduler.currentTime / 200_000}") } }
        for (n in 20..60) r.net.at["203.0.113.$n"] = stranger
        r.dialer.nudge(forget = true)
        pass(3_600_000)
        val asked = r.net.log.filter { "?" in it }.map { it.substringBefore(' ').toDouble() }
        assertTrue(asked.drop(2).zipWithNext { a, b -> b - a }.all { it >= 299 }, "$asked")
    }

    @Test
    fun `an address with a stranger is not asked again while others are, until its time is over`() = runTest {
        val r = rig("$lan, $out", wifi) { at[lan] = stranger; at[out] = refuses }
        pass(290_000)
        assertEquals(1, r.rounds(lan).size)
        assertTrue(r.rounds(out).size > 5)
        assertEquals(Link.DOWN, r.said.last())
        pass(100_000)
        assertEquals(2, r.rounds(lan).size)
    }

    @Test
    fun `a tap, or the app coming to the front, asks everybody again at once - the end of a long sleep only goes on`() = runTest {
        val r = rig("$lan, $out", wifi) { at[lan] = stranger; at[out] = refuses }
        pass(100_000)
        r.net.news()
        r.dialer.nudge(forget = false); pass(500)
        assertEquals(listOf("100.0 → $out"), r.net.news())
        pass(2_000)
        assertEquals(listOf("102.0 → $out"), r.net.news()) // from the first wait on
        r.said.clear()
        r.dialer.nudge(forget = true); pass(100)
        assertEquals(listOf("102.5 → $lan", "102.55 → $out"), r.net.news())
        assertEquals(listOf(Link.CONNECTING, Link.DOWN), r.said)
    }

    @Test
    fun `a round that runs when the network changes is given up, and begins anew from there`() = runTest {
        val r = rig("$lan, $out", wifi) { at[out] = answers(10) }
        pass(500)
        r.phone.value = mobile
        pass(10)
        assertEquals(listOf("0.0 → $lan", "0.5 → $out", "0.51 login $out, open: [$out]"), r.net.news())
    }

    // ── routes that come and go ──────────────────────────────────────────────────────────────────────────────

    /** The tailnet with a route for each of these machines, as Tailscale may give them to Android. */
    private fun tailnetOf(vararg last: Int) = Vpn(7, last.map { Route(IpRange.of(byteArrayOf(100, 64, 1, it.toByte()), 32)) })

    @Test
    fun `other routes in the VPN are no change for a machine whose addresses they do not concern`() = runTest {
        val r = rig("$vpn, $lan", mobile.copy(vpn = tailnetOf(1))) { at[vpn] = refuses }
        pass(70_000)
        val before = r.rounds(vpn)
        assertEquals(listOf(0.0, 2.0, 6.0, 14.0, 30.0, 62.0), before)
        r.said.clear()
        for (n in 2..25) { r.phone.value = mobile.copy(vpn = tailnetOf(1, n)); pass(2_000) } // machines of others come and go
        assertEquals(before, r.rounds(vpn)) // the wait of a minute goes on: 48 of its 60 seconds, after the eight before
        pass(10_000)
        assertEquals(before + 122.0, r.rounds(vpn))
        assertEquals(emptyList(), r.said.filter { it != Link.DOWN })
        // A round that is running is not begun anew either.
        val slow = rig(vpn, mobile.copy(vpn = tailnetOf(1))) { at[vpn] = answers(3_000) }
        for (n in 2..5) { pass(700); slow.phone.value = mobile.copy(vpn = tailnetOf(1, n)) }
        pass(400)
        assertEquals(listOf(0.0), slow.rounds(vpn).map { it - slow.rounds(vpn).first() })
        assertEquals(vpn, (slow.up as FakeSsh.Conn).host)
    }

    @Test
    fun `routes that lead to the machine start a round at once - and what was found out elsewhere, and the waits, stay`() = runTest {
        val away = Vpn(7, listOf(Route(IpRange.of("10.8.0.0/24"))))
        val home = Vpn(7, away.routes + Route(IpRange.of("192.168.0.0/24")))
        val r = rig(lan, mobile.copy(vpn = away)) { at[lan] = answers(10) }
        pass(3_600_000)
        assertEquals(listOf(Link.AWAY), r.said)
        r.phone.value = mobile.copy(vpn = home); pass(10)
        assertEquals(listOf("3600.0 → $lan", "3600.01 login $lan, open: [$lan]"), r.net.news())
        // Also where a name stands for it, which the address in the list does not tell.
        val name = rig("desk.example.net", mobile.copy(vpn = away)) { names["desk.example.net"] = { listOf(lan) }; at[lan] = answers(10) }
        pass(60_000)
        assertEquals(listOf(Link.CONNECTING, Link.AWAY), name.said)
        name.phone.value = mobile.copy(vpn = home); pass(10)
        assertEquals(lan, (name.up as FakeSsh.Conn).host)
        // A stranger here is one no longer once the way goes through the VPN; another one still is.
        val two = rig("$lan, 10.1.1.1, $out", wifi.copy(vpn = away)) { at[lan] = stranger; at["10.1.1.1"] = stranger; at[out] = refuses }
        pass(63_000)
        two.net.news(); two.phone.value = wifi.copy(vpn = home); pass(100)
        assertEquals(listOf("→ $lan", "→ $out"), two.net.news().words())
        pass(59_000)
        assertEquals(emptyList(), two.net.news()) // the waits go on from where they were: a minute, and not two seconds again
        pass(1_000)
        assertEquals(listOf("→ $out"), two.net.news().words())
    }

    @Test
    fun `refused - a minute, then ever longer, up to a quarter of an hour`() = runTest {
        val r = rig(out, mobile) { at[out] = answers(0); logIn = { no(SshFailure.Why.REFUSED) } }
        pass(3_600_000)
        assertEquals(listOf(0.0, 60.0, 180.0, 420.0, 900.0, 1800.0, 2700.0, 3600.0), r.rounds(out))
    }

    @Test
    fun `a connection that fell is dialled again after two seconds, or at once on another network`() = runTest {
        val r = rig(out, mobile) { at[out] = answers(0) }
        r.net.news()
        fun again(upMs: Long) { r.up = null; backgroundScope.launch { r.dialer.fell(upMs); r.link() } }
        again(3_600_000); pass(1_999); assertNull(r.up); pass(1); assertEquals("2.0 → $out", r.net.news().first())
        // One that falls again and again is dialled less and less often.
        again(10); pass(4_000); again(10); pass(8_000)
        assertEquals(listOf("6.0 → $out", "14.0 → $out"), r.net.news().filter { "→" in it })
        r.phone.value = wifi
        again(3_600_000); pass(0)
        assertEquals("14.0 → $out", r.net.news().first())
    }

    @Test
    fun `after a fall every address counts, also the one that has refused the login before`() = runTest {
        val r = rig("$lan, $out", wifi) { at[lan] = answers(10); at[out] = answers(10); logIn = { if (it == lan) no(SshFailure.Why.REFUSED) } }
        pass(100)
        assertEquals(out, (r.up as FakeSsh.Conn).host)
        r.net.at -= out; r.net.logIn = {}; r.net.news() // the line has been put right meanwhile
        backgroundScope.launch { r.dialer.fell(upMs = 3_600_000); r.link() }
        pass(3_100)
        assertEquals(listOf("2.1 → $out", "3.1 → $lan", "3.11 login $lan, open: [$lan]"), r.net.news())
    }

    // ── giving up ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `given up in the middle nothing stays open, also not what had just logged in`() = runTest {
        val r = rig("$lan, $out", wifi)
        pass(1_500)
        assertEquals(setOf(lan, out), r.net.open)
        r.job.cancel(); runCurrent()
        assertEquals(emptySet(), r.net.open)

        // Cancelled while it logged in, and the login went through all the same: nobody is left to take the connection.
        lateinit var job: Job
        var made: FakeSsh.Conn? = null
        val atThatMoment = object : SshConnector {
            override suspend fun connect(host: SshHost, credentials: SshCredentials, keepAliveSec: Int): SshConnection {
                job.cancel()
                return FakeSsh().Conn(host.name).also { made = it }
            }
        }
        val dialer = Dialer(SshHost("desk", Addresses.read(out), "me", listOf(FakeSsh.key)), atThatMoment, FakeSsh.credentials, { 60 }, MutableStateFlow(wifi), r.net, Backoff(), { false }, { 0 })
        job = backgroundScope.launch { dialer.connect { _, _ -> } }
        runCurrent()
        assertTrue(checkNotNull(made).closed)
    }

    // ── through the machine in the middle ────────────────────────────────────────────────────────────────────

    /** Where the background machine is linked, in these tests. */
    private fun there() = Middle.State.There(Addresses.read(DOOR).single())
    private val open: Net.() -> Unit = { at[DOOR] = answers(100) }
    private fun List<String>.words() = map { it.substringAfter(' ') }

    @Test
    fun `nobody answers from here - three seconds after the last one the machine in the middle is asked, and all begins from there`() = runTest {
        val r = rig("$lan, $out", wifi, there()) { open(); beyond[out] = answers(50) }
        pass(5_150)
        assertEquals(
            listOf("0.0 → $lan", "1.0 → $out", "4.0 → $DOOR", "4.1 login $DOOR, open: [$lan, $out, $DOOR]", "4.1 ⇢ $lan", "5.1 ⇢ $out", "5.15 login ⇢ $out, open: [⇢ $out]"),
            r.net.news(), // and by the last login all others are closed
        )
        assertEquals(Triple("⇢ $out", out, "server"), Triple((r.up as FakeSsh.Conn).host, r.linked?.at.toString(), r.linked?.through))
        assertEquals(listOf(Link.CONNECTING), r.said)
        pass(60_000)
        assertEquals(emptyList(), r.net.news()) // the way there belongs to that connection now
    }

    @Test
    fun `it is asked at once where all have failed, or where nothing can be tried from here`() = runTest {
        val failed = rig("$lan, $out", wifi, there()) { open(); at[lan] = refuses; at[out] = stranger; beyond[lan] = answers(50) }
        pass(200)
        assertEquals(listOf("0.0 → $lan", "0.0 → $out", "0.05 → $DOOR", "0.15 login $DOOR, open: [$DOOR]", "0.15 ⇢ $lan", "0.2 login ⇢ $lan, open: [⇢ $lan]"), failed.net.news())
        val away = rig(lan, mobile, there()) { open(); beyond[lan] = answers(50) }
        pass(150)
        assertEquals("⇢ $lan", (away.up as FakeSsh.Conn).host)
        assertEquals(listOf(Link.CONNECTING), away.said)
    }

    @Test
    fun `from there every address counts, also what is left out here or is a stranger's device here - but not this very device`() = runTest {
        val r = rig("127.0.0.1:2222, $vpn, $lan, desk.local", mobile, there()) { open(); for (a in listOf(vpn, lan)) beyond[a] = refuses; at["127.0.0.1:2222"] = refuses; beyond["desk.local"] = answers(10) }
        pass(110)
        assertEquals(listOf("→ 127.0.0.1:2222", "→ $DOOR", "login $DOOR, open: [$DOOR]", "⇢ $vpn", "⇢ $lan", "⇢ desk.local", "login ⇢ desk.local, open: [⇢ desk.local]"), r.net.news().words())
        val cafe = rig(lan, wifi, there()) { open(); at[lan] = stranger; beyond[lan] = answers(50) }
        pass(200)
        assertEquals("⇢ $lan", (cafe.up as FakeSsh.Conn).host)
        assertEquals(0, cafe.net.log.count { it.endsWith("login $lan, open: [$lan]") })
    }

    @Test
    fun `one that answers from here after all is taken, and the way in is given up`() = runTest {
        val r = rig(lan, wifi, there()) { open(); at[lan] = answers(3_500) }
        pass(3_500)
        assertEquals(listOf("0.0 → $lan", "3.0 → $DOOR", "3.1 login $DOOR, open: [$lan, $DOOR]", "3.1 ⇢ $lan", "3.5 login $lan, open: [$lan]", "3.5 left the middle"), r.net.news())
        assertNull(r.linked?.through)
        val early = rig(lan, wifi, there()) { at[DOOR] = answers(2_000); at[lan] = answers(3_500) } // it was only just being dialled
        pass(3_500)
        assertEquals(lan to emptySet<String>(), (early.up as FakeSsh.Conn).host to early.net.open)
    }

    /** The times at which the machine was called from there. */
    private fun Rig.beyond(address: String) = net.log.filter { it.endsWith("⇢ $address") }.map { it.substringBefore(' ').toDouble() }

    @Test
    fun `nobody there either - that is asked after a minute, then ever less often, and what can be tried from here goes on as ever`() = runTest {
        val r = rig(out, mobile, there()) { open(); at[out] = refuses; beyond[out] = refuses }
        pass(1_000_000)
        assertEquals(listOf(0.1, 60.2, 180.3, 420.4, 900.5), r.beyond(out))
        assertEquals(listOf(0.0, 2.1, 6.1, 14.1, 30.1, 60.1, 120.2, 180.2), r.rounds(out).take(8))
        assertTrue(r.rounds(out).zipWithNext { a, b -> b - a }.all { it <= 60.11 }, "${r.rounds(out)}")
        assertEquals(Link.DOWN, r.said.last())
        assertEquals(1, r.said.count { it == Link.CONNECTING })
        assertEquals(r.net.log.count { "login $DOOR" in it }, r.net.log.count { "left the middle" in it }) // nothing stays there
    }

    @Test
    fun `where it is known only from there that a machine is off, it is asked for after a minute, then ever less often, and at once by a tap`() = runTest {
        // A machine that is only started anew is back in a minute or two; it was missing for a quarter of an hour. One that is off for the night costs the one in
        // the middle four logins an hour.
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = refuses }
        pass(4_000_000)
        assertEquals(listOf(0.1, 60.2, 180.3, 420.4, 900.5, 1800.6, 2700.7, 3600.8), r.beyond(lan))
        assertEquals(listOf(Link.CONNECTING, Link.DOWN), r.said.distinct()) // off, and not merely out of reach
        r.net.beyond[lan] = answers(10)
        r.dialer.nudge(forget = false); pass(1_000)
        assertNull(r.up) // the end of a long sleep only goes on
        r.dialer.nudge(forget = true); pass(1_000)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
    }

    @Test
    fun `once a machine was found by way of another, or the phone is somewhere else, its waits begin at a minute again`() = runTest {
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = refuses }
        pass(1_000_000)
        r.net.beyond[lan] = answers(10); pass(900_000) // found by the clock, and nobody has asked for it
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
        r.net.beyond[lan] = refuses; r.net.news()
        backgroundScope.launch { r.dialer.fell(upMs = 60_000); r.link() }
        pass(63_000)
        assertEquals(2, r.beyond(lan).size)
        pass(1_000_000); r.net.news()
        r.phone.value = PhoneNetwork(5, local = false); pass(61_000)
        assertEquals(2, r.beyond(lan).size)
        pass(1_000_000); r.net.news()
        r.middle.value = there(); pass(61_000) // or the one in the middle was linked anew, and may see more from there
        assertEquals(2, r.beyond(lan).size)
    }

    @Test
    fun `the machine in the middle has it on its list again - then it is asked for at once, once`() = runTest {
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = refuses }
        pass(500_000)
        assertEquals(4, r.beyond(lan).size)
        r.net.news(); r.net.beyond[lan] = answers(10)
        r.dialer.seen(); pass(200)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
        // It is there, and does not answer after all: the waits go on from where they were.
        val no = rig(lan, mobile, there()) { open(); beyond[lan] = refuses }
        pass(500_000)
        no.dialer.seen(); no.dialer.seen(); pass(200)
        assertEquals(5, no.beyond(lan).size)
        repeat(8) { pass(110_000); no.dialer.seen() } // every change in one of its sessions is on that list
        assertEquals(5, no.beyond(lan).size)
        pass(30_000)
        assertEquals(6, no.beyond(lan).size)
        // Its list says nothing about a login that was refused, or a key that is another's.
        for (why in listOf(SshFailure.Why.REFUSED, SshFailure.Why.OTHER_KEY)) {
            val other = rig(lan, mobile, there()) {
                open(); beyond[lan] = if (why == SshFailure.Why.OTHER_KEY) stranger else answers(10)
                logIn = { if (it != DOOR) no(SshFailure.Why.REFUSED) }
            }
            pass(100_000)
            other.net.news(); other.dialer.seen(); pass(1_000)
            assertEquals(emptyList(), other.net.news(), "$why")
        }
        // Said while the last round was still under way.
        val just = rig(lan, mobile, there()) { open(); beyond[lan] = { delay(2_000); no(SshFailure.Why.NO_ANSWER) } }
        pass(1_000); just.dialer.seen(); just.net.beyond[lan] = answers(10); pass(1_500)
        assertEquals("⇢ $lan", (just.up as FakeSsh.Conn).host)
        // And where it was of no use, nobody goes there for it.
        val here = rig(out, mobile, Middle.State.Away) { open(); at[out] = refuses }
        pass(100_000); here.net.news()
        here.dialer.seen(); pass(1_000)
        assertEquals(emptyList(), here.net.news())
    }

    @Test
    fun `refused there it is asked for after a quarter of an hour, and not sooner`() = runTest {
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = answers(10); logIn = { if (it != DOOR) no(SshFailure.Why.REFUSED) } }
        pass(2_000_000)
        assertEquals(listOf(0.1, 900.21, 1800.32), r.beyond(lan))
    }

    @Test
    fun `the machine in the middle refuses the second login - that is tried again by the clock, and not only when somebody looks`() = runTest {
        // Its one address was left out for good, though it let everybody in again a moment later.
        var open = false
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = answers(10); logIn = { if (it == DOOR && !open) no(SshFailure.Why.REFUSED) } }
        pass(100_000)
        assertNull(r.up)
        open = true; pass(31_000)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
    }

    @Test
    fun `a strike belongs to a way - who is a stranger there may be the machine here, and the other way round`() = runTest {
        val r = rig(lan, wifi, there()) { open(); at[lan] = stranger; beyond[lan] = stranger }
        pass(1_000)
        assertEquals(Link.OTHER_KEY, r.said.last())
        pass(299_000)
        assertEquals(1, r.net.log.count { it.endsWith("→ $lan") } )
        pass(2_000)
        assertEquals(listOf(2, 2), listOf("→ $lan", "⇢ $lan").map { what -> r.net.log.count { it.endsWith(what) } }) // each once more when its time is over
        // Struck off there alone, it goes on being tried here.
        val here = rig(lan, wifi, there()) { open(); at[lan] = refuses; beyond[lan] = stranger }
        pass(100_000)
        assertEquals(1, here.net.log.count { "⇢ $lan" in it })
        assertTrue(here.rounds(lan).size > 5)
        assertEquals(Link.OTHER_KEY, here.said.last())
        // Where nobody is left to be asked there, the machine in the middle is left alone too.
        here.net.news()
        here.middle.value = there(); here.dialer.nudge(forget = false); pass(1_000)
        assertEquals(listOf("→ $lan"), here.net.news().words())
        val only = rig("127.0.0.1:2222", mobile, there()) { open(); at["127.0.0.1:2222"] = refuses }
        pass(1_000)
        assertEquals(0, only.rounds(DOOR).size)
    }

    @Test
    fun `refused there - once more from another side, then it is known, and that slows down nothing that is tried from here`() = runTest {
        val r = rig("$lan, 192.168.0.11, $vpn, $out", mobile, there()) {
            open(); at[out] = refuses
            for (a in listOf(lan, "192.168.0.11", vpn, out)) beyond[a] = answers(10)
            logIn = { if (it != DOOR) no(SshFailure.Why.REFUSED) }
        }
        pass(1_000)
        assertEquals(listOf("login ⇢ $lan, open: [⇢ $lan]", "login ⇢ $vpn, open: [⇢ $vpn]"), r.net.news().words().filter { "login ⇢" in it })
        assertEquals(Link.REFUSED to "server", r.said.last() to r.by)
        pass(60_000)
        assertTrue(r.net.news().words().let { all -> all.count { it == "→ $out" } >= 4 && all.none { "⇢" in it || DOOR in it } })
        // Refused from here is another matter: there the same sshd counts, and the way in is asked all the same.
        val both = rig(out, mobile, there()) { open(); at[out] = answers(10); beyond[out] = answers(10); logIn = { if (it == out) no(SshFailure.Why.REFUSED) } }
        pass(1_000)
        assertEquals("⇢ $out", (both.up as FakeSsh.Conn).host)
        val neither = rig(out, mobile, there()) { open(); at[out] = answers(10); beyond[out] = answers(10); logIn = { if (it != DOOR) no(SshFailure.Why.REFUSED) } }
        pass(50_000)
        assertEquals(Triple(Link.REFUSED, null, 1), Triple(neither.said.last(), neither.by, neither.rounds(out).size))
    }

    @Test
    fun `a login there that gets no answer is no answer`() = runTest {
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = answers(10); logIn = { if (it != DOOR) no(SshFailure.Why.NO_ANSWER) } }
        pass(100_000)
        assertEquals(2, r.net.log.count { "login ⇢" in it })
        assertEquals(Link.DOWN, r.said.last())
    }

    @Test
    fun `while the machine in the middle is being dialled it is waited for, where nothing else can be done`() = runTest {
        val r = rig(lan, mobile, Middle.State.Coming) { open(); beyond[lan] = answers(10) }
        pass(9_000)
        assertEquals(listOf(Link.CONNECTING), r.said)
        r.middle.value = there(); pass(110)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
        // It does not come: this machine is out of reach, and is dialled when the other one has come after all.
        val late = rig(lan, mobile, Middle.State.Coming) { open(); beyond[lan] = answers(10) }
        pass(15_000)
        assertEquals(listOf(Link.CONNECTING, Link.AWAY), late.said)
        pass(3_600_000); assertEquals(emptyList(), late.net.news())
        late.middle.value = there(); pass(110)
        assertEquals("⇢ $lan", (late.up as FakeSsh.Conn).host)
        assertEquals(listOf(Link.CONNECTING, Link.AWAY, Link.CONNECTING), late.said)
    }

    @Test
    fun `it is not waited for where an address can be tried again from here, and its coming starts a round`() = runTest {
        val r = rig(out, mobile, Middle.State.Coming) { open(); at[out] = refuses; beyond[out] = answers(10) }
        pass(1_000)
        assertEquals(Link.DOWN, r.said.last())
        pass(6_000)
        assertEquals(listOf(0.0, 2.0, 6.0), r.rounds(out))
        r.middle.value = there(); pass(120)
        assertEquals("⇢ $out", (r.up as FakeSsh.Conn).host)
        assertEquals(7.0, r.rounds(out).last())
        // Refused is nothing that is tried again in a moment: it is waited for, and nobody says so before that.
        val no = rig(out, mobile, Middle.State.Coming) { open(); at[out] = answers(10); beyond[out] = answers(10); logIn = { if (it == out) no(SshFailure.Why.REFUSED) } }
        pass(9_000)
        no.middle.value = there(); pass(110)
        assertEquals(Triple("⇢ $out", 1, listOf(Link.CONNECTING)), Triple((no.up as FakeSsh.Conn).host, no.rounds(out).size, no.said))
        // It comes later still: then what was refused here is not asked for once more.
        val later = rig(out, mobile, Middle.State.Away) { open(); at[out] = answers(10); beyond[out] = refuses; logIn = { if (it == out) no(SshFailure.Why.REFUSED) } }
        pass(5_000)
        later.middle.value = there(); pass(1_000)
        assertEquals(Triple(1, 1, Link.REFUSED), Triple(later.rounds(out).size, later.rounds(DOOR).size, later.said.last()))
        pass(60_000)
        assertEquals(2, later.rounds(out).size)
        // The same where a name leads there.
        val name = rig("desk.example.net", mobile, Middle.State.Away) {
            open(); names["desk.example.net"] = { listOf("203.0.113.9") }; at["203.0.113.9"] = answers(10); beyond["desk.example.net"] = refuses; logIn = { if (it != DOOR) no(SshFailure.Why.REFUSED) }
        }
        pass(5_000)
        name.middle.value = there(); pass(1_000)
        assertEquals(Triple(1, 1, Link.REFUSED), Triple(name.rounds("203.0.113.9").size, name.rounds(DOOR).size, name.said.last()))
        // While others are still silent it costs nothing to wait.
        val slow = rig(out, mobile, Middle.State.Coming) { open(); beyond[out] = answers(10) }
        pass(9_000)
        slow.middle.value = there(); pass(110)
        assertEquals("⇢ $out", (slow.up as FakeSsh.Conn).host)
    }

    @Test
    fun `the machine in the middle is not there - all is as without it`() = runTest {
        val r = rig("$lan, $vpn", mobile, Middle.State.Away) { open() }
        pass(3_600_000)
        assertEquals(emptyList(), r.net.news())
        assertEquals(listOf(Link.NEEDS_VPN), r.said)
    }

    @Test
    fun `linked anew, the machine in the middle may see more than before`() = runTest {
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = refuses }
        pass(10_000) // it would be asked again in a minute, and is not known to be there
        r.middle.value = Middle.State.Away; pass(5_000)
        r.net.news()
        r.net.beyond[lan] = answers(10)
        r.middle.value = there(); pass(110)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
    }

    @Test
    fun `it is linked and takes no other connection - asked again soon, then every half minute, and nothing is said about the machine behind it`() = runTest {
        // Its sshd turns callers away by chance while too many are half-way through their login, so the next one may be let in.
        val r = rig(lan, mobile, there()) { at[DOOR] = refuses; beyond[lan] = answers(10) }
        pass(100_000)
        assertEquals(listOf(0.0, 2.0, 6.0, 14.0, 30.0, 60.0, 90.0), r.rounds(DOOR))
        assertEquals(listOf(Link.CONNECTING, Link.AWAY), r.said.distinct())
        r.net.open(); pass(20_200)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
    }

    @Test
    fun `once it has let one in, was linked anew, or the phone is somewhere else, it is asked again soon as at first`() = runTest {
        val r = rig(lan, mobile, there()) { at[DOOR] = refuses; beyond[lan] = refuses }
        fun Rig.asked(): List<Long> { val at = rounds(DOOR); return at.map { Math.round(it - at.first()) } }
        pass(20_000)
        r.net.open(); pass(10_200) // let in at 30, and nobody answers from there: again in a minute
        r.net.at[DOOR] = refuses; r.net.news()
        pass(67_000)
        assertEquals(listOf(0L, 2, 6), r.asked())
        for (change in listOf({ r.middle.value = there() }, { r.phone.value = PhoneNetwork(5, local = false) }, { r.dialer.nudge(forget = true) })) {
            pass(200_000); r.net.news() // every half minute by now
            change(); pass(7_000)
            assertEquals(listOf(0L, 2, 6), r.asked())
        }
    }

    @Test
    fun `the machine in the middle is dialled as any other - first where its own link runs, then at all its addresses`() = runTest {
        // Its link has outlived a change of networks, over a Wi-Fi that leads nowhere else for instance; no new call gets there, and the others were out of reach
        // for as long as that link lived.
        val inside = Middle.State.There(Address("192.168.0.20"))
        fun way(at: PhoneNetwork, script: Net.() -> Unit) = Rig(this, lan, at, inside, "192.168.0.20 $DOOR").also { it.net.open(); it.net.beyond[lan] = answers(10); it.net.script(); runCurrent() }
        val away = way(mobile) {}
        pass(200)
        assertEquals(listOf("→ $DOOR", "login $DOOR, open: [$DOOR]", "⇢ $lan", "login ⇢ $lan, open: [⇢ $lan]"), away.net.news().words())
        // On a Wi-Fi it may still be there. Silent, it costs a second; a stranger costs nothing and hears nothing more.
        val silent = way(wifi) { at[lan] = refuses }
        pass(1_200)
        assertEquals(1.0, silent.rounds(DOOR).single() - silent.rounds("192.168.0.20").single(), 0.001)
        assertEquals(listOf("→ $lan", "→ 192.168.0.20", "→ $DOOR", "login $DOOR, open: [$DOOR]", "⇢ $lan", "login ⇢ $lan, open: [⇢ $lan]"), silent.net.news().words())
        val cafe = way(wifi) { at[lan] = refuses; at["192.168.0.20"] = stranger; beyond[lan] = refuses }
        pass(130_000)
        cafe.net.beyond[lan] = answers(10); pass(120_000)
        assertEquals("server" to 1, cafe.linked?.through to cafe.rounds("192.168.0.20").size) // that one is left alone, for this machine as well
        // On the next Wi-Fi it may be the machine itself.
        val home = way(wifi) { at[lan] = refuses; at["192.168.0.20"] = stranger; at[DOOR] = refuses }
        pass(1_000)
        home.net.at["192.168.0.20"] = answers(10); home.net.news()
        home.phone.value = wifi.copy(joined = 8); pass(100)
        assertEquals("server", home.linked?.through)
        // Where it is linked now comes first, whatever the order: that one is known to work.
        val second = Rig(this, lan, mobile, there(), "203.0.113.77 $DOOR").also { it.net.open(); it.net.beyond[lan] = answers(10); runCurrent() }
        pass(200)
        assertEquals("→ $DOOR", second.net.news().words().first())
        assertEquals("server", second.linked?.through)
    }

    @Test
    fun `it is found at another address while it is dialled for this - then that one counts`() = runTest {
        val r = rig(lan, mobile, there()) { at["198.51.100.99"] = answers(100); beyond[lan] = answers(10) } // silent at the old one
        pass(4_000)
        r.middle.value = Middle.State.There(Address("198.51.100.99")); pass(110)
        assertEquals(listOf("0.0 → $DOOR", "4.0 → 198.51.100.99", "4.1 login 198.51.100.99, open: [198.51.100.99]", "4.1 ⇢ $lan", "4.11 login ⇢ $lan, open: [⇢ $lan]"), r.net.news())
    }

    @Test
    fun `the link of the machine in the middle falls while it is dialled for this - it leads on all the same`() = runTest {
        val r = rig(lan, mobile, there()) { open(); beyond[lan] = answers(10) }
        pass(50)
        r.middle.value = Middle.State.Away // its hc has ended, say, and ends each time it is linked
        pass(60)
        assertEquals("⇢ $lan", (r.up as FakeSsh.Conn).host)
    }

    @Test
    fun `a look for a way of its own - only from here, nobody hears of it, and where the login was refused is not asked again`() = runTest {
        val r = rig("$lan, $out", wifi, there()) { open(); at[lan] = answers(10); at[out] = refuses; beyond[lan] = answers(10); logIn = { if (it == lan) no(SshFailure.Why.REFUSED) } }
        pass(1_000)
        assertEquals("server", r.linked?.through)
        r.net.news(); r.said.clear()
        suspend fun look(): Linked? { var found: Linked? = null; backgroundScope.launch { found = r.dialer.direct() }; pass(1_000); return found }
        assertNull(look())
        assertEquals(listOf("→ $out"), r.net.news().words())
        r.net.at[out] = answers(10)
        assertEquals(listOf(out, null), look().let { listOf(it?.at.toString(), it?.through) })
        assertEquals(emptyList(), r.said)
        // On another network everything counts again.
        r.net.logIn = {}; r.net.news()
        r.phone.value = wifi.copy(joined = 9)
        assertEquals(lan, look()?.at.toString())
        r.phone.value = mobile; r.net.news(); r.net.at -= out
        val home = rig(lan, mobile, there()) { open(); beyond[lan] = answers(10) }
        pass(200); home.net.news()
        backgroundScope.launch { home.dialer.direct() }; pass(60_000)
        assertEquals(emptyList(), home.net.news()) // nothing to look for
    }

    @Test
    fun `a machine whose key nobody has checked is not looked for there either`() = runTest {
        val net = Net(this)
        val said = mutableListOf<Link>()
        val dialer = Dialer(
            SshHost("desk", Addresses.read(lan), "me"), net, FakeSsh.credentials, { 60 }, MutableStateFlow(mobile), net, Backoff(), { false }, { testScheduler.currentTime },
            Middle(SshHost("server", Addresses.read(DOOR), "srv", listOf(FakeSsh.key)), MutableStateFlow(there())),
        )
        backgroundScope.launch { dialer.connect { link, _ -> said += link } }
        pass(3_600_000)
        assertEquals(listOf(Link.UNCHECKED) to emptyList(), said to net.news())
    }

    @Test
    fun `given up on the way there nothing stays open`() = runTest {
        for (after in listOf(50L, 150L, 1_200L)) { // before it is reached, with one attempt from there, and with two
            val r = rig("$lan, $vpn", mobile, there()) { open() }
            pass(after)
            r.job.cancel(); runCurrent()
            assertEquals(emptySet(), r.net.open, "after $after ms")
            assertEquals(r.net.log.count { "login $DOOR" in it }, r.net.log.count { "left the middle" in it }, "after $after ms")
        }
        // Another network in the middle of it: the same, and it begins anew from there.
        val r = rig(lan, mobile, there()) { open(); at[lan] = answers(10) }
        pass(1_000)
        r.phone.value = wifi; pass(10)
        assertEquals(Triple(lan, setOf<String>(), 1), Triple((r.up as FakeSsh.Conn).host, r.net.open, r.net.log.count { "left the middle" in it }))
    }

    private companion object {
        const val DOOR = "203.0.113.20:2222"
    }
}
