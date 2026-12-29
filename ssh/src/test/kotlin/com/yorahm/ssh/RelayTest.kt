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
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** One machine through another (D180): the real relay between two servers in memory, of which the phone dials only the first. */
class RelayTest {
    private val server = MemorySshd()
    private val desk = MemorySshd()
    private val credentials = SshCredentials(SshKeys.generate("test").privateOpenSsh)
    private val pace = Pace(reachMs = 5_000, logInMs = 5_000, checkMs = 800, strayMs = 200, endMs = 400, lullMs = 3_000, byeMs = 300, secondMs = 200)

    @AfterTest
    fun end() { server.close(); desk.close(); server.processes.forEach { it.destroyForcibly() } }

    private suspend fun middle(at: Pace = pace) = SshjConnector(at).connect(server.host("server"), credentials, 0)
    private suspend fun through(at: Pace = pace, keepAliveSec: Int = 300) = middle(at).reach(desk.host(), desk.address).logIn(credentials, keepAliveSec)
    private suspend fun why(work: suspend () -> Any): Why = assertFailsWith<SshFailure> { work() }.why

    private suspend fun ms(work: suspend () -> Unit): Long = System.nanoTime().let { from -> work(); (System.nanoTime() - from) / 1_000_000 }
    private suspend fun until(what: String, yes: () -> Boolean) { var left = 1_000; while (!yes() && left-- > 0) delay(10); assertTrue(yes(), what) }
    private suspend fun relayEnds() = until("a relay stays behind") { server.processes.none { it.isAlive } }

    @Test
    fun `the machine is known by its own key, and everything goes as over a socket`() = runBlocking<Unit> {
        through().use { c ->
            assertEquals("hello there\n", c.exec("echo hello there"))
            val first = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { assertEquals("one", c.lines("stream").first()) }
            while ("stream" !in desk.last().commands) delay(10)
            desk.last().say("one")
            first.join()
            assertEquals(1_000_000, c.exec("pour 1000000").length)
            assertEquals("still here\n", c.exec("echo still here"))
        }
        assertEquals(listOf("me"), desk.last().users.distinct())
    }

