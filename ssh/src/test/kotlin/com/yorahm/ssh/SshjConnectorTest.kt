package com.yorahm.ssh

import com.yorahm.ssh.SshFailure.Why
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Who is logged in to, and who is not: the real library against a server in memory. */
class SshjConnectorTest {
    private val sshd = MemorySshd()
    private val stranger = MemorySshd()
    private val credentials = SshCredentials(SshKeys.generate("test").privateOpenSsh)
    private val ssh = SshjConnector(Pace(reachMs = 1_500, logInMs = 1_500, byeMs = 300))

    @AfterTest
    fun end() { sshd.close(); stranger.close() }

    private suspend fun why(work: suspend () -> Any): Why = assertFailsWith<SshFailure> { work() }.why

    @Test
    fun `a command gets what is given to it whole, and hears that it ends there`() = runBlocking<Unit> {
        val much = ByteArray(300_000) { (it * 31).toByte() }
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(much).joinToString("") { "%02x".format(it) }
        ssh.connect(sshd.host(), credentials, 60).use { c ->
            for ((given, told) in listOf(much to "300000 $sum", ByteArray(0) to "0 e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"))
                assertEquals(told, c.exec("python3 -c 'import hashlib,sys; d=sys.stdin.buffer.read(); print(len(d), hashlib.sha256(d).hexdigest())'", given).trim())
        }
    }

    @Test
    fun `it logs in, runs commands and reads a stream`() = runBlocking<Unit> {
        ssh.connect(sshd.host(), credentials, 60).use { c ->
            assertEquals("hello there\n", c.exec("echo hello there"))
            val first = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { assertEquals("one", c.lines("stream").first()) }
            while ("stream" !in sshd.last().commands) delay(10)
            sshd.last().say("one")
            first.join()
            assertEquals("still here\n", c.exec("echo still here"))
        }
        assertEquals(listOf("me"), sshd.last().users.distinct())
    }

    @Test
    fun `the key belongs to the machine - it is known at every address, and nobody else is at any`() = runBlocking<Unit> {
        val name = Address("localhost", sshd.address.port) // never dialled before, and no line in any file for it
        val desk = SshHost("desk", listOf(sshd.address, name, stranger.address), "me", listOf(sshd.hostKey))
        ssh.reach(desk, name).logIn(credentials, 60).use { assertEquals("in\n", it.exec("echo in")) }
        assertEquals(Why.OTHER_KEY, why { ssh.reach(desk, stranger.address) })
        assertEquals(emptyList(), stranger.last().users.toList()) // not even the login's name was told
        while (!stranger.last().ended) delay(10)
        // A machine may be known by several keys; any of them will do.
        ssh.reach(desk.copy(hostKeys = listOf(stranger.hostKey, sshd.hostKey)), name).close()
    }

    @Test
    fun `without a key nobody is dialled`() = runBlocking<Unit> {
        assertFailsWith<IllegalArgumentException> { ssh.connect(sshd.host().copy(hostKeys = emptyList()), credentials, 60) }
        delay(100)
        assertEquals(0, sshd.connections.size)
    }

    @Test
    fun `a machine that says no to the login is not a machine that does not answer`() = runBlocking<Unit> {
        sshd.refuses = true
        assertEquals(Why.REFUSED, why { ssh.connect(sshd.host(), credentials, 60) })
        while (!sshd.last().ended) delay(10)
        sshd.refuses = false
        val reached = ssh.reach(sshd.host(), sshd.address)
        sshd.last().drop()
        assertEquals(Why.NO_ANSWER, why { reached.logIn(credentials, 60) })
    }

