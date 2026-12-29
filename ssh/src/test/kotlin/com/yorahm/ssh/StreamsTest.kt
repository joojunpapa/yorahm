package com.yorahm.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/** Several streams over one connection: whatever becomes of one of them, the connection and the others go on (case 39 of the session contract). */
class StreamsTest {
    private val sshd = MemorySshd()
    private val credentials = SshCredentials(SshKeys.generate("test").privateOpenSsh)

    @AfterTest
    fun end() = sshd.close()

    private suspend fun connected(pace: Pace = Pace(endMs = 50, lullMs = 500, byeMs = 300)) = SshjConnector(pace).connect(sshd.host(), credentials, 300)

    /** A stream that somebody listens to: what it has said so far, and how it ended. */
    private inner class Heard(scope: CoroutineScope, c: SshConnection, val command: String, take: suspend () -> Unit = {}) {
        val lines = CopyOnWriteArrayList<String>()
        val end = CompletableDeferred<Throwable?>()
        val job: Job = scope.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            end.complete(runCatching { c.lines(command).collect { lines += it; take() } }.exceptionOrNull())
        }
    }

    private suspend fun until(what: String, limitMs: Long = 5_000, done: () -> Boolean) {
        var left = limitMs / 10
        while (!done() && left-- > 0) delay(10)
        assertTrue(done(), what)
    }

    private suspend fun Heard.begun() = also { until("$command runs") { command in sshd.last().commands } }

    @Test
    fun `one hangs, ends, is cut off in the middle of a line, is refused or will not end, and the other goes on`() = runBlocking<Unit> {
        connected().use { c ->
            val beside = Heard(this, c, "beside").begun()
            var said = 0
            suspend fun goesOn(after: String) {
                sshd.last().tell("beside", "line ${++said}\n")
                until("$after: the other one goes on") { beside.lines.size == said }
                assertEquals("usable\n", c.exec("echo usable"), after)
                until("$after: only the other one has a channel") { sshd.last().open == 1 }
            }
            goesOn("at first")

            val hangs = Heard(this, c, "hangs").begun()
            sshd.last().tell("hangs", "one\n{\"session\":{\"addr")
            until("the whole line is there") { hangs.lines.size == 1 }
            sshd.last().tell("beside", "line ${++said}\n")
            until("the other one goes on beside it") { beside.lines.size == said }
            hangs.job.cancelAndJoin()
            goesOn("hangs")
            assertEquals(listOf("one"), hangs.lines)

            val ends = Heard(this, c, "ends").begun()
            sshd.last().over("ends")
            assertEquals(null, ends.end.await(), "no error: its command was over")
            goesOn("ends")

            val cut = Heard(this, c, "cut").begun()
            sshd.last().tell("cut", "whole\n{\"session\":{\"addr"); sshd.last().over("cut")
            assertEquals(null, cut.end.await())
            assertEquals(listOf("whole"), cut.lines)
            goesOn("cut")

            assertTrue(Heard(this, c, "refused").end.await() != null)
            goesOn("refused")

            Heard(this, c, "deaf stream").begun().job.cancelAndJoin()
            goesOn("deaf")
            assertTrue(!beside.job.isCompleted && sshd.connections.size == 1)
            beside.job.cancelAndJoin()
        }
    }

    @Test
    fun `one that nobody listens to any more is over at once on the machine too, and does not wait for its channel to be closed`() = runBlocking<Unit> {
        connected(Pace()).use { c ->
            val beside = Heard(this, c, "beside").begun()
            Heard(this, c, "given up").begun().job.cancelAndJoin()
            until("its command has ended", limitMs = 2_000) { sshd.last().open == 1 } // it would be closed after half a minute
            beside.job.cancelAndJoin()
        }
    }

    @Test
    fun `a command that the machine refuses costs no channel, however often it is tried`() = runBlocking<Unit> {
        connected().use { c ->
            sshd.last().mostChannels = 2
            val beside = Heard(this, c, "beside").begun()
            repeat(5) { assertTrue(Heard(this, c, "refused").end.await() != null) }
            assertEquals("usable\n", c.exec("echo usable"))
            // And one too many: it fails, and there is room again as soon as another one has gone.
            val second = Heard(this, c, "second").begun()
            assertFails { c.exec("echo no room") }
            second.job.cancelAndJoin()
            until("its channel is free") { sshd.last().open == 1 }
            assertEquals("room\n", c.exec("echo room"))
            beside.job.cancelAndJoin()
        }
    }

    @Test
    fun `what is not taken in stays on the machine, and the other one does not wait for it`() = runBlocking<Unit> {
        connected().use { c ->
            val gate = CompletableDeferred<Unit>()
            val slow = Heard(this, c, "flood 40 1000000") { gate.await() }
            val beside = Heard(this, c, "beside").begun()
            until("the first line is there") { slow.lines.size == 1 }
            repeat(50) { delay(10); sshd.last().tell("beside", "line $it\n") }
            until("the other one has them all") { beside.lines.size == 50 }
            assertTrue(sshd.last().flooded.get() < 10_000_000, "${sshd.last().flooded} bytes for one line that was taken in")
            gate.complete(Unit)
            withTimeout(20_000) { assertEquals(null, slow.end.await()) }
            assertEquals(List(40) { 1_000_000 }, slow.lines.map { it.length })
            beside.job.cancelAndJoin()
        }
    }
}
