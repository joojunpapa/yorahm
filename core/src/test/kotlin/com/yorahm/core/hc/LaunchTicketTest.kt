package com.yorahm.core.hc

import com.yorahm.core.hc.LaunchTicket.Program
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LaunchTicketTest {
    private val day = 24 * 60 * 60 * 1_000L
    private val number = "0123456789abcdef0123456789abcdef"

    @Test
    fun `a start is followed for Codex and Antigravity, by the command as it was typed`() {
        for ((command, program) in listOf(
            "codex" to Program.CODEX, "codex --no-daemon --model gpt-6" to Program.CODEX, "codex\t-c x=1" to Program.CODEX, "agy" to Program.AGY, "agy --mode plan" to Program.AGY,
        )) {
            val launch = LaunchTicket.of(command, nowMs = 7)!!
            assertEquals(LaunchTicket(program, command, launch.ticket, 7), launch)
            assertTrue(Regex("[a-f0-9]{32}").matches(launch.ticket), "as launch.py wants it: ${launch.ticket}")
            assertNotEquals(launch.ticket, LaunchTicket.of(command, nowMs = 7)!!.ticket, "of two starts of the same thing each has its own")
        }
        val others = listOf("claude", "claude-sp --effort high", "codexx", "codex-next", "Codex", "agyx", "bash", "", "codex ", " codex", "FOO=1 codex", "codex\nrm x", "codex a\nrm x", "agy\r", "agy a\u0000b")
        for (other in others) assertNull(LaunchTicket.of(other, nowMs = 7), other)
    }

    @Test
    fun `what a phone has kept is read again, also from before there was one ticket for all`() {
        for (program in Program.entries) for (command in listOf("codex --model \"a b\"", "agy /home/u/x")) {
            val launch = LaunchTicket(program, command, number, startedAt = 1_798_000_000_000)
            assertEquals(launch, LaunchTicket.read(program, launch.kept(), nowMs = 1_798_000_000_000))
        }
        // Android's own writer, up to 0.2.1: it escapes slashes.
        val old = """{"command":"agy \/home\/u\/x","ticket":"$number","startedAt":1798000000000}"""
        assertEquals(LaunchTicket(Program.AGY, "agy /home/u/x", number, 1_798_000_000_000), LaunchTicket.read(Program.AGY, old, nowMs = 1_798_000_000_001))
        assertEquals(listOf("codexLaunch/server/t5", "agyLaunch/server/t5"), Program.entries.map { it.key("server/t5") })
    }

    @Test
    fun `after a day, or where it cannot be read, there is no start to follow`() {
        val launch = LaunchTicket(Program.CODEX, "codex", number, startedAt = 1_000)
        assertEquals(launch, LaunchTicket.read(Program.CODEX, launch.kept(), nowMs = 1_000 + day))
        assertNull(LaunchTicket.read(Program.CODEX, launch.kept(), nowMs = 1_001 + day))
        assertEquals(launch, LaunchTicket.read(Program.CODEX, launch.kept(), nowMs = 0), "the phone's clock was set back")
        for (odd in listOf("", "{", "[]", "7", "{}", """{"command":"codex","ticket":"$number"}""", """{"command":"codex","startedAt":1000}""", """{"command":"codex","ticket":"$number","startedAt":"soon"}""", """{"command":{},"ticket":"$number","startedAt":1000}""")) {
            assertNull(LaunchTicket.read(Program.CODEX, odd, nowMs = 1_000), odd)
        }
    }
}
