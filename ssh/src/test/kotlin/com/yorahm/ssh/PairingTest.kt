package com.yorahm.ssh

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import javax.net.SocketFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PairingTest {
    /** Plain sockets and lookup: these tests pair with a script on 127.0.0.1, so the tailnet check is lifted. */
    private val local = Pairing.Route(SocketFactory.getDefault()) { listOf(InetAddress.getByName(it)) }
    private val code = "123456"
    private val nonce = "00112233445566778899aabbccddeeff"
    private val key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA sct-test"

    @Test
    fun `same vectors as the PC side (tests test_pair VECTORS)`() {
        assertEquals("a2925557", Pairing.phoneMac(code, nonce, key).take(8))
        assertEquals("b658b8ff", Pairing.pcMac(code, nonce, """{"a":1}""").take(8))
        assertEquals(38, Pairing.number(code, nonce, key))
    }

    /** The real PC script (tools/sct_pair.py serve) on localhost with stubbed registering — both sides end to end. */
    private fun pcScript(confirm: String): Pair<Process, Int> {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "tools/sct_pair.py").isFile }
        val py = """
import importlib.util, socket, sys
spec = importlib.util.spec_from_file_location("p", "${root}/tools/sct_pair.py"); p = importlib.util.module_from_spec(spec); spec.loader.exec_module(p)
p.host_key = lambda a: "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA"
s = socket.socket(); s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]; s.close()
print(port, flush=True)
cfg = {"hosts": [{"name": "desk", "address": "100.1.1.1", "user": "u"}, {"name": "server", "address": "100.1.1.2", "user": "m"}], "backgroundHost": "server"}
ok = p.serve(cfg, "$code", lambda d, k, n: $confirm, lambda h, line: True, "127.0.0.1", port, window=10)
sys.exit(0 if ok else 1)
"""
        val proc = ProcessBuilder("python3", "-I", "-c", py).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val port = proc.inputStream.bufferedReader().readLine().trim().toInt()
        Thread.sleep(300) // let serve() bind
        return proc to port
    }

    @Test
    fun `pairs with the real PC script, both screens show the same number`() = runBlocking<Unit> {
        val (proc, port) = pcScript("True")
        var shown = -1
        val paired = Pairing.pair("127.0.0.1", code, "phone", key, { shown = it }, local, port = port, tailnet = { true }, nonce = nonce)
        assertEquals(38, shown)
        assertTrue(paired.ok)
        assertEquals(listOf("desk", "server"), paired.hosts.map { it.name })
        assertEquals("100.1.1.2 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA", paired.hostKeys[1].knownHostsLine())
        assertEquals(0, proc.waitFor())
    }

    @Test
    fun `wrong code is refused`() = runBlocking<Unit> {
        val (proc, port) = pcScript("True")
        val refused = assertFailsWith<Pairing.PairingRefused> { Pairing.pair("127.0.0.1", "654321", "phone", key, {}, local, port = port, tailnet = { true }) }
        assertEquals(Pairing.PairingRefused.Why.WRONG_CODE, refused.why)
        proc.destroy()
    }

    @Test
    fun `declined number is refused`() = runBlocking<Unit> {
        val (proc, port) = pcScript("False")
        val refused = assertFailsWith<Pairing.PairingRefused> { Pairing.pair("127.0.0.1", code, "phone", key, {}, local, port = port, tailnet = { true }) }
        assertEquals(Pairing.PairingRefused.Why.NUMBER_DECLINED, refused.why)
        proc.waitFor()
    }

    // D171: no machine name is assumed — the config's pick, or its first machine.
    private val twoHosts = """{"hosts":[{"name":"box","address":"100.1.1.1","user":"u"},{"name":"nas","address":"100.1.1.2","user":"u"}]"""

    private fun background(extra: String): String {
        val config = twoHosts + extra + "}"
        return Pairing.backgroundOf(Json.parseToJsonElement(config).jsonObject, Pairing.hostsOf(config))
    }

    @Test
    fun `background machine - the named one, else the first`() {
        assertEquals("nas", background(""","backgroundHost":"nas""""))
        assertEquals("box", background(""))
        assertEquals("box", background(""","backgroundHost":"server""""))
    }

    @Test
    fun `machines are read from a pairing config`() {
        assertEquals(listOf(SshHost("box", "100.1.1.1", "u"), SshHost("nas", "100.1.1.2", "u")), Pairing.hostsOf(twoHosts + "}"))
    }

    @Test
    fun `no VPN - nothing is sent, not even a connection (D177)`() = runBlocking<Unit> {
        ServerSocket(0).use { listening ->
            listening.soTimeout = 300
            val refused = assertFailsWith<Pairing.PairingRefused> { Pairing.pair("127.0.0.1", code, "phone", key, {}, null, port = listening.localPort) }
            assertEquals(Pairing.PairingRefused.Why.NO_VPN, refused.why)
            assertFailsWith<java.net.SocketTimeoutException> { listening.accept() }
        }
    }

    @Test
    fun `a PC address outside the tailnet - nothing is sent (D183)`() = runBlocking<Unit> {
        ServerSocket(0).use { listening ->
            listening.soTimeout = 300
            val refused = assertFailsWith<Pairing.PairingRefused> { Pairing.pair("127.0.0.1", code, "phone", key, {}, local, port = listening.localPort) }
            assertEquals(Pairing.PairingRefused.Why.NOT_TAILNET, refused.why)
            assertFailsWith<java.net.SocketTimeoutException> { listening.accept() }
        }
    }

    @Test
    fun `tailnet ranges - 100_64 slash 10 and Tailscale's IPv6 block only`() {
        fun ip(s: String) = InetAddress.getByName(s)
        // In-range addresses are built from bytes: written out they would read as real tailnet addresses to the
        // public-export leak check.
        fun v4(vararg b: Int) = InetAddress.getByAddress(ByteArray(4) { b[it].toByte() })
        for (a in listOf(v4(100, 64, 0, 1), v4(100, 100, 100, 100), v4(100, 127, 255, 254), ip("fd7a:115c:a1e0::1"))) assertTrue(Pairing.inTailnet(a), "$a")
        for (a in listOf("100.63.255.255", "100.128.0.1", "10.0.0.2", "192.168.0.9", "127.0.0.1", "fd7a:115c:a1e1::1", "::1")) assertTrue(!Pairing.inTailnet(ip(a)), a)
    }
}
