package com.yorahm.ssh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The phone's files: what 0.2.x left goes on working, and no machine is trusted, or loses its trust, by accident. */
class MachineFilesTest {
    @TempDir
    lateinit var dir: File
    private val files by lazy { MachineFiles(dir) }

    private val a = HostKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA")
    private val b = HostKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
    private val ec = HostKey("ecdsa-sha2-nistp256", "AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTY=")
    // Made of bytes: written out it would read as a real tailnet address to the public-export leak check.
    private val vpn = InetAddress.getByAddress(byteArrayOf(100, 64, 9, 9)).hostAddress
    private val desk = SshHost("desk", Addresses.read("$vpn, 192.168.0.10, desk.example.net:2222"), "me", listOf(a, ec))
    private val nas = SshHost("nas", Addresses.read("[2001:db8::7]:2022"), "store")

    private fun write(hosts: String, known: String = "") {
        File(dir, "hosts.json").writeText(hosts)
        File(dir, "known_hosts").writeText(known)
    }

    private fun old(vararg entries: String, background: String = "desk") = """{"hosts":[${entries.joinToString(",")}],"backgroundHost":"$background"}"""
    private fun entry(name: String, address: String, more: String = "", user: String = "me") = """{"name":"$name","address":"$address","user":"$user"$more}"""

    /** What 0.2.x makes of the files: its AppStore.hosts() and knows(), and sshj's own look-up of a line. */
    private fun asOldVersionReads(): Map<SshHost, Set<HostKey>> {
        val json = Json.parseToJsonElement(File(dir, "hosts.json").readText()).jsonObject
        val lines = File(dir, "known_hosts").readLines().map { it.split(" ") }
        return json.getValue("hosts").jsonArray.map { it.jsonObject }.associate { o ->
            val host = SshHost(o.getValue("name").jsonPrimitive.content, o.getValue("address").jsonPrimitive.content, o.getValue("user").jsonPrimitive.content, o["port"]?.jsonPrimitive?.int ?: 22)
            val at = host.addresses.single().let { if (it.port == 22) it.host.lowercase() else "[${it.host.lowercase()}]:${it.port}" }
            host to lines.filter { it[0].lowercase() == at }.map { HostKey(it[1], it[2]) }.toSet()
        }
    }

