package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.system.SystemInfo
import kotlin.test.Test
import kotlin.test.assertEquals

class AlertTrackerTest {
    private fun view(state: String, msg: String? = null, turn: Long = 22) =
        mapOf("desk/t1s" to Session("desk/t1s", name = "dummy", status = AgentStatus("claude-code", state, msg), turn = turn))

    @Test
    fun `an answer with background work left rings once with its turn time, the follow-up rings again (D139)`() {
        val tracker = AlertTracker()
        val rang = mutableListOf<Pair<DisplayState, AlertText>>()
        fun at(ms: Long, view: Map<String, Session>, acrossDrop: Boolean = false) =
            tracker.update(view, ms, acrossDrop).forEach { rang += it.state to NotificationPlan.alert(it, view[it.address], AppStrings.notificationWords("values-ko"), tracker.workTimes()[it.address]) }

        at(0, view("done"), acrossDrop = true) // connect
        at(1_000, view("working"))
        at(61_000, view("working", "1 shell still running"))
        at(62_000, view("working", "1 shell still running")) // hc repeating it
        at(70_000, view("working", "1 shell still running"), acrossDrop = true) // reconnect, nothing new
        at(3_600_000, view("working")) // the shell ended, Claude woke
        at(3_620_000, view("done"))
        at(3_620_001, view("done", turn = 23)) // the turn event right after

        assertEquals(
            listOf(
                DisplayState.BACKGROUND to AlertText("끝났어요 · dummy · 1m", "desk/t1s · 백그라운드 작업 남음"),
                DisplayState.DONE to AlertText("끝났어요 · dummy · 20s", "desk/t1s"),
            ),
            rang,
        )
    }

    @Test
    fun `it remembers the sessions that are not listed any more, but not every one that ever was (D187)`() {
        val tracker = AlertTracker()
        fun session(address: String, turn: Long) = Session(address, status = AgentStatus("claude-code", "done"), turn = turn)
        fun view(vararg sessions: Session) = sessions.associateBy { it.address }
        fun rings(vararg sessions: Session) = tracker.update(view(*sessions), 0, acrossDrop = true).map { it.address }

        val stays = session("server/t1", 1)
        // Both were there from the first. One has gone long ago, the machine of the other has only just lost its link.
        val old = session("desk/t1", 1)
        val late = session("nas/t1", 1)
        rings(stays, old, late)
        for (i in 1..AlertTracker.GONE + 500) rings(stays, late, session("server/x$i", 1))
        rings(stays)
        assertEquals(AlertTracker.GONE + 1, tracker.workTimes().size)
        assertEquals(listOf("nas/t1", "server/t1"), rings(session("server/t1", 2), session("nas/t1", 2), session("desk/t1", 2)).sorted(), "what is not remembered is seen for the first time")

        // Those in the list are no matter of memory: all of them stay, however many there are.
        val many = (1..AlertTracker.GONE + 500).map { session("desk/m$it", 1) }.toTypedArray()
        rings(*many)
        assertEquals(many.size, rings(*many.map { it.copy(turn = 2) }.toTypedArray()).size)

        // Nor do those pile up of which nobody ever knew more than that they were there.
        for (i in 0..AlertTracker.GONE + 500)
            tracker.update(view(Session("nas/y.$i", system = SystemInfo("yorahm", null, emptySet(), true), untold = true)), 0, acrossDrop = i == 0, from = "nas", system = "yorahm")
        assertEquals(AlertTracker.GONE + 1, tracker.workTimes().size)
        val kept = AlertTracker::class.java.declaredFields.map { it.isAccessible = true; it.get(tracker) }.mapNotNull { (it as? Map<*, *>)?.size ?: (it as? Collection<*>)?.size }
        assertEquals(4 to AlertTracker.GONE + 1, kept.size to kept.max(), "nor in anything else that it keeps")
    }

    @Test
    fun `a machine whose sessions were let go is no known one - its old answers do not pass for new when it comes back (D187)`() {
        for (system in listOf(null, SystemInfo("yorahm", null, setOf("read"), running = true))) { // hc, and one that tells whole records
            val tracker = AlertTracker()
            fun done(vararg addresses: String) = addresses.associateWith { Session(it, status = AgentStatus("claude-code", "done"), turn = 1, system = system) }
            fun rings(from: String, vararg addresses: String) = tracker.update(done(*addresses), 0, acrossDrop = true, from = from, system = system?.name).map { it.address }
            rings("nas", "nas/t1")
            assertEquals(listOf("nas/t2"), rings("nas", "nas/t1", "nas/t2"), "what began while the link was down")
            for (i in 1..AlertTracker.GONE + 10) tracker.update(done("server/x$i"), 0, acrossDrop = false, from = "server", system = system?.name)
            assertEquals(emptyList(), rings("nas", "nas/t1", "nas/t2", "nas/t3"))
            assertEquals(listOf("nas/t4"), rings("nas", "nas/t1", "nas/t2", "nas/t3", "nas/t4"))
        }
    }

