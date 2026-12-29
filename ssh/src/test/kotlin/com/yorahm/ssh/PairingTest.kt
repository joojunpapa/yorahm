package com.yorahm.ssh

import com.yorahm.ssh.Pairing.PairingRefused
import com.yorahm.ssh.Pairing.PairingRefused.Why
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The phone's part in pairing: against the real tool from its start to its end, and against PCs that are not what they should be. */
class PairingTest {
    private val own = HostKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIIXJgoW6AZTbOx8PvOLLNk8t/BjBVWP+xEjoelG9stkA")
    private val key = "$own yorahm-test"
    private val folder: Path = Files.createTempDirectory("pairing")
    private val open = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tidy() {
        open.forEach { runCatching { it.close() } }
        folder.toFile().deleteRecursively()
    }

    /** One call. Each test has a count of tries of its own, and does not wait as long as a phone does. */
    private suspend fun pair(port: Int, code: String, tries: CodeTries = CodeTries(), pace: PairPace = PairPace(nextMs = 2_000), onNumber: (Int) -> Unit = {}) =
        Pairing.pair("127.0.0.1", code, "Test phone", key, false, onNumber, port, tries, pace) { error("no name to look up") }

    private suspend fun refused(port: Int, code: String = "123456", tries: CodeTries = CodeTries(), pace: PairPace = PairPace(nextMs = 2_000)): Why =
        assertFailsWith<PairingRefused> { pair(port, code, tries, pace) }.why

    // ── the real tool ───────────────────────────────────────────────────────────────────────────────────────────────

