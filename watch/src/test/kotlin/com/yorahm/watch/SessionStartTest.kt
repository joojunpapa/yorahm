package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.LaunchTicket
import com.yorahm.core.hc.LaunchTicket.Program
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

/** A session from the command on until its agent is there (D199, D236). What each step means is launch.py's to say (ActionsTest in core). */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionStartTest {
    private val machine = FakeSsh().Conn("server")
    private var up = true
    private val control = SessionControl({ machine.takeIf { up } })
    private val tickets = mapOf(
        "codex" to LaunchTicket(Program.CODEX, "codex --model gpt-6", TICKET, startedAt = 1), "agy" to LaunchTicket(Program.AGY, "agy --mode plan", TICKET, startedAt = 1),
    )
    private fun each(rule: suspend TestScope.(program: String, launch: LaunchTicket) -> Unit) = runTest { for ((program, launch) in tickets) rule(program, launch) }

    private fun said(step: String) = """{"sct":"done","ok":true,"startup":"$step"}"""
    private fun ActionResult.word() = startup ?: why!!

    @Test
    fun `its machine is asked again and again, by the ticket, until the agent is there`() = each { program, launch ->
        val seen = mutableListOf<String>()
        var then = currentTime
        val pauses = mutableListOf<Long>()
        machine.reply = { pauses += currentTime - then; then = currentTime; said((WORDS + "one-of-next-year" + "ready")[pauses.size - 1]) }
        SessionStart.follow(control, "server/t5", launch) { seen += it.word() }
        assertEquals(WORDS + "one-of-next-year", seen, "ready is no step to show")
        // Where nothing goes on unless somebody does something there, it is asked less often.
        val over = setOf("complete", "failed", "missing", "unavailable")
        assertEquals(listOf(0L) + seen.map { if (it in over) 4_000L else 1_500L }, pauses)
        assertEquals(listOf(listOf("${program}_startup", "t5", TICKET)), machine.asked().distinct())
    }

    @Test
    fun `a machine that cannot be reached, or talks nonsense, is asked on - and nobody once nobody looks`() = each { _, launch ->
        val seen = mutableListOf<String>()
        machine.reply = { "Traceback (most recent call last):" }
        up = false
        val looking = launch { SessionStart.follow(control, "server/t5", launch) { seen += it.word() } }
        advanceTimeBy(1_501)
        up = true
        advanceTimeBy(1_500)
        assertEquals(listOf("offline", "offline", "output"), seen)
        looking.cancel()
        machine.asked()
        advanceTimeBy(60_000)
        assertEquals(emptyList(), machine.asked())
    }

    @Test
    fun `where the terminal cannot be read nobody would ever hear that the agent is there, so nobody waits for it`() = each { _, launch ->
        val limited = SessionControl({ machine }, state = { WatchState(sessions = mapOf("server/t5" to Session("server/t5", can = Can.ALL - Can.READ))) })
        val seen = mutableListOf<String>()
        withTimeout(60_000) { SessionStart.follow(limited, "server/t5", launch) { seen += it.word() } }
        assertEquals(emptyList<String>() to emptyList(), seen to machine.asked(), "that is no step to show, and nothing went out for it")
    }

    @Test
    fun `meanwhile no more is offered than can be done with the session (D264)`() {
        fun offered(can: Set<Can>) = SessionStart.shows(can) to SessionStart.restarts(can)
        assertEquals(true to true, offered(Can.ALL))
        assertEquals(mapOf(Can.READ to (false to true), Can.WORDS to (true to false), Can.KEYS to (true to false)), listOf(Can.READ, Can.WORDS, Can.KEYS).associateWith { offered(Can.ALL - it) })
        assertEquals(true to true, offered(setOf(Can.READ, Can.WORDS, Can.KEYS)))
    }

    @Test
    fun `a circle turns while it goes on by itself, and before the first answer`() {
        fun step(word: String?) = ActionResult(true, null, null, emptyList(), startup = word)
        assertEquals(listOf("starting", "updating", "downloading", "installing"), WORDS.filter { SessionStart.goesOn(step(it)) })
        assertEquals(listOf(true, false), listOf(null, step(null)).map(SessionStart::goesOn))
        // Only an update that is in and says to which version asks for the command once more.
        assertEquals(listOf("complete"), WORDS.filter { SessionStart.updated(step(it).copy(version = "1.2.3")) != null })
        assertEquals(listOf(null, null, "1.2.3"), listOf(null, step("complete"), step("complete").copy(version = "1.2.3")).map(SessionStart::updated))
    }

    @Test
    fun `after an update the same command goes in once more, under a ticket of its own`() = each { program, launch ->
        machine.reply = { """{"sct":"done","ok":true}""" }
        val next = launch.copy(ticket = NEXT, startedAt = 2)
        assertEquals(true, control.restart("server/t5", launch, next).ok)
        assertEquals(listOf(listOf("${program}_restart", "t5", TICKET, NEXT, launch.command)), machine.asked(4))
        machine.reply = { """{"sct":"done","ok":false,"why":"stale"}""" }
        assertEquals("stale" to 1, control.restart("server/t5", launch, next).why to machine.asked().size, "somebody was faster at the terminal")
    }

    private companion object {
        val TICKET = "0123456789abcdef".repeat(2)
        val NEXT = "fedcba9876543210".repeat(2)
        val WORDS = listOf("starting", "confirm", "login", "trust", "updating", "downloading", "installing", "complete", "failed", "missing", "unavailable")
    }
}
