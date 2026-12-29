package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import com.yorahm.core.system.SessionSystems
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchStateTest {
    private fun session(address: String, program: String, app: String? = null, alive: Boolean = true) =
        Session(address, foreground = program, status = app?.let { AgentStatus(it, "idle") }, alive = alive)

    @Test
    fun `the terminals of an agent, by machine - of those that are connected, and not of sessions that have ended`() {
        val sessions = listOf(
            session("desk/t9", "codex", "codex"), session("desk/t10", "bash", "codex"), session("desk/t5", "agy"), session("desk/t6", "claude", "claude-code"),
            session("desk/t7", "codex", "codex", alive = false), session("server/t1", "codex"), session("nas/t1", "codex", "codex"), session("nas/t2", "agy", "antigravity"),
        )
        val state = WatchState(links = mapOf("desk" to Link.UP, "server" to Link.UP, "nas" to Link.DOWN), sessions = sessions.associateBy { it.address })
        assertEquals(mapOf("desk" to listOf("t10", "t9"), "server" to listOf("t1")), state.terminals(AgentKind.CODEX))
        assertEquals(mapOf("desk" to listOf("t5")), state.terminals(AgentKind.ANTIGRAVITY))
        val again = state.copy(links = state.links + ("nas" to Link.UP), sessions = sessions.reversed().associateBy { it.address })
        assertEquals(mapOf("desk" to listOf("t10", "t9"), "nas" to listOf("t1"), "server" to listOf("t1")), again.terminals(AgentKind.CODEX))
        assertEquals(listOf("t10", "t9"), again.terminals(AgentKind.CODEX)["desk"], "in the same order whatever order they come in: another one would ask for the limits again")
        assertEquals(emptyMap(), WatchState().terminals(AgentKind.CODEX))
    }

    // ── what can be done (D264) ──────────────────────────────────────────────────────────────────────────────

    private val looked = setOf(Can.READ)
    private val typed = setOf(Can.READ, Can.WORDS, Can.KEYS, Can.START, Can.END)

    @Test
    fun `what can be done with a session is its own word - and of one that is not in the list what goes for all of its system`() {
        val state = WatchState(
            sessions = listOf(Session("desk/t5", name = "login"), Session("desk/h.1", can = looked, show = "w1:p1")).associateBy { it.address },
            systemsCan = mapOf("desk" to mapOf("hc" to Can.HC, "herdr" to typed)),
            known = SessionSystems(listOf(HcSystem, WholeRecords("herdr", "h", types = true), WholeRecords("yorahm", "y"))),
        )
        val table = mapOf(
            "desk/t5" to Can.HC, "desk/h.1" to looked,
            // The app has only just begun, a machine is gone, or an alert is older than the list.
            "desk/t6" to Can.HC, "server/t6" to Can.HC, "desk/h.2" to typed, "server/h.2" to Can.HC, "server/y.2" to setOf(Can.READ, Can.RELAY),
            // Of nobody that the phone knows.
            "desk/x.1" to emptySet(), "desk/T5" to emptySet(), "desk/" to emptySet(),
        )
        assertEquals(table, table.mapValues { state.can(it.key) })
        assertEquals(listOf("desk/w1:p1", "desk/t5", "desk/h.2"), listOf("desk/h.1", "desk/t5", "desk/h.2").map(state::shown))
        assertEquals(listOf("desk/w1:p1", "login", "desk/h.2"), listOf("desk/h.1", "desk/t5", "desk/h.2").map(state::nameOf))
        assertEquals(listOf(true, true, false, false, false), listOf("desk/t5", "desk/t6", "desk/h.1", "desk/h.2", "desk/x.1").map(state::filesGoWith), "hc has a command that puts files to a session")
    }

    @Test
    fun `a new session goes to the first system that can begin one - and where none can that is said, with the reason`() {
        val (there, silent, off) = SystemState.entries
        fun on(vararg systems: Pair<String, Set<Can>>, now: Map<String, SystemState> = emptyMap()) = WatchState(systems = mapOf("desk" to now), systemsCan = mapOf("desk" to systems.toMap())).run { startsIn("desk") to noStart("desk") }
        assertEquals("hc" to null, on("hc" to Can.ALL))
        assertEquals("hc" to null, on("hc" to Can.ALL, "herdr" to typed))
        assertEquals("herdr" to null, on("herdr" to typed, "yorahm" to typed))
        assertEquals("yorahm" to null, on("herdr" to looked, "yorahm" to typed), "the phone can only look at the first one")
        assertEquals("herdr" to NoStart(NoStart.Why.CANNOT, "herdr"), on("herdr" to looked, "yorahm" to looked))
        assertEquals(null to NoStart(NoStart.Why.NO_SYSTEM), on())
        // It gives no answer: sessions would begin in two places. It is off: somebody has to open it there.
        assertEquals("hc" to null, on("hc" to Can.ALL, "herdr" to typed, now = mapOf("hc" to silent, "herdr" to there)))
        assertEquals("herdr" to NoStart(NoStart.Why.NOT_RUNNING, "herdr"), on("herdr" to typed, "yorahm" to typed, now = mapOf("herdr" to off, "yorahm" to there)))
        assertEquals("herdr" to NoStart(NoStart.Why.CANNOT, "herdr"), on("herdr" to looked, now = mapOf("herdr" to off)))
        // Nothing is known of it yet.
        assertEquals(null to null, WatchState().run { startsIn("desk") to noStart("desk") })
    }

    @Test
    fun `what is said over the list - each machine whose sessions are missing in it, with the reason, and those of one session system alone`() {
        fun notes(vararg links: Pair<String, Link>, systems: Map<String, Map<String, SystemState>> = emptyMap()) = WatchState(links = links.toMap(), systems = systems).notes
        val (there, silent, off) = SystemState.entries
        assertEquals(emptyList(), notes("desk" to Link.UP, "server" to Link.CONNECTING, "nas" to Link.CLOSED, systems = mapOf("desk" to mapOf("hc" to there, "herdr" to off))))
        assertEquals(
            listOf(LinkNote(Link.NO_SYSTEM, listOf("desk", "server")), LinkNote(Link.DOWN, listOf("nas"))),
            notes("server" to Link.NO_SYSTEM, "nas" to Link.DOWN, "desk" to Link.NO_SYSTEM),
        )
        for (link in Link.entries) assertEquals(if (link in setOf(Link.UP, Link.CONNECTING, Link.CLOSED)) 0 else 1, notes("desk" to link).size, "$link")
        // One is silent beside another that tells of its sessions, or that says that it does not run. Where all are, the machine itself counts as down.
        assertEquals(
            listOf(LinkNote(Link.DOWN, listOf("desk", "server"), "hc"), LinkNote(Link.DOWN, listOf("nas"), "herdr")),
            notes("desk" to Link.UP, "server" to Link.UP, "nas" to Link.UP, systems = mapOf("desk" to mapOf("hc" to silent, "herdr" to there), "server" to mapOf("hc" to silent, "yorahm" to off), "nas" to mapOf("hc" to there, "herdr" to silent))),
        )
        // The other one has not said its first word yet.
        assertEquals(listOf(LinkNote(Link.DOWN, listOf("desk"), "hc")), notes("desk" to Link.UP, systems = mapOf("desk" to mapOf("hc" to silent))))
        for (all in listOf(mapOf("hc" to silent), mapOf("hc" to silent, "herdr" to silent))) assertEquals(listOf(LinkNote(Link.DOWN, listOf("desk"))), notes("desk" to Link.DOWN, systems = mapOf("desk" to all)), "$all")
    }

    @Test
    fun `one line for all machines of which the same is to be said, and none for those that are simply there`() {
        val links = mapOf("box" to Link.UP, "nas" to Link.UP, "desk" to Link.UP, "server" to Link.UP, "lap" to Link.REFUSED, "old" to Link.REFUSED, "off" to Link.DOWN, "new" to Link.CONNECTING, "idle" to Link.CLOSED)
        val state = WatchState(links = links, via = mapOf("box" to "server", "desk" to "server", "old" to "server"))
        assertEquals(
            listOf(
                LinkNote(Link.UP, listOf("box", "desk"), through = "server"), LinkNote(Link.REFUSED, listOf("lap")),
                LinkNote(Link.DOWN, listOf("off")), LinkNote(Link.REFUSED, listOf("old"), through = "server"),
            ),
            state.notes,
        )
        assertEquals(emptyList(), WatchState(links = mapOf("desk" to Link.UP, "nas" to Link.CONNECTING)).notes)
    }
}
