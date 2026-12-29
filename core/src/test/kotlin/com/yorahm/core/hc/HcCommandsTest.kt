package com.yorahm.core.hc

import com.yorahm.core.state.Lines
import com.yorahm.core.state.Lines.feed
import com.yorahm.core.state.Step
import com.yorahm.core.state.Step.Companion.heard
import com.yorahm.core.state.StreamState
import com.yorahm.core.state.alertsBetween
import com.yorahm.core.state.mergeSessions
import com.yorahm.core.transcript.FakeHome
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HcCommandsTest {
    /** The jq filter inside a background command, run through the real jq when the machine has it. */
    private fun jq(includeWorking: Boolean, lines: List<String>): List<String>? {
        val filter = HcCommands.background(includeWorking).substringAfter("jq --unbuffered -c '\\''").substringBefore("'\\''")
        val proc = runCatching { ProcessBuilder("jq", "-c", filter).redirectErrorStream(true).start() }.getOrNull() ?: return null
        proc.outputStream.bufferedWriter().use { w -> lines.forEach { w.write(it); w.newLine() } }
        return proc.inputStream.bufferedReader().readLines().also { proc.waitFor() }
    }

    private val sample = javaClass.getResource("/hc/desk-d61-lifecycle.jsonl")!!.readText().lines().filter { it.isNotBlank() } +
        """{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":9265}}"""

    private fun kinds(lines: List<String>) = lines.map(HcStreamParser::parse).map {
        when (it) {
            is HcMessage.Snapshot -> "snapshot"
            is HcMessage.Event -> it.change::class.simpleName + ((it.change as? TerminalChange.Status)?.status?.state?.let { s -> ":$s" } ?: "")
            else -> it::class.simpleName!!
        }
    }

    private val backgroundShell = javaClass.getResource("/hc/desk-d139-background-shell.jsonl")!!.readText().lines().filter { it.isNotBlank() }

    @Test
    fun `background keeps the snapshot, answers starting and stopping, waits for the person and lifecycle only (D53)`() {
        val out = jq(includeWorking = false, sample) ?: return // no jq on this machine: the live test covers it
        // blocked: the alert names the actual question at once instead of waiting for the turn (2026-12-02).
        // working with no msg = an answer starting (D139: tells two answers that end with background work apart).
        assertEquals(
            listOf("snapshot", "Created", "Status:working", "Status:blocked", "Turn", "Status:working", "Turn", "Finished", "Removed"),
            kinds(out),
        )
    }

    @Test
    fun `background keeps the list that hc sends after changes it has left out`() {
        val missed = """{"jsonrpc":"2.0","method":"missed","params":{"seq":9266,"terminals":[{"address":"t13","state":"live","status":{"state":"done"},"turn":2}]}}"""
        for (working in listOf(true, false)) assertEquals(listOf("snapshot"), kinds(jq(working, listOf(missed)) ?: return))
    }

    @Test
    fun `working notification adds the progress in between, nothing else (D15·D56)`() {
        val out = jq(includeWorking = true, backgroundShell) ?: return
        assertEquals(List(6) { "Status:working" } + "Turn", kinds(out))
    }

    @Test
    fun `background brings the answer's end while background work runs, without the working notification (D139)`() {
        val out = jq(includeWorking = false, backgroundShell) ?: return
        assertEquals(listOf("Status:working", "Status:working", "Status:working", "Status:working", "Turn"), kinds(out))
        val msgs = out.dropLast(1).map { ((HcStreamParser.parse(it) as HcMessage.Event).change as TerminalChange.Status).status?.msg }
        assertEquals(listOf(null, "1 shell still running", null, null), msgs)
    }

    @Test
    fun `with the app closed a day of real stops rings for the same ones (D264)`() {
        val steps = Step.of("/hc/desk-d264-stops.txt")
        for (working in listOf(true, false)) {
            val passed = (jq(working, steps.flatMap { it.lines }) ?: return).toSet()
            var stream = StreamState("desk", filtered = true).feed(Lines.snapshot(100, Lines.terminal("t1", null, turn = 0)))
            val heard = steps.heard { line ->
                val before = stream
                if (line in passed) stream = stream.feed(line)
                alertsBetween(mergeSessions(listOf(before)), mergeSessions(listOf(stream))).size
            }
            assertEquals(steps, heard, "with the sessions at work: $working")
        }
    }

    @Test
    fun `a stream ends when hc does, or was never there - and with its stdin, not before`() {
        if (!FakeHome.available) return
        val list = """{"channel":null,"seq":1,"terminals":[]}"""
        val jq = runCatching { ProcessBuilder("jq", "--version").start().waitFor() == 0 }.getOrDefault(false)
        for (command in listOfNotNull(HcCommands.full, HcCommands.background(true).takeIf { jq })) {
            // Stopped, updated or crashed, killed, not installed.
            for (hc in listOf("echo '$list'", "echo '$list'; exit 139", "echo '$list'; kill -9 $$", null)) {
                val stream = FakeHome().apply { hc?.let { program("hc", "#!/bin/sh\n$it\n") } }.start("exec 2>/dev/null; $command") // the shell's word on it is not for the test run
                try {
                    assertTrue(stream.waitFor(10, TimeUnit.SECONDS), "$hc: it stays open, and the app takes the machine for connected")
                    assertEquals(listOf(list).filter { hc != null }, stream.inputStream.bufferedReader().readLines(), "$hc")
                } finally {
                    stream.outputStream.close()
                }
            }
            val home = FakeHome().apply { program("hc", "#!/bin/sh\necho $$ > ~/pid\necho '$list'\nexec sleep 60\n") }
            val stream = home.start(command)
            assertEquals(list, stream.inputStream.bufferedReader().readLine())
            assertFalse(stream.waitFor(1, TimeUnit.SECONDS), "as long as hc is there")
            stream.outputStream.close()
            assertTrue(stream.waitFor(10, TimeUnit.SECONDS), "the phone has closed it")
            val hc = ProcessHandle.of(File(home.dir, "pid").readText().trim().toLong())
            assertTrue(hc.map { it.onExit().get(10, TimeUnit.SECONDS) != null }.orElse(true), "and nothing goes on")
        }
    }
}