    /** tools/yorahm_pair.py on a terminal where somebody types [answer] to every question; the machines are made up (pairing_tool.py). */
    private inner class Tool(answer: String) : AutoCloseable {
        private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "tools/yorahm_pair.py").isFile }
        val port = ServerSocket(0).use { it.localPort }
        private val process: Process
        val screen = StringBuffer()

        init {
            folder.resolve("home/.config/yorahm").createDirectories().resolve("pair.json").writeText(
                """{"hosts":[{"name":"desk","user":"u","addresses":["192.168.0.10","[fd12:3456:789a::7]:2222"]},
                    {"name":"server","user":"srv","ssh":"server","address":"192.168.0.11"}],"backgroundHost":"server"}""",
            )
            fun said(address: String) = """"said":{"keys":["$own"],"devices":["eth0"],"links":[{"ifname":"eth0","flags":["UP"],"link_type":"ether",
                "addr_info":[{"family":"inet","local":"$address","prefixlen":24,"scope":"global"}]}]}"""
            folder.resolve("machines.json").writeText(
                """{"desk":{${said("192.168.0.10")}},"server":{${said("192.168.0.11")},"settings":{"hostname":"192.168.0.11"}}}""",
            )
            val driver = Path.of(checkNotNull(javaClass.getResource("/pairing_tool.py")).toURI()).toString()
            process = ProcessBuilder(
                "python3", "-I", "-u", driver, "$root/tools", "$folder", "--answer", answer, "--listen", "127.0.0.1", "--port", "$port",
            ).redirectErrorStream(true).start()
            open += this
            thread(isDaemon = true) {
                val shown = process.inputStream.bufferedReader()
                generateSequence { runCatching { shown.read() }.getOrNull()?.takeIf { it >= 0 } }.forEach { screen.append(it.toChar()) }
            }
        }

        fun sees(pattern: String): MatchResult {
            val until = System.nanoTime() + 20_000_000_000
            while (System.nanoTime() < until) {
                Regex(pattern).find(screen)?.let { return it }
                Thread.sleep(10)
            }
            error("nothing like $pattern on the screen:\n$screen")
        }

        fun code() = sees("Pairing code: (\\d{3}) (\\d{3}) ").destructured.let { (a, b) -> a + b }
        fun ends(): Int = process.run { assertTrue(waitFor(20, TimeUnit.SECONDS), "still running:\n$screen"); exitValue() }
        override fun close() = process.destroyForcibly().waitFor().let {}
    }

    @Test
    fun `pairs with the real tool, and both screens show the same number`() = runBlocking<Unit> {
        val tool = Tool("y")
        var shown = -1
        val paired = pair(tool.port, tool.code(), pace = PairPace()) { shown = it }
        assertTrue(paired.ok)
        assertEquals("%02d".format(shown), tool.sees("Press y only if the phone shows (\\d\\d) right now").groupValues[1])
        val desk = SshHost("desk", listOf(Address("192.168.0.10"), Address("fd12:3456:789a::7", 2222)), "u", listOf(own))
        assertEquals(listOf(desk, SshHost("server", listOf(Address("192.168.0.11")), "srv", listOf(own))), paired.machines.list)
        assertEquals("server", paired.machines.backgroundHost)
        assertEquals(0, tool.ends())
        val line = """"line": "restrict,from=\"192.168.0.0/24,fd12:3456:789a::/64\" $own yorahm-Test_phone""""
        val asked = folder.resolve("registered.jsonl").readText()
        assertEquals(2, asked.lines().count { line in it }, asked)
    }

    @Test
    fun `the tool's no is a no`() = runBlocking<Unit> {
        val tool = Tool("n")
        assertEquals(Why.NUMBER_DECLINED, refused(tool.port, tool.code(), pace = PairPace()))
        assertEquals(1, tool.ends())
        assertTrue(!folder.resolve("registered.jsonl").toFile().exists())
    }

    @Test
    fun `a wrong code three times - the tool stops, and the phone uses that code no more`() = runBlocking<Unit> {
        val tool = Tool("y")
        val wrong = if (tool.code() == "000000") "111111" else "000000"
        val tries = CodeTries()
        assertEquals(listOf(Why.WRONG_CODE, Why.WRONG_CODE, Why.CODE_USED_UP), List(3) { refused(tool.port, wrong, tries) })
        assertEquals(1, tool.ends())
        ServerSocket(0).use { nobodyIsCalled ->
            nobodyIsCalled.soTimeout = 300
            assertEquals(Why.CODE_USED_UP, refused(nobodyIsCalled.localPort, wrong, tries))
            assertFailsWith<java.net.SocketTimeoutException> { nobodyIsCalled.accept() }
        }
    }

    @Test
    fun `leaving the screen hangs up, which ends the question on the PC`() = runBlocking<Unit> {
        val tool = Tool("not yet") // asked again and again
        val code = tool.code()
        val pairing = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { pair(tool.port, code, pace = PairPace()) }
        tool.sees("Same number\\?")
        pairing.cancelAndJoin()
        assertEquals(1, tool.ends())
        assertTrue("The phone has hung up; nothing was registered." in tool.screen.toString(), tool.screen.toString())
    }

    // ── PCs that are not what they should be ────────────────────────────────────────────────────────────────────────

    /** Whoever answers at the PC's address: says these lines in turn, each after one of the phone's; then hangs up, or stays silent. */
    private fun pc(vararg lines: (String) -> String, silent: Boolean = false): Pair<Int, List<String>> {
        val heard = mutableListOf<String>()
        val door = ServerSocket(0).also { open += it }
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val s: Socket = door.accept().also { open += it }
                    val input = s.getInputStream().bufferedReader()
                    for (say in lines) s.getOutputStream().write((say(input.readLine().also { synchronized(heard) { heard += it } }) + "\n").toByteArray())
                    if (!silent) { s.shutdownOutput(); input.readText(); s.close() }
                }
            }
        }
        return door.localPort to heard
    }

    @Test
    fun `an older tool, a later one, and something else on that port`() = runBlocking<Unit> {
        assertEquals(Why.OLD_TOOL, refused(pc({ """{"error":"code","ok":false}""" }).first)) // what 0.2.x says to a first line that it does not know
        assertEquals(Why.OLD_APP, refused(pc({ """{"error":"version","speaks":3}""" }).first))
        assertEquals(Why.OLD_TOOL, refused(pc({ """{"error":"version","speaks":1}""" }).first))
        assertEquals(Why.UNTRUSTED_REPLY, refused(pc({ "HTTP/1.1 400 Bad Request" }).first))
        assertEquals(Why.UNTRUSTED_REPLY, refused(pc({ "{}" }).first))
        assertEquals(Why.UNTRUSTED_REPLY, refused(pc({ "x".repeat(100_000) }).first))
        assertEquals(Why.CLOSED, refused(pc().first))
    }

    @Test
    fun `nobody there, nobody listening, and somebody who says nothing`() = runBlocking<Unit> {
        assertEquals(Why.NOT_RUNNING, refused(ServerSocket(0).use { it.localPort }))
        // As Android words it, where the same exception stands for several errors.
        for ((error, refused) in listOf(
            "ECONNREFUSED (Connection refused)" to true, "ENETUNREACH (Network is unreachable)" to false, "EPERM (Operation not permitted)" to false,
        )) {
            val e = java.net.ConnectException("failed to connect to /192.0.2.7 (port 47622) after 10000ms: isConnected failed: $error")
            assertEquals(refused, Pairing.turnedAway(e), error)
        }
        assertEquals(Why.NO_ANSWER, refused(pc(silent = true).first, pace = PairPace(nextMs = 200)))
        for (odd in listOf("", "192.0.2", "192.0.2.7:2222", "192.0.2.7 192.0.2.8", "me@192.0.2.7")) { // with a port it is an sshd's address, not the tool's
            assertEquals(Why.NOT_AN_ADDRESS, named(odd), odd)
        }
    }

    /** What comes of calling a PC by this name, when it stands for these addresses and nobody listens there. */
    private suspend fun named(name: String, hasVpn: Boolean = false, vararg standsFor: String): Why {
        val port = ServerSocket(0).use { it.localPort }
        return assertFailsWith<PairingRefused> { Pairing.pair(name, "123456", "p", key, hasVpn, {}, port, CodeTries(), PairPace()) { standsFor.map(::Address) } }.why
    }

    @Test
    fun `a VPN that is off is the reason, and not the PC`() = runBlocking<Unit> {
        assertEquals(Why.NEEDS_VPN, named("desk.tail1234.ts.net"))
        assertEquals(Why.NEEDS_VPN, named("desk.tail1234.ts.net", standsFor = arrayOf("127.0.0.1"))) // whoever turned the call away was not the PC
        assertEquals(Why.NOT_RUNNING, named("desk.tail1234.ts.net", hasVpn = true, "127.0.0.2", "127.0.0.1"))
        assertEquals(Why.NO_ANSWER, named("desk.tail1234.ts.net", hasVpn = true))
        assertEquals(Why.NO_ANSWER, named("desk.example.net"))
        assertEquals(Why.NOT_RUNNING, named("desk.lan", standsFor = arrayOf("127.0.0.1")))
    }

    @Test
    fun `a line that trickles in, and one that never ends`() = runBlocking<Unit> {
        fun talker(piece: Int, pauseMs: Long): Int {
            val door = ServerSocket(0).also { open += it }
            val x = ByteArray(piece) { 'x'.code.toByte() }
            thread(isDaemon = true) { runCatching { door.accept().getOutputStream().use { while (true) { it.write(x); Thread.sleep(pauseMs) } } } }
            return door.localPort
        }
        val began = System.nanoTime()
        assertEquals(Why.NO_ANSWER, refused(talker(piece = 1, pauseMs = 1), pace = PairPace(nextMs = 300)))
        // There is always something more to read, and nothing but the clock to end it.
        Socket("127.0.0.1", talker(piece = 1, pauseMs = 0)).use { s -> assertFailsWith<java.net.SocketTimeoutException> { Wire(s).hear(100, most = Int.MAX_VALUE) } }
        assertEquals(Why.UNTRUSTED_REPLY, refused(talker(piece = 60_000, pauseMs = 0), pace = PairPace(nextMs = 5_000)))
        assertTrue(System.nanoTime() - began < 3_000_000_000)
    }

    @Test
    fun `somebody in the PC's place without the code gets one guess a call, and nothing of the phone's`() = runBlocking<Unit> {
        // It speaks J-PAKE as it should, with another code, and then claims to have proven itself.
        val machines = """{"machines":[{"name":"desk","user":"u","addresses":["203.0.113.9"],"hostKey":"$own"}],"registered":{"desk":true}}"""
        for (claim in listOf("""{"tag":"${"0".repeat(64)}"}""", machines, "{}")) {
            val tries = CodeTries()
            val shown = mutableListOf<Int>()
            val (port, heard) = pc({ impostor("999999", it) }, { claim })
            val why = List(3) { assertFailsWith<PairingRefused> { pair(port, "123456", tries) { n -> shown += n } }.why }
            assertEquals(listOf(Why.UNTRUSTED_REPLY, Why.UNTRUSTED_REPLY, Why.CODE_USED_UP), why, claim)
            assertEquals(emptyList(), shown, "a number is shown only once the PC has proven itself")
            synchronized(heard) { assertTrue(heard.none { "Test phone" in it || own.base64 in it }) }
        }
    }

    @Test
    fun `whoever hangs up with the phone's half in his hands has had his guess as well`() = runBlocking<Unit> {
        // He tries one code against it at home, and the next with the next call.
        val tries = CodeTries()
        val (port, heard) = pc({ impostor("999999", it) })
        assertEquals(listOf(Why.CLOSED, Why.CLOSED, Why.CODE_USED_UP), List(3) { refused(port, "123456", tries) })
        assertEquals(Why.CODE_USED_UP, refused(port, "123456", tries))
        synchronized(heard) { assertEquals(3, heard.size) } // and is not called a fourth time
    }

    @Test
    fun `somebody in between who has seen the code cannot call until the numbers happen to agree`() = runBlocking<Unit> {
        // He shows the phone that he knows it, looks at the number, and hangs up when the PC shows another one. The person only sees a call that broke off.
        val tries = CodeTries()
        val shown = mutableListOf<Int>()
        val why = List(4) {
            // A call each, since the exchange ends with the first who proves that he knows the code.
            val port = knows("lambda phone: phone.caller.__exit__() or ('left', {})")
            assertFailsWith<PairingRefused> { pair(port, "123456", tries) { n -> shown += n } }.why
        }
        assertEquals(listOf(Why.CLOSED, Why.CLOSED, Why.CODE_USED_UP, Why.CODE_USED_UP), why)
        assertEquals(3, shown.size)
        // The right PC, and a code that is asked for no more once the machines are here.
        val again = CodeTries()
        repeat(2) { assertEquals(Why.NUMBER_DECLINED, refused(honest("""{"declined":true}"""), "123456", again)) }
        val good = """{"machines":[{"name":"desk","user":"u","addresses":["192.0.2.7"],"hostKey":"$own"}],"registered":{"desk":true}}"""
        repeat(4) { assertTrue(pair(honest(good), "123456", again).ok) }
    }

    /** The PC's side of the exchange by itself, as x. */
    private fun python(program: String, argument: String): Process {
        val tools = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools") }.first { File(it, "pair_exchange.py").isFile }
        val start = "import json, socket, sys; sys.dont_write_bytecode = True; sys.path.insert(0, sys.argv[1]); import pair_exchange as x; "
        return ProcessBuilder("python3", "-I", "-c", start + program, "$tools", argument).start().also { open += AutoCloseable { it.destroyForcibly() } }
    }

    /** Line 2 of somebody who tries this code. */
    private fun impostor(code: String, line1: String): String {
        val p = python("print(x.Exchange(sys.argv[2]).line2(sys.stdin.buffer.readline().strip()).decode())", code)
        p.outputStream.use { it.write((line1 + "\n").toByteArray()) }
        return p.inputStream.bufferedReader().readLine()
    }

    @Test
    fun `how often a code was shown and brought nothing is counted for each code`() {
        val tries = CodeTries()
        repeat(2) { tries.of("111111").count() }
        tries.of("222222").count()
        assertTrue(!tries.usedUp("111111"))
        tries.of("111111").count()
        assertTrue(tries.usedUp("111111") && !tries.usedUp("222222"))
        tries.of("111111").forget()
        assertTrue(!tries.usedUp("111111"))
    }

    // ── the list of machines ────────────────────────────────────────────────────────────────────────────────────────

    // D171: no machine name is assumed — the config's pick, or its first machine.
    private val twoHosts = """{"hosts":[{"name":"box","address":"192.0.2.1","user":"u"},{"name":"nas","address":"192.0.2.2","user":"u"}]"""

    @Test
    fun `background machine - the named one, else the first`() {
        val hosts = Pairing.hostsOf("$twoHosts}")
        assertEquals("nas", Machines.of(hosts, "nas").backgroundHost)
        assertEquals("box", Machines.of(hosts, null).backgroundHost)
        assertEquals("box", Machines.of(hosts, "server").backgroundHost)
        assertEquals("", Machines.of(emptyList(), "server").backgroundHost)
    }

    @Test
    fun `machines are read from a pairing config - one address as in older files, or several`() {
        assertEquals(listOf(SshHost("box", "192.0.2.1", "u"), SshHost("nas", "192.0.2.2", "u")), Pairing.hostsOf("$twoHosts}"))
        fun one(fields: String) = Pairing.hostsOf("""{"hosts":[{"name":"box","user":"u",$fields}]}""").single().addresses
        assertEquals(listOf(Address("192.0.2.7", 2222)), one(""""address":"192.0.2.7","port":2222"""))
        assertEquals(listOf(Address("2001:db8::7", 2222)), one(""""address":"2001:db8::7","port":2222"""))
        assertEquals(listOf(Address("192.0.2.7"), Address("box.example.net", 2222)), one(""""addresses":["192.0.2.7","box.example.net:2222"]"""))
    }

    @Test
    fun `what a PC that knows the code may still not say`() = runBlocking<Unit> {
        // The whole answer is checked, also from the right PC: its fields go into files and logins as they are.
        val good = """{"name":"desk","user":"u","addresses":["192.0.2.7"],"hostKey":"$own"}"""
        for ((answer, fits) in listOf(
            """{"machines":[$good],"backgroundHost":"desk","registered":{"desk":true}}""" to true,
            """{"machines":[],"registered":{}}""" to false,
            """{"machines":[$good,$good],"registered":{}}""" to false,
            """{"machines":[${good.replace(",\"hostKey\":\"$own\"", "")}],"registered":{}}""" to false,
            """{"machines":[${good.replace("192.0.2.7", "192.0.2.7\\n*")}],"registered":{}}""" to false,
            """{"machines":[${good.replace("\"u\"", "\"u x\"")}],"registered":{}}""" to false,
            """{"machines":[${good.replace("\"u\"", "\"-v\"")}],"registered":{}}""" to false, // some ssh would take it for an option
            """{"machines":[$good],"registered":{},"more":"${"x".repeat(100_000)}"}""" to true,
            """{"machines":[$good],"registered":{},"more":"${"x".repeat(300_000)}"}""" to false, // a list of machines is not that long, and the phone's memory has an end
            """{"machines":7}""" to false,
            """{}""" to false,
        )) {
            val port = honest(answer)
            val got = runCatching { pair(port, "123456") }
            if (fits) assertEquals(listOf("desk"), got.getOrThrow().machines.list.map { it.name })
            else assertEquals(Why.UNTRUSTED_REPLY, assertIs<PairingRefused>(got.exceptionOrNull(), answer).why, answer)
        }
    }

    /** A PC that knows 123456 and hands over exactly this. */
    private fun honest(answer: String): Int {
        val file = Files.createTempFile(folder, "answer", ".json").also { it.writeText(answer) } // an argument may not be as long as that
        return knows("lambda phone: ('paired', json.load(open(sys.argv[2])))", "$file")
    }

    /** One that knows 123456, and what it does with a phone that knows it too. */
    private fun knows(meet: String, argument: String = ""): Int {
        val p = python("s = socket.create_server(('127.0.0.1', 0)); print(s.getsockname()[1], flush=True); x.serve([s], '123456', $meet)", argument)
        return p.inputStream.bufferedReader().readLine().trim().toInt()
    }
}
