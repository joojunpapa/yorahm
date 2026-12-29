package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.Session
import kotlin.test.Test
import kotlin.test.assertEquals

class KeepAliveRuleTest {
    private fun session(
        state: String? = null,
        msg: String? = null,
        alive: Boolean = true,
        untold: Boolean = false,
        asks: AgentStatus? = null,
    ) = Session(
        address = "server/t1",
        status = state?.let { AgentStatus(app = "claude-code", state = it, msg = msg) },
        asks = asks,
        alive = alive,
        untold = untold,
    )

    @Test
    fun `table of keepalive intervals (D280)`() {
        data class Case(
            val name: String,
            val usable: Boolean = true,
            val mode: Mode = Mode.BACKGROUND,
            val ready: Boolean = true,
            val hearsWork: Boolean = true,
            val sessions: List<Session> = emptyList(),
            val forcedSec: Int? = null,
            val want: Int,
        )

        val cases = listOf(
            // Network down: never ask, even in foreground or under night measurement.
            Case("offline in foreground", usable = false, mode = Mode.FOREGROUND, want = 0),
            Case("offline in background with working", usable = false, sessions = listOf(session("working")), want = 0),
            Case("offline during night measurement", usable = false, forcedSec = 300, want = 0),
            // Night measurement (D86) wins while network is usable.
            Case("night 300 wins over working", sessions = listOf(session("working")), forcedSec = 300, want = 300),
            Case("night 300 wins in foreground", mode = Mode.FOREGROUND, forcedSec = 300, want = 300),
            Case("night 60 wins over calm", sessions = listOf(session("idle")), forcedSec = 60, want = 60),
            Case("night 300 wins while not ready", ready = false, forcedSec = 300, want = 300),
            // App open: always fast.
            Case("foreground with no sessions", mode = Mode.FOREGROUND, want = 60),
            Case("foreground with idle session", mode = Mode.FOREGROUND, sessions = listOf(session("idle")), want = 60),
            // Background, state not yet known: stay fast.
            Case("background while connecting or before first list", ready = false, want = 60),
            Case("background, and nobody tells of work that begins", hearsWork = false, sessions = listOf(session("done")), want = 60),
            // Background, ready, calm: 5 minutes.
            Case("background empty", want = 300),
            Case("background idle", sessions = listOf(session("idle")), want = 300),
            Case("background done", sessions = listOf(session("done")), want = 300),
            Case("background error", sessions = listOf(session("error")), want = 300),
            Case("background plain shell", sessions = listOf(session(null)), want = 300),
            Case("background finished working session", sessions = listOf(session("working", alive = false)), want = 300),
            Case("background finished untold session", sessions = listOf(session(null, alive = false, untold = true)), want = 300),
            // Background, ready, active or unknown: 1 minute.
            Case("background working", sessions = listOf(session("working")), want = 60),
            Case("background work still running", sessions = listOf(session("working", msg = "1 shell still running")), want = 60),
            Case("background blocked", sessions = listOf(session("blocked")), want = 60),
            Case("background unknown status", sessions = listOf(session("mystery")), want = 60),
            Case("background untold", sessions = listOf(session("idle", untold = true)), want = 60),
            Case("background asks without status", sessions = listOf(session(null, asks = AgentStatus("codex", "blocked"))), want = 60),
            Case("background one working among calm", sessions = listOf(session("done"), session("working"), session("idle")), want = 60),
        )

        for (c in cases) {
            assertEquals(
                c.want,
                KeepAliveRule.intervalSec(c.usable, c.mode, c.ready, c.hearsWork, c.sessions, forcedSec = c.forcedSec),
                c.name,
            )
        }
    }
}
