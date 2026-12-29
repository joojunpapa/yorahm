package com.yorahm.ssh

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.SSHClient
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/**
 * When a machine is given up, and when it is not (D85·D86). Everything here goes faster than on the phone: the "second" of the keepalive
 * lasts 200 ms, the check 800, and a stream that ends waits 400, or 3000 after the last sign of life.
 */
class LifeSignsTest {
    private val sshd = MemorySshd()
    private val credentials = SshCredentials(SshKeys.generate("test").privateOpenSsh)
    private val pace = Pace(reachMs = 5_000, logInMs = 5_000, checkMs = 800, strayMs = 200, endMs = 400, lullMs = 3_000, byeMs = 300, secondMs = 200)

    @AfterTest
    fun end() = sshd.close()

    private suspend fun connected(keepAliveSec: Int = 1, at: Pace = pace) = SshjConnector(at).connect(sshd.host(), credentials, keepAliveSec)

    private suspend fun ms(work: suspend () -> Unit): Long = System.nanoTime().let { from -> work(); (System.nanoTime() - from) / 1_000_000 }

    /** How long it takes until the connection is over; at most ten seconds. */
    private suspend fun over(c: MemorySshd.Connection): Long = ms { var left = 1_000; while (!c.ended && left-- > 0) delay(10); assertTrue(c.ended, "still connected") }

    private fun asked() = sshd.last().times("keepalive@openssh.com")

    @Test
    fun `it is asked at the interval, and an unknown request is an answer`() = runBlocking<Unit> {
        connected().use { c ->
            delay(2_100)
            assertTrue(asked() in 6..11, "asked ${asked()} times in 2.1 s, once every 0.2 s")
            assertEquals("yes\n", c.exec("echo yes"))
        }
    }

