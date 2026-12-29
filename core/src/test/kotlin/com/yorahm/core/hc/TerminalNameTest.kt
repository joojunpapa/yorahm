package com.yorahm.core.hc

import com.yorahm.core.state.usableAddress
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.system.TestSystems
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.transcript.TranscriptCommands
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** One rule for a terminal's name ([TerminalName]): a command that refused a session of the list would stop the app. */
class TerminalNameTest {
    @Test
    fun `the letter in front of a name says whose it is, and hc's have none`() {
        val names = mapOf("h.term_66346a82108602" to "h", "y.k3f9x2ab" to "y", "t5" to "", "t1m" to "", "t" to "", "term.h" to "", "" to "")
        assertEquals(names, names.mapValues { TerminalName.letterOf(it.key) })
        assertEquals("", HcSystem.letter)
    }

    private fun commands(systems: SessionSystems): Map<String, (String) -> String> = mapOf(
        "actions" to { ActionCommands(systems).look(it) },
        "Claude Code, find" to { TranscriptCommands(systems).resolve(it) }, "Claude Code, last" to { TranscriptCommands(systems).last(it) },
        "Codex, page" to { CodexTranscript(systems).page(it, null, -1) }, "Codex, usage" to { CodexTranscript(systems).accountUsage(listOf(it)) },
        "Antigravity, page" to { AgyTranscript(systems).page(it, null, -1) }, "Antigravity, usage" to { AgyTranscript(systems).accountUsage(listOf(it)) },
    )

    @Test
    fun `what the list lets in every command takes, and nothing else`() {
        val names = listOf("t5", "t1m", "7", "a_b-c.d", "s.term_64531f0ab12c01", "a".repeat(32)).associateWith { true } +
            listOf("", "a".repeat(33), "T5", "-t5", ".t5", "_t5", "w1:p1", "t5 x", "t5;reboot", "t5\n", "t5'", "\$HOME", "server/t5").associateWith { false }
        for ((name, fits) in names) {
            assertEquals(fits, usableAddress("desk/$name"), "the list: $name")
            for ((command, of) in commands(TestSystems.all)) assertEquals(fits, runCatching { of(name) }.isSuccess, "$command: $name")
        }
        // Of a system that the phone does not know nothing comes into its list either (StreamState).
        for ((command, of) in commands(SessionSystems.KNOWN)) assertFailsWith<IllegalArgumentException>(command) { of("s.term_64531f0ab12c01") }
    }
}