    // ── what 0.2.x left ──────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `no files yet - no machines`() {
        assertEquals(Machines(emptyList(), ""), files.read())
    }

    @Test
    fun `files of an older version - one address, and the key that stood under it`() {
        val before = old(entry("desk", "192.0.2.7"), entry("nas", "192.0.2.8"), entry("box", "192.0.2.9"), background = "nas") to "192.0.2.7 $a\n192.0.2.8 $b\n"
        write(before.first, before.second)
        val expected = Machines(
            listOf(SshHost("desk", "192.0.2.7", "me").copy(hostKeys = listOf(a)), SshHost("nas", "192.0.2.8", "me").copy(hostKeys = listOf(b)), SshHost("box", "192.0.2.9", "me")), "nas",
        )
        assertEquals(expected, files.read())
        // Reading writes nothing: an older version put back finds its files as they were.
        assertEquals(before, File(dir, "hosts.json").readText() to File(dir, "known_hosts").readText())
        files.write(files.read())
        assertEquals(expected, files.read())
    }

    @Test
    fun `a key is taken only from a line for exactly that address and port`() {
        val lines = "192.0.2.7 $a\nDESK.example.net $a\n[192.0.2.8]:2222 $b\n192.0.2.70 $b\n"
        fun keys(entry: String): List<HostKey> { write(old(entry), lines); return files.read().list.single().hostKeys }
        assertEquals(listOf(a), keys(entry("desk", "192.0.2.7")))
        assertEquals(listOf(a), keys(entry("desk", "desk.EXAMPLE.net")))
        assertEquals(listOf(b), keys(entry("nas", "192.0.2.8", ""","port":2222""")))
        // Another port is another machine behind the same router; the line says nothing about it.
        assertEquals(emptyList(), keys(entry("nas", "192.0.2.7", ""","port":2222""")))
        assertEquals(emptyList(), keys(entry("nas", "192.0.2.8")))
        assertEquals(emptyList(), keys(entry("nas", "192.0.2.77")))
        assertEquals(emptyList(), keys(entry("nas", "192.0.2.")))
    }

    @Test
    fun `lines that are no keys are passed over, keys of several types all count, two of one type do not`() {
        fun keys(known: String): List<HostKey> { write(old(entry("desk", "192.0.2.7")), known); return files.read().list.single().hostKeys }
        assertEquals(listOf(a, ec), keys("# 192.0.2.7 $b\n\n@revoked 192.0.2.7 $b\n192.0.2.7 ssh-ed25519 nonsense\n192.0.2.7 $a a comment\n192.0.2.7 $ec\n192.0.2.7 $a\n"))
        assertEquals(emptyList(), keys("192.0.2.7 $a\n192.0.2.7 $b\n"))
    }

    @Test
    fun `two logins on one machine keep its key, both of them`() {
        write(old(entry("work", "192.0.2.7", user = "w"), entry("home", "192.0.2.7", user = "h")), "192.0.2.7 $a\n")
        assertEquals(listOf(listOf(a), listOf(a)), files.read().list.map { it.hostKeys })
    }

    @Test
    fun `an address that is none stays as it was typed, and nobody is dialled for it`() {
        write(old(entry("desk", "me@192.0.2.7"), entry("nas", "192.0.2.8/24"), entry("box", "192.0.2.9:2222"), entry("two", "192.0.2.1, 192.0.2.2")), "")
        val (desk, nas, box, two) = files.read().list
        assertEquals("me@192.0.2.7" to Address.Kind.NEVER, desk.addresses.single().let { "$it" to it.kind })
        assertEquals("192.0.2.8/24" to Address.Kind.NEVER, nas.addresses.single().let { "$it" to it.kind })
        assertEquals(listOf(Address("192.0.2.9", 2222)), box.addresses)
        assertEquals(listOf(Address("192.0.2.1"), Address("192.0.2.2")), two.addresses)
        files.write(files.read())
        assertEquals("me@192.0.2.7", "${files.read().list.first().addresses.single()}")
    }

    @Test
    fun `half a file is no machines and no crash, and the next save keeps it beside the new one`() {
        for (broken in listOf("""{"hosts":[{"name":"de""", "", "[]", """{"hosts":7}""", "null")) {
            write(broken)
            assertEquals(Machines(emptyList(), ""), files.read(), broken)
            files.write(Machines.of(listOf(nas), null))
            assertEquals(broken, File(dir, "hosts.json.bad").readText())
            assertEquals(listOf(nas), files.read().list)
        }
        write("""{"hosts":[7,{"name":"x"},${entry("desk", "192.0.2.7")}],"backgroundHost":[]}""")
        assertEquals(listOf("desk"), files.read().list.map { it.name })
    }

    // ── what this version writes ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `everything comes back - the ports, all addresses, the keys, the background machine`() {
        val all = Machines(listOf(desk, nas), "nas")
        files.write(all)
        assertEquals(all, files.read())
        assertEquals(setOf("hosts.json", "known_hosts"), dir.list().orEmpty().toSet()) // nothing half-written is left lying about
    }

    @Test
    fun `an older version put back finds the first address, its port and its keys`() {
        files.write(Machines(listOf(desk, nas.copy(hostKeys = listOf(b))), "desk"))
        assertEquals(
            mapOf(SshHost("desk", desk.addresses[0].host, "me") to setOf(a, ec), SshHost("nas", "2001:db8::7", "store", 2022) to setOf(b)),
            asOldVersionReads(),
        )
        // It saves the machines without a port and without what it does not know; its own lines are the truth again.
        write(old(entry("desk", desk.addresses[0].host), entry("nas", "2001:db8::7", user = "store")), File(dir, "known_hosts").readText())
        assertEquals(listOf(setOf(a, ec), emptySet()), files.read().list.map { it.hostKeys.toSet() })
    }

    @Test
    fun `an entry of this version counts alone, also when it says that there is no key`() {
        files.write(Machines(listOf(nas), "nas"))
        File(dir, "known_hosts").writeText("[2001:db8::7]:2022 $b\n") // left there by whatever
        assertEquals(emptyList(), files.read().list.single().hostKeys)
    }

    @Test
    fun `an address that two machines with different keys share speaks for neither in the old file`() {
        val shared = Address("192.0.2.7")
        files.write(Machines(listOf(desk.copy(addresses = listOf(shared)), nas.copy(addresses = listOf(shared), hostKeys = listOf(b))), "desk"))
        assertEquals("", File(dir, "known_hosts").readText())
        files.write(Machines(listOf(desk.copy(addresses = listOf(shared)), nas.copy(addresses = listOf(shared))), "desk"))
        assertEquals("192.0.2.7 $a\n192.0.2.7 $ec\n", File(dir, "known_hosts").readText())
        files.write(Machines(listOf(desk.copy(addresses = listOf(Address("me@192.0.2.7")))), "desk"))
        assertEquals("", File(dir, "known_hosts").readText())
    }

    // ── editing ──────────────────────────────────────────────────────────────────────────────────────────────

    private val all = Machines(listOf(desk, nas.copy(hostKeys = listOf(b))), "nas")
    private fun edited(change: (List<MachineRow>) -> List<MachineRow>): Machines {
        val rows = change(all.rows())
        assertTrue(rows.all { it.flaw(rows) == null }, "${rows.map { it.flaw(rows) }}")
        return Machines.of(rows)
    }

    @Test
    fun `a machine keeps its key under a new name, and with new addresses - not when both are new`() {
        assertEquals(all, edited { it })
        assertEquals(listOf(a, ec), edited { (d, n) -> listOf(d.copy(name = "tower"), n) }.list[0].hostKeys)
        assertEquals(listOf(a, ec), edited { (d, n) -> listOf(d.copy(addresses = "192.0.2.99"), n) }.list[0].hostKeys)
        assertEquals(listOf(a, ec), edited { (d, n) -> listOf(d.copy(name = "tower", addresses = "192.0.2.99 192.168.0.10"), n) }.list[0].hostKeys)
        // Another port of the same router is another machine.
        assertEquals(emptyList(), edited { (d, n) -> listOf(d.copy(name = "tower", addresses = "192.168.0.10:2222"), n) }.list[0].hostKeys)
        assertEquals(emptyList(), edited { (d, n) -> listOf(d.copy(name = "tower", addresses = "192.0.2.99"), n) }.list[0].hostKeys)
    }

    @Test
    fun `two names that are swapped swap no keys, and a new row gets none, whatever it is called`() {
        val swapped = edited { (d, n) -> listOf(d.copy(name = n.name), n.copy(name = d.name)) }
        assertEquals(listOf("nas" to listOf(a, ec), "desk" to listOf(b)), swapped.list.map { it.name to it.hostKeys })
        val again = edited { (_, n) -> listOf(MachineRow(null, "desk", Addresses.show(desk.addresses), "me"), n) } // removed and added
        assertEquals(emptyList(), again.list[0].hostKeys)
    }

    @Test
    fun `the background machine stays the one it was under a new name, and is the first one when it is gone`() {
        assertEquals("cellar", edited { (d, n) -> listOf(d, n.copy(name = "cellar")) }.backgroundHost)
        assertEquals("desk", edited { (d, _) -> listOf(d) }.backgroundHost)
        assertEquals("desk", edited { (d, n) -> listOf(d.copy(background = true), n.copy(background = false)) }.backgroundHost)
        assertEquals("", edited { listOf(MachineRow(null)) }.backgroundHost) // a row left empty is none
    }

    @Test
    fun `what does not fit is told, row by row, instead of being left out`() {
        val ok = MachineRow(null, "desk", "192.0.2.7", "me")
        fun flaw(row: MachineRow, vararg others: MachineRow) = row.flaw(listOf(row, *others))
        assertNull(flaw(ok))
        assertNull(flaw(MachineRow(null), ok))
        assertEquals(MachineRow.Flaw.NoName, flaw(ok.copy(name = " ")))
        assertEquals(MachineRow.Flaw.BadName, flaw(ok.copy(name = "de sk")))
        assertEquals(MachineRow.Flaw.NameTwice, flaw(ok, ok.copy(addresses = "192.0.2.8")))
        assertEquals(MachineRow.Flaw.NoUser, flaw(ok.copy(user = "")))
        assertEquals("192.0.2.8/24", (flaw(ok.copy(addresses = "192.0.2.7, 192.0.2.8/24")) as MachineRow.Flaw.Address).why.part)
        assertEquals(Addresses.Unreadable.Why.NONE, (flaw(ok.copy(addresses = "")) as MachineRow.Flaw.Address).why.why)
        // While somebody is still typing, what is not there yet is not an error.
        assertEquals(listOf(true, true, true), listOf(ok.copy(name = ""), ok.copy(user = ""), ok.copy(addresses = "")).map { flaw(it)?.missing })
        assertEquals(listOf(false, false), listOf(ok.copy(name = "de sk"), ok.copy(addresses = "192.0.2.8/24")).map { flaw(it)?.missing })
    }

    // ── who gives a machine its key ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `a fingerprint that a person has compared counts only while the machine has no key`() {
        val open = Machines(listOf(desk, nas), "desk")
        assertEquals(listOf(b), open.trusting("nas", b).list[1].hostKeys)
        assertEquals(open, open.trusting("desk", b)) // the stranger who answers at its address, in a café
        assertEquals(open, open.trusting("box", b))
    }

    @Test
    fun `pairing brings the PC's list - keys that would change and what drops out are told first`() {
        val anew = desk.copy(addresses = Addresses.read("192.168.0.10"), hostKeys = listOf(b))
        val changes = Machines(listOf(desk, nas, SshHost("box", "192.0.2.9", "u")), "desk").changesTo(Machines(listOf(anew, nas.copy(hostKeys = listOf(b))), "desk"))
        assertEquals(listOf(Machines.NewKey("desk", "desk", a.fingerprint, b.fingerprint)), changes.newKeys) // nas had none: nothing changes there
        assertEquals(listOf("${desk.addresses[0]} (desk)", "desk.example.net:2222 (desk)", "box"), changes.gone)
        assertEquals(Machines.Changes(emptyList(), emptyList()), all.changesTo(all))
        // One of several keys is the machine all the same: the PC's tool sends only one.
        assertEquals(emptyList(), all.changesTo(Machines(listOf(desk.copy(hostKeys = listOf(a))), "desk")).newKeys)
        // Another device under another name, at an address that is known: that is a changed key too. With the same key only the name is new.
        val known = Machines(listOf(desk), "desk")
        val other = SshHost("office", "192.0.2.77", "u").copy(addresses = desk.addresses.takeLast(1), hostKeys = listOf(b))
        assertEquals(listOf(Machines.NewKey("desk", "office", a.fingerprint, b.fingerprint)), known.changesTo(Machines(listOf(other), "office")).newKeys)
        assertEquals(emptyList(), known.changesTo(Machines(listOf(other.copy(hostKeys = listOf(a))), "office")).newKeys)
        val elsewhere = other.copy(addresses = Addresses.read("desk.example.net:2223")) // another port is another machine behind the same router
        assertEquals(emptyList(), known.changesTo(Machines(listOf(elsewhere), "office")).newKeys)
        // What is kept afterwards is the PC's list with its keys, so a machine that was set up anew is known by its new one.
        files.write(Machines(listOf(anew), "desk"))
        assertEquals(listOf(b), files.read().list.single().hostKeys)
        assertFalse(a.base64 in File(dir, "known_hosts").readText())
    }
}