    @Test
    fun `nobody there, somebody who says nothing, or only hello - no answer, within the time`() = runBlocking<Unit> {
        fun host(port: Int) = SshHost("desk", listOf(Address("127.0.0.1", port)), "me", listOf(sshd.hostKey))
        val free = ServerSocket(0).use { it.localPort }
        assertEquals(Why.NO_ANSWER, why { ssh.connect(host(free), credentials, 60) })
        for (hello in listOf("", "SSH-2.0-hello\r\n")) ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { quiet ->
            val talk = launch(Dispatchers.IO) { runCatching { quiet.accept().use { it.getOutputStream().write(hello.toByteArray()); it.getInputStream().readAllBytes() } } }
            val from = System.nanoTime()
            assertEquals(Why.NO_ANSWER, why { ssh.connect(host(quiet.localPort), credentials, 60) })
            val ms = (System.nanoTime() - from) / 1_000_000
            assertTrue(ms in 1_400..4_000, "'$hello' took $ms ms")
            talk.join() // the socket behind it is closed as well
        }
    }

    @Test
    fun `an attempt that is given up returns at once and leaves nothing open`() = runBlocking<Unit> {
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { quiet ->
            val left = launch(Dispatchers.IO) { quiet.accept().use { it.getInputStream().readAllBytes() } }
            val attempt = launch(Dispatchers.IO) { ssh.reach(sshd.host(), Address("127.0.0.1", quiet.localPort)) }
            delay(300)
            val from = System.nanoTime()
            attempt.cancelAndJoin()
            assertTrue((System.nanoTime() - from) / 1_000_000 < 500)
            left.join()
        }
        val reached = ssh.reach(sshd.host(), sshd.address)
        reached.close()
        while (!sshd.last().ended) delay(10)
        assertEquals(emptyList(), sshd.last().users.toList())
    }

    @Test
    fun `a fingerprint is fetched from the first address that answers, and nothing is told there`() = runBlocking<Unit> {
        val free = Address("127.0.0.1", ServerSocket(0).use { it.localPort })
        assertEquals(sshd.hostKey, SshKeys.fetchHostKey(listOf(free, sshd.address)))
        assertEquals(emptyList(), sshd.last().users.toList())
        assertFailsWith<IllegalStateException> { SshKeys.fetchHostKey(listOf(free)) }
    }

    @Test
    fun `a name is what the name server says, and nothing when it knows none or may not be asked`() = runBlocking<Unit> {
        fun ip(vararg b: Int) = InetAddress.getByAddress(ByteArray(b.size) { b[it].toByte() })
        assertEquals(listOf(Address("192.0.2.7"), Address("2001:db8:0:0:0:0:0:7")), lookUp("nas") { listOf(ip(192, 0, 2, 7), ip(32, 1, 13, 184, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7)) })
        assertEquals(emptyList(), lookUp("nas") { throw java.net.UnknownHostException(it) })
        assertEquals(emptyList(), lookUp("nas") { throw SecurityException("not this network") })
    }

    @Test
    fun `a name is asked for once at a time on each network, however often somebody gives up and asks anew`() = runBlocking<Unit> {
        // Nobody can end the wait for a name server that says nothing. Each time the phone's networks changed one more thread stayed behind in it.
        val asked = CopyOnWriteArrayList<String>()
        val answers = CountDownLatch(1)
        fun slow(network: String): (String) -> List<InetAddress> = { asked += network; answers.await(); listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 7))) }
        repeat(5) { withTimeoutOrNull(50) { lookUp("desk.example.net", "wifi", slow("wifi")) } }
        withTimeoutOrNull(50) { lookUp("desk.example.net", "mobile", slow("mobile")) }
        withTimeoutOrNull(50) { lookUp("nas.example.net", "wifi", slow("nas")) }
        assertEquals(listOf("wifi", "mobile", "nas"), asked)
        val waiting = async(Dispatchers.IO) { lookUp("Desk.Example.Net", "wifi", slow("wifi")) }
        delay(100)
        answers.countDown()
        assertEquals(listOf(Address("192.0.2.7")), waiting.await()) // whoever asks last hears what the first one began
        assertEquals(3, asked.size)
        assertEquals(listOf(Address("192.0.2.7")), lookUp("desk.example.net", "wifi", slow("wifi")))
        assertEquals(4, asked.size) // and what was said once is not kept
    }
}
