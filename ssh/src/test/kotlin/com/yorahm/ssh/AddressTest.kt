package com.yorahm.ssh

import com.yorahm.ssh.Address.Kind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetAddress
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The examples are in addresses.json: the PC's tool has to read an address the same way. */
class AddressTest {
    private val examples = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/addresses.json")).readText()).jsonObject
    private fun part(name: String): JsonObject = examples.getValue(name).jsonObject

    @Test
    fun `addresses are read as the examples say, and shown so that they are read the same again`() {
        for ((text, want) in part("read as")) {
            val read = Addresses.read(text)
            assertEquals(want.jsonArray.map { it.jsonArray }.map { (h, p) -> Address(h.jsonPrimitive.content, p.jsonPrimitive.int) }, read, text)
            assertEquals(read, Addresses.read(Addresses.show(read)), text)
        }
    }

    @Test
    fun `one bad part refuses the whole text, and it is named`() {
        for ((text, bad) in part("refused")) {
            val e = assertFailsWith<Addresses.Unreadable>(text) { Addresses.read(text) }
            assertEquals(if (bad is JsonNull) null else bad.jsonPrimitive.content, e.part, text)
        }
        assertEquals(Addresses.Unreadable.Why.NONE, assertFailsWith<Addresses.Unreadable> { Addresses.read(" ") }.why)
        assertEquals(Addresses.Unreadable.Why.TOO_MANY, assertFailsWith<Addresses.Unreadable> { Addresses.read((1..9).joinToString(" ") { "192.0.2.$it" }) }.why)
    }

    @Test
    fun `the kind of an address - by its range, or by the ending of its name`() {
        fun kindOf(words: String) = Kind.valueOf(words.uppercase().replace(' ', '_'))
        for ((kind, names) in part("kinds of names")) {
            for (n in names.jsonArray) assertEquals(kindOf(kind), Address(n.jsonPrimitive.content).kind, "$n")
        }
        for ((kind, all) in part("kinds of IP addresses, as bytes")) {
            for (ip in all.jsonArray) {
                val text = InetAddress.getByAddress(ByteArray(ip.jsonArray.size) { i -> ip.jsonArray[i].jsonPrimitive.int.toByte() }).hostAddress
                assertEquals(kindOf(kind), Address(text).kind, text)
            }
        }
        // What 0.2.x may have saved: no address, so nothing is dialled for it.
        for (odd in listOf("", "me@192.0.2.7", "192.0.2.7/24", "192.0.2.7:22", "a b", "10.1")) assertEquals(Kind.NEVER, Address(odd).kind, odd)
    }

    @Test
    fun `the range is told for private and VPN addresses only - it says which routes of a VPN are its own`() {
        assertEquals(IpRange.of("192.168.0.0/16"), Address("192.168.7.9").range)
        assertEquals(IpRange.of("fc00::/7"), Address("fd12:3456::1").range)
        for (none in listOf("198.51.100.20", "127.0.0.1", "nas.lan", "0.0.0.0")) assertNull(Address(none).range, none)
    }

    @Test
    fun `IP addresses are read as Java reads them, and what only Java takes is refused`() {
        val random = Random(7)
        repeat(2_000) {
            val bytes = random.nextBytes(if (it % 2 == 0) 4 else 16).also { b -> if (it % 3 == 0) b.fill(0, 1, b.size - 1) }
            val java = InetAddress.getByAddress(bytes)
            assertContentEquals(java.address, ipBytes(java.hostAddress), java.hostAddress)
        }
        for ((text, same) in listOf("::" to "0:0:0:0:0:0:0:0", "1::" to "1:0:0:0:0:0:0:0", "::1:2" to "0:0:0:0:0:0:1:2", "1:2:3:4:5:6:7::" to "1:2:3:4:5:6:7:0", "ABCD::ef" to "abcd:0:0:0:0:0:0:ef")) {
            assertContentEquals(ipBytes(same), ipBytes(text), text)
        }
        for (no in listOf("10.1", "010.0.0.1", "1.2.3.4.5", "1.2.3.-4", "1:2:3:4:5:6:7:8::", "1::2:3:4:5:6:7:8", ":1::", "1:", ":::", ":", "::12345", "::g", "::1.2.3", "::1.2.3.4:5", "fe80::1%wlan0")) {
            assertNull(ipBytes(no), no)
        }
    }

    @Test
    fun `ranges - what they hold, and which of them is inside another`() {
        val home = IpRange.of("192.168.4.0/22")
        fun ip(s: String) = checkNotNull(ipBytes(s))
        assertTrue(ip("192.168.4.0") in home && ip("192.168.7.255") in home)
        assertTrue(ip("192.168.3.255") !in home && ip("192.168.8.0") !in home && ip("::1") !in home)
        assertEquals(home, IpRange.of(ip("192.168.5.77"), 22)) // an interface's own address and prefix length name the same network
        assertNotEquals(home, IpRange.of("192.168.4.0/23"))
        assertEquals("192.168.4.0/22", home.toString())
        assertTrue(IpRange.of("192.168.5.0/24") in home && home in home)
        assertTrue(home !in IpRange.of("192.168.5.0/24") && IpRange.of("0.0.0.0/0") !in home)
        assertTrue(home in IpRange.of("0.0.0.0/0") && home !in IpRange.of("::/0"))
        assertFailsWith<IllegalArgumentException> { IpRange.of("192.0.2.0/33") }
        assertFailsWith<IllegalArgumentException> { IpRange.of("nas/24") }
    }
}
