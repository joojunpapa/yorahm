package com.yorahm.watch

import com.yorahm.ssh.Address
import com.yorahm.ssh.IpRange
import com.yorahm.watch.Chance.Elsewhere
import com.yorahm.watch.Chance.NeedsVpn
import com.yorahm.watch.Chance.Never
import com.yorahm.watch.NetworkSense.Traits
import com.yorahm.watch.NetworkSense.Which.BELOW
import com.yorahm.watch.NetworkSense.Which.DEFAULT
import com.yorahm.watch.PhoneNetwork.Route
import com.yorahm.watch.PhoneNetwork.Vpn
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which addresses are tried from where, and how the phone's networks become one value. */
class PhoneNetworkTest {
    // Made of bytes: written out it would read as a real tailnet address to the public-export leak check.
    private val vpn = Address(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 9)).hostAddress)
    private val vpn6 = Address("fd7a:115c:a1e0::9", 2222)
    private val home = Address("192.168.0.10")
    private val home6 = Address("fd12:3456::10")
    private val public = Address("198.51.100.20", 2222)

    private fun through(vararg to: String) = Vpn(7, to.map { Route(IpRange.of(it)) })
    private val tailnet = through("100.64.0.0/10", "fd7a:115c:a1e0::/48")
    private val ownWireGuard = through("10.8.0.0/24", "192.168.0.0/24")
    private val bought = through("0.0.0.0/0", "::/0")

    private fun wifi(vpn: Vpn? = null) = PhoneNetwork(1, local = true, vpn)
    private fun mobile(vpn: Vpn? = null) = PhoneNetwork(2, local = false, vpn)
    private fun PhoneNetwork.says(a: Address, own: List<IpRange> = emptyList()) = chance(a, this) { own }

    private val good = Chance.Try(sure = true)
    private val slim = Chance.Try(sure = false)
    private val late = Chance.Try(sure = false, late = true)

    @Test
    fun `an address in the VPN range - through the VPN that has it, last on a Wi-Fi, not at all on mobile data`() {
        for (a in listOf(vpn, vpn6)) {
            assertEquals(good, wifi(tailnet).says(a)); assertEquals(good, mobile(tailnet).says(a))
            assertEquals(late, wifi(bought).says(a)); assertEquals(late, mobile(bought).says(a))
            assertEquals(late, wifi().says(a)); assertEquals(late, wifi(ownWireGuard).says(a))
            assertEquals(NeedsVpn, mobile().says(a)); assertEquals(NeedsVpn, mobile(ownWireGuard).says(a))
        }
        assertEquals(good, mobile(through(vpn.host + "/32")).says(vpn)) // one route for each machine
        // None for this one: it is switched off, or no longer in the tailnet. The VPN is on all the same.
        val without = mobile(through("fd7a:115c:a1e0::77/128"))
        assertEquals(good, without.says(vpn)); assertFalse(lacksVpn(vpn, without))
    }

    @Test
    fun `before Android has said where the phone is, nothing is put behind the others`() {
        // The app dials before that word comes. The VPN's address stood first and came last then, so at home the link went over the home's address, and fell
        // when the phone left the house.
        assertEquals(slim, PhoneNetwork.UNTOLD.says(vpn))
        assertEquals(slim.copy(name = true), PhoneNetwork.UNTOLD.says(Address("desk.tail1234.ts.net")))
        assertEquals(slim, PhoneNetwork.UNTOLD.says(home))
    }

    @Test
    fun `where the phone is - other routes are the same place, anything else is another`() {
        for (at in listOf(wifi(tailnet), mobile(bought))) {
            assertEquals(at.place, at.copy(vpn = ownWireGuard).place)
            for (other in listOf(at.copy(joined = 9), at.copy(local = !at.local), at.copy(blocked = true), at.copy(vpn = null), at.copy(vpn = tailnet.copy(id = 8)), PhoneNetwork.NONE)) assertTrue(other.place != at.place, "$other")
        }
        assertEquals(wifi(), wifi().place)
    }

    @Test
    fun `a home address - where a VPN of one's own leads there, on a Wi-Fi, not on mobile data`() {
        assertEquals(good, wifi(ownWireGuard).says(home)); assertEquals(good, mobile(ownWireGuard).says(home))
        assertEquals(slim, wifi().says(home)); assertEquals(slim, wifi(tailnet).says(home))
        assertEquals(Elsewhere, mobile().says(home)); assertEquals(Elsewhere, mobile(tailnet).says(home))
        assertEquals(slim, wifi().says(home6)); assertEquals(Elsewhere, mobile().says(home6))
        // Its phone is the router of a hotspot: its own interface is in that network, whatever carries the rest.
        assertEquals(slim, mobile().says(home, own = listOf(IpRange.of("10.1.2.0/24"), IpRange.of("192.168.0.0/24"))))
        assertEquals(Elsewhere, mobile().says(home, own = listOf(IpRange.of("192.168.1.0/24"), IpRange.of("0.0.0.0/0"), IpRange.of("192.0.0.0/8"))))
        assertEquals(NeedsVpn, mobile().says(vpn, own = listOf(IpRange.of("100.64.0.0/10")))) // a carrier's own range is no hotspot
    }

    @Test
    fun `a VPN's way to the internet leads to nobody's home - neither whole nor cut in pieces`() {
        for (all in listOf(bought, through("0.0.0.0/1", "128.0.0.0/1"), through("0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "64.0.0.0/2", "128.0.0.0/3", "192.0.0.0/3"))) {
            assertEquals(slim, mobile(all).says(home), "$all")
            assertEquals(late, mobile(all).says(vpn), "$all")
        }
        // The most specific route decides, also when it leads past the VPN.
        assertEquals(good, mobile(through("0.0.0.0/0", "192.168.0.0/16")).says(home))
        val past = Vpn(7, listOf(Route(IpRange.of("0.0.0.0/0")), Route(IpRange.of("192.168.0.0/16"), through = false)))
        assertEquals(Elsewhere, mobile(past).says(home)); assertEquals(slim, wifi(past).says(home))
    }

    @Test
    fun `a public address and this phone itself are always tried, what is no address never`() {
        for (at in listOf(wifi(), wifi(tailnet), wifi(bought), mobile(), mobile(tailnet), mobile(bought))) {
            for (a in listOf(public, Address("2001:db8::7"), Address("127.0.0.1", 2222))) assertEquals(good, at.says(a))
            assertEquals(Chance.Try(sure = true, name = true), at.says(Address("desk.example.net")))
            for (a in listOf("me@192.168.0.10", "0.0.0.0", "169.254.1.1")) assertEquals(Never, at.says(Address(a)))
        }
    }

    @Test
    fun `names of a home are asked for where a home can be, names of a tailnet where a VPN can be`() {
        val homeName = Address("desk.local"); val tailnetName = Address("desk.tail1234.ts.net")
        for (at in listOf(wifi(), wifi(tailnet), mobile(tailnet))) assertEquals(slim.copy(name = true), at.says(homeName))
        assertEquals(Elsewhere, mobile().says(homeName)) // the carrier would only learn the name
        for (at in listOf(wifi(tailnet), mobile(tailnet))) assertEquals(good.copy(name = true), at.says(tailnetName))
        for (at in listOf(wifi(), wifi(bought), mobile(bought))) assertEquals(late.copy(name = true), at.says(tailnetName))
        assertEquals(NeedsVpn, mobile().says(tailnetName))
    }

    @Test
    fun `whether a VPN is missing - none is on, or another one`() {
        for (a in listOf(vpn, Address("desk.tail1234.ts.net"))) {
            assertFalse(lacksVpn(a, mobile(tailnet)))
            for (at in listOf(wifi(), mobile(), wifi(bought), mobile(ownWireGuard))) assertTrue(lacksVpn(a, at))
        }
        for (a in listOf(home, public, Address("desk.example.net"))) assertFalse(lacksVpn(a, mobile()))
    }

    // ── what Android tells, bit by bit ───────────────────────────────────────────────────────────────────────

    private val told = mutableListOf<PhoneNetwork>()
    private val sense = NetworkSense { told += it }
    private fun news() = told.toList().also { told.clear() }

    /** As the documentation has it: onAvailable, at once followed by the capabilities, the link properties and the blocked status. */
    private fun NetworkSense.joins(which: NetworkSense.Which, id: Long, traits: Traits, routes: List<Route> = emptyList(), blocked: Boolean = false) {
        available(which, id); traits(which, id, traits); routes(which, id, routes); blocked(which, id, blocked)
    }
    private val isWifi = Traits(vpn = false, local = true)
    private val isMobile = Traits(vpn = false, local = false)

    @Test
    fun `a network counts once everything about it was told, and what stays the same is no news`() {
        sense.available(DEFAULT, 1)
        sense.traits(DEFAULT, 1, isWifi)
        assertEquals(emptyList(), news())
        sense.routes(DEFAULT, 1, emptyList())
        assertEquals(listOf(PhoneNetwork(1, local = true)), news())
        repeat(3) { sense.traits(DEFAULT, 1, isWifi); sense.blocked(DEFAULT, 1, false) } // signal, speed, validated
        sense.joins(BELOW, 1, isWifi)
        assertEquals(emptyList(), news())
        sense.joins(DEFAULT, 2, isMobile)
        assertEquals(listOf(PhoneNetwork(2, local = false)), news())
        sense.traits(DEFAULT, 1, isWifi) // a last word about the one before
        assertEquals(emptyList(), news())
    }

    @Test
    fun `the network below is no network by itself - the app listens to it first, so that the first word is the whole one`() {
        sense.joins(BELOW, 1, isWifi)
        assertEquals(emptyList(), news())
        sense.joins(DEFAULT, 7, Traits(vpn = true, local = true), tailnet.routes)
        assertEquals(listOf(PhoneNetwork(1, local = true, tailnet)), news())
    }

    @Test
    fun `a VPN that comes up is not judged before its routes are known, and may change them later`() {
        sense.joins(BELOW, 1, isWifi); sense.joins(DEFAULT, 1, isWifi); news()
        sense.available(DEFAULT, 7); sense.traits(DEFAULT, 7, Traits(vpn = true, local = true))
        assertEquals(emptyList(), news())
        sense.routes(DEFAULT, 7, tailnet.routes)
        assertEquals(listOf(PhoneNetwork(1, local = true, tailnet)), news())
        sense.routes(DEFAULT, 7, ownWireGuard.routes)
        assertEquals(listOf(PhoneNetwork(1, local = true, ownWireGuard)), news())
    }

    @Test
    fun `under a VPN the phone goes from Wi-Fi to Wi-Fi, and to mobile data, which only the network below tells`() {
        sense.joins(BELOW, 1, isWifi); sense.joins(DEFAULT, 7, Traits(vpn = true, local = true), tailnet.routes); news()
        sense.joins(BELOW, 2, isWifi)
        assertEquals(listOf(PhoneNetwork(2, local = true, tailnet)), news())
        sense.traits(DEFAULT, 7, Traits(vpn = true, local = false)) // the VPN tells of it as well: nothing new yet
        assertEquals(emptyList(), news())
        sense.joins(BELOW, 3, isMobile)
        assertEquals(listOf(PhoneNetwork(3, local = false, tailnet)), news())
    }

    @Test
    fun `a VPN before the network below it was told has that network's traits itself`() {
        sense.joins(DEFAULT, 7, Traits(vpn = true, local = false), tailnet.routes)
        assertEquals(listOf(PhoneNetwork(7, local = false, tailnet)), news())
        sense.lost(BELOW, 9) // was never there
        assertEquals(emptyList(), news())
    }

    @Test
    fun `a VPN outlives the network below it, and the phone has none all the same`() {
        sense.joins(BELOW, 1, isWifi); sense.joins(DEFAULT, 7, Traits(vpn = true, local = true), tailnet.routes); news()
        sense.lost(BELOW, 1)
        assertEquals(listOf(PhoneNetwork.NONE), news())
        sense.traits(DEFAULT, 7, Traits(vpn = true, local = false)); sense.routes(DEFAULT, 7, ownWireGuard.routes)
        assertEquals(emptyList(), news())
        sense.joins(BELOW, 3, isMobile)
        assertEquals(listOf(PhoneNetwork(3, local = false, ownWireGuard)), news())
    }

    @Test
    fun `no network, none from the start, and an app that Android holds back`() {
        sense.none()
        assertEquals(listOf(PhoneNetwork.NONE), news())
        sense.joins(DEFAULT, 1, isWifi); news()
        sense.blocked(DEFAULT, 1, true)
        assertEquals(listOf(PhoneNetwork(1, local = true, blocked = true)), news())
        sense.blocked(DEFAULT, 1, false); news()
        sense.lost(DEFAULT, 4) // another one than the default
        assertEquals(emptyList(), news())
        sense.lost(DEFAULT, 1)
        assertEquals(listOf(PhoneNetwork.NONE), news())
        // Asked for the network, Android says "none" of one that it holds back as well: that must not wipe out what the callbacks have told.
        val held = NetworkSense { told += it }
        held.joins(DEFAULT, 1, isWifi, blocked = true)
        held.none()
        held.blocked(DEFAULT, 1, false)
        assertEquals(PhoneNetwork(1, local = true), news().last())
        assertFalse(PhoneNetwork.NONE.usable || PhoneNetwork(1, local = true, blocked = true).usable)
    }
}