    @Test
    fun `what one system lists says nothing of another one, though both tell whole records and one of them passes on what other machines have`() {
        val tracker = AlertTracker()
        val (herdr, own) = SystemInfo("herdr", null, setOf("read"), running = true) to SystemInfo("yorahm", null, setOf("read", "relay"), running = true)
        fun done(system: SystemInfo, vararg addresses: String) = addresses.associateWith { Session(it, status = AgentStatus("claude-code", "done"), turn = 1, system = system) }
        fun lists(system: SystemInfo, view: Map<String, Session>) = tracker.update(view, 0, acrossDrop = true, from = "desk", system = system.name).map { it.address }
        val passedOn = done(own, "desk/y.1", "nas/y.1")
        lists(own, passedOn)
        assertEquals(emptyList(), lists(herdr, passedOn + done(herdr, "desk/h.1")))
        // Of nas only the other system has ever told anything.
        assertEquals(listOf("desk/h.2"), lists(herdr, passedOn + done(herdr, "desk/h.1", "desk/h.2", "nas/h.1")))
        assertEquals(listOf("nas/y.2"), lists(own, passedOn + done(own, "nas/y.2") + done(herdr, "desk/h.3")))
    }

    @Test
    fun `what has begun since the first list rings with the first that is known of it, and nothing that stood in that list does`() {
        val herdr = SystemInfo("herdr", null, setOf("read"), running = true)
        val tracker = AlertTracker()
        fun has(id: String, state: String, turn: Long? = 1, alive: Boolean = true) = Session("desk/h.$id", alive = alive, status = AgentStatus("claude-code", state), turn = turn, system = herdr)
        fun tells(vararg sessions: Session, list: Boolean = false) =
            tracker.update(sessions.associateBy { it.address }, 0, acrossDrop = list, from = "desk", system = "herdr").map { "${it.address.substringAfter("h.")} ${it.state}" }
        assertEquals(emptyList(), tells(has("early", "blocked")), "nothing has been listed yet")
        assertEquals(emptyList(), tells(has("asks", "blocked"), has("answered", "done"), has("unknown", "unknown"), list = true))
        // Its first look is a question already: whether the folder is to be trusted.
        assertEquals(listOf("trust BLOCKED"), tells(has("trust", "blocked")))
        assertEquals(emptyList(), tells(has("trust", "blocked")), "once")
        assertEquals(listOf("quick DONE", "left BACKGROUND"), tells(has("quick", "done"), has("left", "background"), has("ended", "blocked", alive = false)))
        // Nobody can tell in its first seconds what it does, whether it comes while the phone listens or while it does not.
        for (list in listOf(false, true)) for (turn in listOf(1L, null)) {
            val id = "late$list$turn"
            assertEquals(emptyList(), tells(has(id, "unknown"), list = list) + tells(has(id, "unknown")))
            assertEquals(listOf("$id BLOCKED"), tells(has(id, "blocked", turn)))
            assertEquals(emptyList(), tells(has(id, "blocked", turn)) + tells(has(id, "unknown")) + tells(has(id, "blocked", turn)), "once")
        }
        assertEquals(emptyList(), tells(has("unknown", "done", 7)), "how old this answer is nobody knows")
        assertEquals(listOf("unknown DONE"), tells(has("unknown", "done", 8)))
        // However many have come and gone since the list.
        for (i in 1..AlertTracker.GONE + 10) tells(has("gone$i", "idle"))
        assertEquals(listOf("late DONE"), tells(has("late", "done")))
    }

    @Test
    fun `since when it works nobody knows, if nobody knew at first that it does`() {
        val tracker = AlertTracker()
        val system = SystemInfo("yorahm", null, setOf("read"), running = true)
        // Its program was silent as the phone came, and it may have been at work for an hour by then. The next time the phone sees it begin.
        val day = listOf(0L to "unknown", 1_000L to "working", 2_000L to "working", 3_000L to "done", 4_000L to "working", 6_000L to "unknown", 7_000L to "working")
        val elapsed = day.map { (ms, state) ->
            tracker.update(mapOf("desk/y.a" to Session("desk/y.a", status = AgentStatus("claude-code", state), turn = 1, system = system)), ms, acrossDrop = false, system = "yorahm")
            tracker.workTimes().getValue("desk/y.a").elapsedMs(ms)
        }
        assertEquals(listOf(null, null, null, null, 0L, 2_000L, 3_000L), elapsed)
    }
}
