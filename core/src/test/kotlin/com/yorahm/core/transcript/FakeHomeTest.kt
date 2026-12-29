package com.yorahm.core.transcript

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The fake machine that the tests of the helpers run on ([FakeHome]). */
class FakeHomeTest {
    @Test
    fun `a helper that hangs fails its test in time, and is gone then`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        assertEquals(listOf("one", "two"), home.run("echo one; echo two", seconds = 5))
        // It hangs itself, or in something that it has started.
        for (hangs in listOf("echo one; echo $$ > ~/pid; exec sleep 60", "sleep 60 & echo one; echo $! > ~/pid; wait")) {
            val began = System.nanoTime()
            val said = assertFailsWith<AssertionError>(hangs) { home.run(hangs, seconds = 1) }.message.orEmpty()
            assertTrue("after 1 s" in said && "sleep 60" in said, said)
            assertTrue((System.nanoTime() - began) / 1e9 < 10, hangs)
            val left = ProcessHandle.of(File(home.dir, "pid").readText().trim().toLong())
            assertTrue(left.map { it.onExit().get(10, TimeUnit.SECONDS) != null }.orElse(true), "$hangs: it still runs")
        }
    }
}
