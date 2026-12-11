package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import kotlin.test.Test
import kotlin.test.assertEquals

class AlertTrackerTest {
    private fun view(state: String, msg: String? = null, turn: Int = 22) =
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
}