    @Test
    fun `the machine in the middle is told where to, and after that nothing that it could read`() = runBlocking<Unit> {
        val target = desk.host().copy(user = "somebody-inside")
        middle().reach(target, desk.address).logIn(credentials, 300).use { assertEquals("a secret\n", it.exec("echo a secret")) }
        val said = String(server.passed.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(said.startsWith("${desk.address.host} ${desk.address.port} "), said.take(60))
        assertTrue("SSH-2.0-memory" in said) // it does see that this is SSH
        for (inside in listOf("somebody-inside", "secret", "ssh-connection")) assertTrue(inside !in said, inside)
        // Where to is not among the arguments, which anybody with a login there can list.
        val command = server.last().commands.single()
        assertTrue(command.startsWith("python3 -I -c ") && "${desk.address.port}" !in command)
    }

    @Test
    fun `another machine at that address is not the one, whoever leads there, and is told nothing`() = runBlocking<Unit> {
        val stranger = MemorySshd()
        stranger.use {
            middle().use { c ->
                assertEquals(Why.OTHER_KEY, why { c.reach(desk.host(), stranger.address) })
                assertEquals(Why.OTHER_KEY, why { c.reach(desk.host(), server.address) }) // the one in the middle is not it either
                assertEquals(emptyList(), stranger.last().users.toList())
                relayEnds()
                // It is still good for the next address.
                c.reach(desk.host(), desk.address).logIn(credentials, 300).use { assertEquals("in\n", it.exec("echo in")) }
            }
        }
    }

    @Test
    fun `a no to the login is that machine's no, and costs the way to it nothing`() = runBlocking<Unit> {
        middle().use { c ->
            desk.refuses = true
            assertEquals(Why.REFUSED, why { c.reach(desk.host(), desk.address).logIn(credentials, 300) })
            desk.refuses = false
            c.reach(desk.host(), desk.address).logIn(credentials, 300).use { assertEquals("in\n", it.exec("echo in")) }
        }
    }

    @Test
    fun `nobody there, somebody who says nothing, no relay at all - no answer, and soon`() = runBlocking<Unit> {
        middle(pace.copy(reachMs = 1_500)).use { c ->
            val free = Address("127.0.0.1", ServerSocket(0).use { it.localPort })
            assertTrue(ms { assertEquals(Why.NO_ANSWER, why { c.reach(desk.host(), free) }) } < 1_400)
            assertEquals(Why.NO_ANSWER, why { c.reach(desk.host(), Address("no-such-machine.invalid", 22)) })
            ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { quiet ->
                assertTrue(ms { assertEquals(Why.NO_ANSWER, why { c.reach(desk.host(), Address("127.0.0.1", quiet.localPort)) }) } in 1_400..4_000)
            }
            server.shell = "exit 127 #" // no Python there
            assertTrue(ms { assertEquals(Why.NO_ANSWER, why { c.reach(desk.host(), desk.address) }) } < 1_400)
            server.shell = "printf 'Welcome to this machine\\nno end of line'; "
            c.reach(desk.host(), desk.address).logIn(credentials, 300).use { assertEquals("in\n", it.exec("echo in")) }
        }
        relayEnds()
    }

    @Test
    fun `an attempt that is given up returns at once, and its relay ends while the way stays`() = runBlocking<Unit> {
        middle().use { c ->
            ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { quiet ->
                val attempt = launch(Dispatchers.IO) { c.reach(desk.host(), Address("127.0.0.1", quiet.localPort)) }
                until("no relay") { server.processes.isNotEmpty() }
                delay(300)
                assertTrue(ms { attempt.cancelAndJoin() } < 500)
                relayEnds()
            }
            c.reach(desk.host(), desk.address).close()
            relayEnds()
            assertEquals(emptyList(), desk.last().users.toList())
            assertEquals("here\n", c.exec("echo here"))
            // Also when the machine in the middle does not answer any more.
            val dead = c.reach(desk.host(), desk.address)
            server.last().silent = true
            assertTrue(ms { dead.close() } < 500)
        }
    }

    @Test
    fun `what still comes for an attempt that is over does not take the way there along`() = runBlocking<Unit> {
        middle().use { c ->
            ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { chatty ->
                // No SSH after its first line, and a megabyte of it: less than sshj takes in unread, since the server here does not ask how much that is.
                val talk = launch(Dispatchers.IO) {
                    runCatching { chatty.accept().use { s -> s.getOutputStream().write("SSH-2.0-chatty\r\n".toByteArray() + ByteArray(1_000_000) { 'x'.code.toByte() }); s.getInputStream().readAllBytes() } }
                }
                assertEquals(Why.NO_ANSWER, why { c.reach(desk.host(), Address("127.0.0.1", chatty.localPort)) })
                relayEnds()
                talk.join()
            }
            c.reach(desk.host(), desk.address).logIn(credentials, 300).use { assertEquals("in\n", it.exec("echo in")) }
        }
    }

    @Test
    fun `closing it ends the relay and the connection that it led through`() = runBlocking<Unit> {
        through().close()
        relayEnds()
        until("the way there is still open") { server.last().ended && desk.last().ended }
    }

    @Test
    fun `the machine ends the connection - nothing stays open on the way either`() = runBlocking<Unit> {
        through().use { c ->
            val waiting = async(Dispatchers.IO) { runCatching { c.exec("stream") } }
            while ("stream" !in desk.last().commands) delay(10)
            desk.last().drop()
            waiting.await()
            relayEnds()
        }
        until("the way there is still open") { server.last().ended }
    }

    @Test
    fun `a machine that falls silent behind the other one is given up as any, and so is one behind a way that is dead`() = runBlocking<Unit> {
        for (silent in listOf(desk, server)) {
            through(keepAliveSec = 1).use { c ->
                delay(500)
                assertTrue(desk.last().times("keepalive@openssh.com") > 0, "it is not asked")
                assertEquals(0, server.last().times("keepalive@openssh.com"), "one question is enough")
                silent.last().silent = true
                val waiting = async(Dispatchers.IO) { runCatching { c.exec("stream") } }
                assertTrue(ms { waiting.await() } in 1_000..4_500)
            }
        }
    }

    @Test
    fun `a way that dies in the middle of an upload is given up all the same, and whoever writes hears of it`() = runBlocking<Unit> {
        // As reach and logIn put it together, but with the library in hand: what goes up has to fill every buffer on the way.
        val (outer, way) = keyExchange(server.address, Anyone, 5_000)
        outer.authPublickey("me", outer.loadKeys(credentials.privateKey, null, null))
        val (inner, inside) = keyExchange(Anyone, 5_000) { ssh, over -> Relay.start(outer, desk.address, over, 300).let { (from, to) -> ssh.connectVia(from, to) } }
        inner.authPublickey("me", inner.loadKeys(credentials.privateKey, null, null))
        inside.endsWith(way::cut)
        val c = SshjConnection(inner, inside, 1, pace)
        val upload = inner.startSession().exec("sink").outputStream
        server.last().stalled = true
        server.last().silent = true
        val stuck = thread(isDaemon = true) { try { while (true) { upload.write(ByteArray(32_768)); upload.flush() } } catch (_: IOException) {} }
        assertTrue(ms { while (inner.transport.isRunning) delay(10) } < 5_000)
        stuck.join(2_000)
        assertTrue(!stuck.isAlive)
        assertTrue(ms { c.close() } < 1_500)
    }

    @Test
    fun `the check of a way that has gone silent ends on time`() = runBlocking<Unit> {
        through().use { c ->
            assertTrue(ms { assertTrue(c.alive(5_000)) } < 1_000)
            server.last().silent = true
            assertTrue(ms { assertTrue(!c.alive(1_000)) } in 950..2_000)
            assertFails { c.exec("echo gone") }
        }
    }

    @Test
    fun `a file on a slow way is a sign of life here as well`() = runBlocking<Unit> {
        through(keepAliveSec = 1).use { c ->
            desk.last().bytesPerSec = 40_000
            val file = async(Dispatchers.IO) { c.exec("pour 120000") }
            delay(300)
            assertTrue(c.alive(pace.checkMs))
            assertEquals(120_000, file.await().length)
        }
    }

    @Test
    fun `the phone is gone without a word - the relay waits for five of its questions and ends`() = runBlocking<Unit> {
        // Two seconds, so that a busy PC does not make a phone of ours seem to have gone.
        through(pace.copy(relaySec = 2)).use {
            assertTrue(server.processes.single().waitFor(6, TimeUnit.SECONDS))
        }
        // One that asks keeps it.
        through(pace.copy(relaySec = 2), keepAliveSec = 1).use { c ->
            delay(3_500)
            assertTrue(server.processes.last().isAlive)
            assertEquals("here\n", c.exec("echo here"))
        }
    }

    @Test
    fun `a connection that leads nowhere else says so`() = runBlocking<Unit> {
        val plain = object : SshConnection {
            override suspend fun exec(command: String) = ""
            override suspend fun exec(command: String, input: ByteArray) = ""
            override fun lines(command: String) = throw IOException()
            override suspend fun upload(remotePath: String, input: java.io.InputStream) = ""
            override suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long) = 0L
            override suspend fun size(remotePath: String) = 0L
            override suspend fun readRange(remotePath: String, offset: Long, length: Int) = ByteArray(0)
            override fun setKeepAlive(sec: Int) {}
            override fun close() {}
        }
        assertEquals(Why.NO_ANSWER, why { plain.reach(desk.host(), desk.address) })
    }

    private object Anyone : net.schmizz.sshj.transport.verification.HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: java.security.PublicKey) = true
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
    }
}