    @Test
    fun `the interval changes on the live connection, and nothing is asked with 0`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            delay(500)
            assertEquals(0, asked())
            c.setKeepAlive(1)
            delay(1_100)
            assertTrue(asked() in 2..6, "asked ${asked()} times")
            c.setKeepAlive(0)
            delay(300)
            val before = asked()
            sshd.last().silent = true // Android holds the app's traffic back: the silence says nothing about the machine
            delay(2_500)
            assertEquals(before, asked())
            assertTrue(!sshd.last().ended)
            sshd.last().silent = false
            assertTrue(c.alive(5_000))
        }
    }

    @Test
    fun `a machine that falls silent is given up after three lost rounds and one last question`() = runBlocking<Unit> {
        connected().use { c ->
            delay(300)
            sshd.last().silent = true
            val waiting = launch(Dispatchers.IO) { runCatching { c.exec("stream") } }
            val took = over(sshd.last())
            assertTrue(took in 1_300..4_000, "given up after $took ms") // 3 × 200, up to 200 before the first, and 800 for the last
            waiting.join() // whoever waited on it hears of it
        }
    }

    @Test
    fun `whoever waits for the end hears of it, though nothing runs on the connection`() = runBlocking<Unit> {
        val ends = mapOf<String, suspend (SshConnection) -> Unit>(
            "the machine has ended it" to { sshd.last().drop() },
            "the machine is silent" to { sshd.last().silent = true },
            "we have closed it" to { it.close() },
        )
        for ((how, end) in ends) connected().use { c ->
            val waiting = launch(Dispatchers.IO) { c.ended() }
            delay(1_200)
            assertTrue(waiting.isActive, "$how: not before it is over")
            end(c)
            val took = ms { withTimeoutOrNull(5_000) { waiting.join() } }
            assertTrue(!waiting.isActive, "$how: still waiting after $took ms")
            assertTrue(ms { withTimeoutOrNull(5_000) { c.ended() } } < 500, "$how: and at once when it is asked afterwards")
        }
        // It was over before anybody could listen for that.
        assertTrue(ms { withTimeoutOrNull(5_000) { SshjConnection(SSHClient(), Line(), 0, pace).ended() } } < 2_000)
    }

    @Test
    fun `one that dies in the middle of an upload is given up all the same, and closing takes no longer than a goodbye`() = runBlocking<Unit> {
        val (ssh, line) = keyExchange(sshd.address, Anyone, 5_000)
        ssh.authPublickey("me", ssh.loadKeys(credentials.privateKey, null, null))
        val c = SshjConnection(ssh, line, 1, pace)
        val upload = ssh.startSession().exec("sink").outputStream
        sshd.last().stalled = true
        sshd.last().silent = true
        val stuck = thread(isDaemon = true) { try { while (true) { upload.write(ByteArray(32_768)); upload.flush() } } catch (_: IOException) {} }
        val took = ms { while (ssh.transport.isRunning) delay(10) } // seen from here: that machine sees nothing any more
        assertTrue(took < 5_000, "given up after $took ms")
        stuck.join(2_000)
        assertTrue(!stuck.isAlive)
        c.close()
    }

    @Test
    fun `closing does not wait for an upload that no longer moves`() = runBlocking<Unit> {
        val (ssh, line) = keyExchange(sshd.address, Anyone, 5_000)
        ssh.authPublickey("me", ssh.loadKeys(credentials.privateKey, null, null))
        val c = SshjConnection(ssh, line, 300, pace)
        val upload = ssh.startSession().exec("sink").outputStream
        sshd.last().stalled = true
        thread(isDaemon = true) { try { while (true) { upload.write(ByteArray(32_768)); upload.flush() } } catch (_: IOException) {} }
        delay(1_000)
        val took = ms { c.close() }
        assertTrue(took < 1_500, "closed after $took ms")
    }

    @Test
    fun `the check ends on time - a silent machine is closed, one that answers is kept`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            assertTrue(ms { assertTrue(c.alive(5_000)) } < 1_000)
            sshd.last().silent = true
            val took = ms { assertTrue(!c.alive(1_000)) }
            assertTrue(took in 950..2_000, "took $took ms")
            over(sshd.last())
            assertFails { c.exec("echo gone") }
        }
    }

    @Test
    fun `a file on a slow way is a sign of life, though every answer waits behind it`() = runBlocking<Unit> {
        connected().use { c ->
            sshd.last().bytesPerSec = 40_000
            val file = async(Dispatchers.IO) { c.exec("pour 120000") } // three seconds, longer than the check and three rounds take
            delay(300)
            assertTrue(c.alive(pace.checkMs))
            assertEquals(120_000, file.await().length)
            assertTrue(!sshd.last().ended)
        }
    }

    @Test
    fun `what was still on its way when it was asked is no sign of life`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            sshd.last().bytesPerSec = 10_000
            launch(Dispatchers.IO) { runCatching { c.exec("pour 100000") } } // a piece every tenth of a second, and the answer behind all of them
            delay(350)
            launch(Dispatchers.IO) { delay(120); sshd.last().silent = true } // the network goes just as it is asked: one piece more arrives
            val took = ms { assertTrue(!c.alive(pace.checkMs)) }
            assertTrue(took in 750..2_000, "took $took ms")
            over(sshd.last())
        }
    }

    @Test
    fun `a stream that ends leaves the file on the same connection alone, and the caller waits for neither`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            val stream = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines("stream").collect {} }
            while ("stream" !in sshd.last().commands) delay(10)
            sshd.last().bytesPerSec = 40_000
            val file = async(Dispatchers.IO) { c.exec("pour 100000") }
            delay(300)
            assertTrue(ms { stream.cancelAndJoin() } < 300)
            assertEquals(100_000, file.await().length)
            sshd.last().bytesPerSec = Int.MAX_VALUE
            assertEquals("usable\n", c.exec("echo usable"))
        }
    }

    @Test
    fun `a file that stands still for a moment survives the end of a stream`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            val stream = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines("stream").collect {} }
            while ("stream" !in sshd.last().commands) delay(10)
            sshd.last().bytesPerSec = 100_000
            val file = async(Dispatchers.IO) { c.exec("pour 50000") }
            delay(200)
            sshd.last().bytesPerSec = 1_000 // the next piece takes a second
            delay(50)
            sshd.last().bytesPerSec = 100_000
            stream.cancelAndJoin()
            assertEquals(50_000, file.await().length)
            assertTrue(!sshd.last().ended)
        }
    }

    @Test
    fun `a stream that ends on a connection long silent takes the connection along`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            val stream = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines("stream").collect {} }
            while ("stream" !in sshd.last().commands) delay(10)
            sshd.last().silent = true
            delay(3_000)
            stream.cancelAndJoin()
            val took = over(sshd.last())
            assertTrue(took in 350..2_000, "closed after $took ms")
        }
    }

    @Test
    fun `a stream that ends while the phone has no network costs the connection nothing, and is looked at when there is one again`() = runBlocking<Unit> {
        // In a lift, with a VPN on, the connection lives. Whoever leaves a conversation there ends its stream, and the silence that followed took the photo along
        // that was on its way over the same connection.
        for (back in listOf(true, false)) connected(keepAliveSec = 300).use { c ->
            val stream = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines("stream").collect {} }
            while ("stream" !in sshd.last().commands) delay(10)
            c.setReachable(false)
            sshd.last().silent = true
            stream.cancelAndJoin()
            delay(4_000) // longer than any stream that ends waits for a sign of life
            assertTrue(!sshd.last().ended)
            if (back) {
                sshd.last().silent = false
                c.setReachable(true)
                delay(1_500)
                assertEquals("still here\n", c.exec("echo still here"))
            } else {
                c.setReachable(true) // it is not there any more: now that counts
                val took = over(sshd.last())
                assertTrue(took in 5_500..8_000, "closed after $took ms") // for as long again as it has been silent, and two seconds: TCP needs a while to begin again
            }
        }
    }

    @Test
    fun `Android says some seconds late that the network has gone - the stream that ends meanwhile costs the connection nothing`() = runBlocking<Unit> {
        connected(keepAliveSec = 300).use { c ->
            val stream = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines("stream").collect {} }
            while ("stream" !in sshd.last().commands) delay(10)
            sshd.last().silent = true
            stream.cancelAndJoin()
            delay(1_000)
            c.setReachable(false)
            delay(4_000)
            assertTrue(!sshd.last().ended)
            sshd.last().silent = false
            c.setReachable(true)
            delay(1_000)
            assertEquals("still here\n", c.exec("echo still here"))
        }
    }

    @Test
    fun `how long a machine may be silent goes by how long it has been`() = runBlocking<Unit> {
        connected(keepAliveSec = 0).use { c ->
            assertEquals("yes\n", c.exec("echo yes"))
            assertTrue(c.quietMs < 500, "${c.quietMs}")
            delay(1_200)
            assertTrue(c.quietMs in 1_100..3_000, "${c.quietMs}")
            assertTrue(c.patienceMs(500) in 3_100..5_000)
            assertEquals(10_000, c.patienceMs(10_000))
        }
    }

    @Test
    fun `a command that does not end loses its channel, not the connection`() = runBlocking<Unit> {
        connected(keepAliveSec = 300, at = pace.copy(endMs = 50)).use { c ->
            val stream = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.lines("deaf stream").collect {} }
            while ("deaf stream" !in sshd.last().commands) delay(10)
            stream.cancelAndJoin()
            delay(1_500)
            assertEquals("usable\n", c.exec("echo usable"))
            assertTrue(!sshd.last().ended)
        }
    }

    @Test
    fun `a question that waited for its turn takes nobody's answer away`() = runBlocking<Unit> {
        // Behind an upload that stood still the keepalive's question was stuck. The check that began meanwhile asked nothing, did not count that one's answer as
        // it came in the first moment, and cut off a machine that was there.
        val turn = java.util.concurrent.Semaphore(0)
        val line = Line()
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Default)
        val signs = LifeSigns(scope, line, running = { true }, everyMs = 0, checkMs = 800, strayMs = 400, ask = {
            turn.acquire()
            line.counted("x".byteInputStream()).read() // it answers at once
            val at = System.nanoTime();
            { System.nanoTime() > at }
        })
        val first = async(Dispatchers.IO) { signs.alive(5_000) }
        delay(100)
        val second = async(Dispatchers.IO) { signs.alive(1_500) }
        delay(100)
        turn.release(1) // the way is free again, for the first question; and for the next one a moment later
        delay(100)
        turn.release(10)
        assertTrue(first.await())
        assertTrue(second.await())
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    private object Anyone : net.schmizz.sshj.transport.verification.HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: java.security.PublicKey) = true
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
    }
}
