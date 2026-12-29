package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.CutOff
import com.yorahm.core.state.Session
import com.yorahm.core.state.SessionConversation
import com.yorahm.core.system.Can
import com.yorahm.core.system.SessionSystems
import com.yorahm.watch.EndRule.Entry.END
import com.yorahm.watch.EndRule.Entry.LEAVES_ITSELF
import com.yorahm.watch.EndRule.Entry.ONLY_THERE
import com.yorahm.watch.EndRule.Entry.REMOVE
import kotlin.test.Test
import kotlin.test.assertEquals

/** How a session is ended from the phone, and taken off the list (D98, D264). */
class EndRuleTest {
    /** Whether it runs, what can be done with it, and what is offered. */
    private val table = listOf(
        Triple(true, Can.ALL, END), Triple(false, Can.ALL, REMOVE),
        Triple(true, Can.ALL - Can.REMOVE, END), Triple(false, Can.ALL - Can.REMOVE, LEAVES_ITSELF),
        Triple(true, Can.ALL - Can.END, ONLY_THERE), Triple(false, Can.ALL - Can.END, REMOVE),
        Triple(true, setOf(Can.READ), ONLY_THERE), Triple(false, setOf(Can.READ), LEAVES_ITSELF),
    )

    @Test
    fun `one that runs is ended, one that has ended is taken off the list, and either only where there is a way to it`() {
        for ((alive, can, entry) in table) assertEquals(entry, EndRule.entry(alive, can), "$alive, $can")
        assertEquals(listOf(END, REMOVE), EndRule.Entry.entries.filter { it.offered }, "the others are said, and cannot be tapped")
    }

    @Test
    fun `the menus of a session, the list of those that have ended and the window behind them all go by the same`() {
        val sessions = table.mapIndexed { i, (alive, can) -> Session("desk/t$i", alive = alive, can = can) }
        val state = WatchState(sessions = sessions.reversed().associateBy { it.address })
        for ((session, row) in sessions.zip(table)) assertEquals(row.third to row.third, state.end(session.address) to EndRule.window(state, session.address).entry, "$row")
        assertEquals(sessions.zip(table).filter { !it.second.first }.map { (session, row) -> ListRule.Ended(session, row.third) }, ListRule.ended(state), "in the order of their names")
        // One that is not in the list just now, because its machine is gone, is taken to run: with hc all can be done.
        assertEquals(END to END, state.end("nas/t9") to EndRule.window(state, "nas/t9").entry)
    }

    @Test
    fun `one that was cut off stands apart, and is opened again only with its conversation`() {
        val talk = SessionConversation(AgentKind.CLAUDE, "01234567-89ab-7cde-8f01-23456789abcd")
        val cut = Session("desk/y.aaaaaaaa", alive = false, can = Can.ALL, cutOff = CutOff.RESTART, conversation = talk)
        val others = listOf(cut.copy(alive = true), cut.copy(cutOff = null), cut.copy(conversation = null), cut.copy(can = Can.HC))
        assertEquals(listOf(true, false, false, false, false), (listOf(cut) + others).map(EndRule::opensAgain))
        assertEquals(true, EndRule.opensAgain(cut.copy(cutOff = CutOff.OUTSIDE)))
        val shell = cut.copy(address = "desk/y.bbbbbbbb", conversation = null)
        val ended = Session("desk/y.cccccccc", alive = false, can = Can.ALL)
        val state = WatchState(sessions = listOf(ended, shell, cut).associateBy { it.address })
        assertEquals(listOf(ListRule.CutOff(cut, again = true, REMOVE), ListRule.CutOff(shell, again = false, REMOVE)), ListRule.cutOff(state))
        assertEquals(listOf(ListRule.Ended(ended, REMOVE)), ListRule.ended(state))
    }

    @Test
    fun `the window says what is lost with it - what it is writing, what goes on behind its answer, and the sessions that it has opened`() {
        fun session(address: String, state: String?, msg: String? = null, parent: String? = null, alive: Boolean = true) =
            Session(address, status = state?.let { AgentStatus("claude-code", it, msg) }, parent = parent, alive = alive)
        val sessions = listOf(
            session("desk/t1", "working"), session("desk/t2", "working", "2 shells still running"), session("desk/t3", "done"), session("desk/t4", null),
            session("desk/t5", "done", parent = "desk/t3"), session("desk/t6", null, parent = "desk/t3").copy(show = "w1:p2"), session("desk/t7", null, parent = "desk/t3", alive = false), session("desk/t8", null, parent = "nas/t3"),
        )
        val state = WatchState(sessions = sessions.associateBy { it.address })
        fun window(address: String) = EndRule.window(state, address)
        assertEquals(listOf(true, false, false, false), (1..4).map { window("desk/t$it").working })
        assertEquals(listOf(null, "2 shells still running", null, null), (1..4).map { window("desk/t$it").background })
        assertEquals(listOf("desk/t5", "desk/w1:p2"), window("desk/t3").children, "those that run, as a person knows them")
        assertEquals(emptyList(), window("desk/t5").children)
    }

    @Test
    fun `how its conversation goes on afterwards is said of an agent, whichever system keeps it, and never of a shell (D269)`() {
        val sessions = listOf("claude-code", "codex", "antigravity", null).mapIndexed { i, app -> Session("desk/t$i", status = app?.let { AgentStatus(it, "idle") }) } +
            Session("desk/h.1", foreground = "codex", can = setOf(Can.READ, Can.END)) + Session("desk/t9", foreground = "bash", alive = false)
        val state = WatchState(sessions = sessions.associateBy { it.address })
        assertEquals(listOf("Claude", "Codex", "Antigravity", null, "Codex", null), sessions.map { EndRule.window(state, it.address).resume?.agent })
        assertEquals(null, EndRule.window(state, "nas/t9").resume, "it is not in the list just now, so nobody knows what it is")
    }

    @Test
    fun `whether it stays in the list afterwards, and whether hc's files go with it, is said for each by its own system`() {
        val known = SessionSystems(listOf(HcSystem, WholeRecords("herdr", "h", types = true)))
        val state = WatchState(known = known, sessions = listOf(Session("desk/t5"), Session("desk/h.1", can = Can.ALL - Can.REMOVE, show = "w1:p1"), Session("desk/h.2")).associateBy { it.address })
        val said = listOf("desk/t5", "desk/h.1", "desk/h.2").map { EndRule.window(state, it).run { Triple(shown, stays, files) } }
        assertEquals(listOf(Triple("desk/t5", true, true), Triple("desk/w1:p1", false, false), Triple("desk/h.2", true, false)), said)
    }
}
