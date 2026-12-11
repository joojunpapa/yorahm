package com.yorahm.core.hc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HcCommandsTest {
    /** The jq filter inside a background command, run through the real jq when the machine has it. */
    private fun jq(includeWorking: Boolean, lines: List<String>): List<String>? {
        val filter = Regex("jq --unbuffered -c '(.*)' &").find(HcCommands.background(includeWorking))!!.groupValues[1]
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
    fun `every stream command ends with its stdin`() {
        for (c in listOf(HcCommands.full, HcCommands.background(true), HcCommands.background(false))) {
            assertTrue(c.endsWith("& cat >/dev/null; kill 0"), c)
            assertTrue(c.startsWith(HcCommands.HC), c)
        }
    }
}
