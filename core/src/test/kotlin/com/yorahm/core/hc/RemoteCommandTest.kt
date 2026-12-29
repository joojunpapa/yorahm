package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Commands that go on: what a change of networks leaves of them on a machine, and how a new one ends it. */
class RemoteCommandTest {
    private val mark = "yorahm-0b5c2d1e-1111-4222-8333-${ProcessHandle.current().pid()}"
    private val other = mark.replace("1111", "2222")
    private val home = FakeHome()
    private val begun = mutableListOf<Process>()

    @AfterTest
    fun tidy() = begun.forEach { p -> p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() }

    /** As sshd starts it: a session and a group of its own, and its stdin stays open while nobody says that the phone has gone. */
    private fun start(command: String): Process = home.start(command).also { begun += it; assertEquals("here", it.inputStream.bufferedReader().readLine()) }
    private fun stream(says: String = "echo here; exec sleep 60") = RemoteCommand.untilStdinCloses(says)
    private fun Process.ends() = waitFor(10, TimeUnit.SECONDS)
    private fun laterThan(tick: Long = 30) = Thread.sleep(tick) // the system tells ages by the hundredth of a second

    @Test
    fun `a new stream ends the older ones with its mark, whole, and nothing else`() {
        if (!FakeHome.available) return
        val left = List(3) { start(RemoteCommand.newest(mark, stream())).also { laterThan() } }
        assertTrue(left[0].ends() && left[1].ends()) // each by the one after it
        val inside = left[2].descendants().toList()
        assertTrue(inside.size >= 2, "$inside")
        val others = listOf(
            RemoteCommand.newest(other, stream()), // another phone's
            stream(), // one without a mark
            RemoteCommand.newest("$mark-more", stream()),
            // The mark in other places: somebody looks for it, passes it on, or has it in a longer command.
            "echo here; exec python3 -c 'import time; time.sleep(60)' $mark",
            "echo here; exec sh -c 'sleep 60; :' x $mark",
            "echo here; exec sh -c 'sleep 60; : $mark'",
            "echo here; exec bash -c 'sleep 60; :' $mark",
        ).map(::start)
        // The very same, but not what sshd started: its group belongs to somebody else.
        val within = start("sh -c 'echo here; sleep 60; :' $mark & wait")
        laterThan()
        val new = start(RemoteCommand.newest(mark, stream()))
        assertTrue(left[2].ends())
        assertTrue(inside.all { it.onExit().get(10, TimeUnit.SECONDS) != null })
        Thread.sleep(300)
        assertEquals(others, others.filter { it.isAlive })
        assertTrue(new.isAlive && within.isAlive && within.children().toList().isNotEmpty())
    }

    @Test
    fun `the older one of two that begin together never ends the newer one`() {
        if (!FakeHome.available) return
        // Its Python comes to look late, on a busy machine.
        val slow = RemoteCommand.newest(mark, stream()).replaceFirst("python3 ", "sh -c 'sleep 0.5; exec \"$@\"' x python3 ")
        val older = start(slow).also { laterThan() }
        val newer = start(slow)
        assertTrue(older.ends())
        assertFalse(newer.waitFor(1, TimeUnit.SECONDS))
    }

    @Test
    fun `it is the same command otherwise - its lines, its end, and that of its stdin`() {
        if (!FakeHome.available) return
        val said = home.start(RemoteCommand.newest(mark, RemoteCommand.untilStdinCloses("echo 'one \"two\"'; echo '${'$'}HOME'"))).also { begun += it }
        assertEquals(listOf("one \"two\"", "${'$'}HOME"), said.inputStream.bufferedReader().readLines())
        assertTrue(said.ends(), "its command is over")
        val open = start(RemoteCommand.newest(mark, stream()))
        assertFalse(open.waitFor(500, TimeUnit.MILLISECONDS))
        open.outputStream.close()
        assertTrue(open.ends(), "the phone has closed it")
        // No Python there: nothing is ended, and the stream is there all the same.
        val without = RemoteCommand.newest(mark, stream()).replaceFirst("python3 ", "no-such-python ")
        assertTrue(start("exec 2>/dev/null; $without").isAlive) // the shell's word on it is not for the test run
    }

    @Test
    fun `a mark is one word for every shell`() {
        for (bad in listOf("", "short", "two words", "a;reboot-now", "$(reboot-now)", "it's-one-word", "x".repeat(141))) assertFailsWith<IllegalArgumentException>(bad) { RemoteCommand.newest(bad, "true") }
    }
}
