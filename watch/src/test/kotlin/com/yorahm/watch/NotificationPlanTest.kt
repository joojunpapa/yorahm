package com.yorahm.watch

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NotificationPlanTest {
    private val config = WatchConfig(FakeSsh.hosts, backgroundHost = "server")
    private val ko = AppStrings.notificationWords("values-ko")
    private val en = AppStrings.notificationWords("values")
    private fun s(address: String, state: String?, msg: String? = null, name: String = "n", kind: String? = null) =
        Session(address, name = name, status = state?.let { AgentStatus("claude-code", it, msg, kind) }, turn = 3)

    private val state = WatchState(
        mode = Mode.BACKGROUND,
        links = mapOf("server" to Link.UP, "desk" to Link.CLOSED, "nas" to Link.CLOSED),
        sessions = listOf(s("desk/t11", "working", name = "sct"), s("server/t5", "working", name = "beta"), s("nas/t9", "blocked"), s("nas/t8", "done"))
            .associateBy { it.address },
        workTimes = mapOf("desk/t11" to WorkTime(working = true, workingSinceMs = 5_000), "server/t5" to WorkTime(working = true, workingSinceMs = 2_000)),
    )

    @Test
    fun `defaults are both on (D56)`() {
        assertEquals(Toggles(backgroundWatch = true, showWorking = true), Toggles())
    }

    @Test
    fun `working sessions listed, counted, and timed from the oldest start (D15)`() {
        val o = NotificationPlan.ongoing(state, config, Toggles(), ko)
        assertEquals("작업 중 2 · 답 기다림 1", o.title)
        assertEquals(listOf("desk/t11 sct", "server/t5 beta"), o.lines)
        assertEquals(2_000, o.chronoStartMs)
        assertNull(o.warning)
    }

    @Test
    fun `working display off says only that it keeps the link, and why (D55, D170)`() {
        val o = NotificationPlan.ongoing(state, config, Toggles(showWorking = false), ko)
        assertEquals("연결 유지 중 · server", o.title)
        assertEquals(listOf(ko.keepingWhy), o.lines)
        assertNull(o.chronoStartMs)
    }

    @Test
    fun `background without server warns (D47)`() {
        val o = NotificationPlan.ongoing(state.copy(links = state.links + ("server" to Link.DOWN)), config, Toggles(), ko)
        assertEquals("server 연결 끊김 — 지금은 알림이 안 와요", o.warning)
        // the warning says it: no "you'll hear" line under a link that is down
        assertEquals(emptyList(), NotificationPlan.ongoing(state.copy(sessions = emptyMap(), links = state.links + ("server" to Link.DOWN)), config, Toggles(), ko).lines)
    }

    @Test
    fun `blocked alert carries the question, done says done`() {
        // the kind of answer first, then where
        val blocked = NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", msg = "approve Bash: touch probe.txt", name = "ha", kind = "permission"), ko)
        assertEquals(AlertText("답을 기다려요 · ha", "권한: Bash: touch probe.txt · nas/t9"), blocked)
        val asked = NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", msg = "Which color?", name = "ha", kind = "question"), ko)
        assertEquals("질문: Which color? · nas/t9", asked.text)
        assertEquals("확인이 필요해요 · nas/t9", NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", name = "ha"), ko).text)
        val done = NotificationPlan.alert(Alert("nas/t8", DisplayState.DONE, 4), s("nas/t8", "done", name = "beta"), ko, WorkTime(lastTurnMs = 192_000))
        assertEquals(AlertText("끝났어요 · beta · 3m 12s", "nas/t8"), done)
        assertEquals(AlertText("끝났어요 · beta · 3m 12s", "D86 넣었어", "nas/t8"), NotificationPlan.withAnswer(done, "D86 넣었어"))
        // the start was not seen: no time
        assertEquals(AlertText("끝났어요 · n", "nas/t8"), NotificationPlan.alert(Alert("nas/t8", DisplayState.DONE, 4), s("nas/t8", "done"), ko, WorkTime()))
    }

    @Test
    fun `nothing working - the background names its watcher, the front counts links`() {
        val back = NotificationPlan.ongoing(state.copy(sessions = emptyMap()), config, Toggles(), ko)
        assertEquals("연결 유지 중 · server", back.title)
        assertEquals(listOf("답이나 질문이 오면 알려 드려요"), back.lines)
        val front = state.copy(mode = Mode.FOREGROUND, sessions = emptyMap(), links = state.links + ("nas" to Link.UP))
        assertEquals("연결됨 2/3", NotificationPlan.ongoing(front, config, Toggles(), ko).title)
        assertEquals(emptyList(), NotificationPlan.ongoing(front, config, Toggles(), ko).lines)
    }

    @Test
    fun `an alert goes when its session works again or ends, not while it stays (2026-12-02)`() {
        val before = listOf(s("nas/t8", "done"), s("nas/t9", "blocked"), s("server/t5", "done"), s("server/t6", "working")).associateBy { it.address }
        val after = listOf(s("nas/t8", "working"), s("nas/t9", "done"), s("server/t5", "done").copy(alive = false), s("server/t6", "working")).associateBy { it.address }
        assertEquals(setOf("nas/t8", "server/t5"), NotificationPlan.stale(before, after))
        // a machine's link dropped: its sessions are missing, their alerts stay
        assertEquals(emptySet(), NotificationPlan.stale(before, emptyMap()))
    }

    private fun background(address: String, name: String = "n") = s(address, "working", msg = "1 shell still running", name = name)

    @Test
    fun `answered with background work left - done's title, the text says what is left, the answer can take it (D139)`() {
        val text = NotificationPlan.alert(Alert("nas/t8", DisplayState.BACKGROUND, 3), background("nas/t8", name = "beta"), ko, WorkTime(lastTurnMs = 3_903_000))
        assertEquals(AlertText("끝났어요 · beta · 1h 5m 3s", "nas/t8 · 백그라운드 작업 남음"), text)
        assertEquals(AlertText("끝났어요 · beta · 1h 5m 3s", "D139 넣었어", "nas/t8 · 백그라운드 작업 남음"), NotificationPlan.withAnswer(text, "D139 넣었어"))
    }

    @Test
    fun `answered with background work left is not working in the ongoing notification (D139)`() {
        val withBackground = state.copy(
            sessions = state.sessions + ("nas/t7" to background("nas/t7")),
            workTimes = state.workTimes + ("nas/t7" to WorkTime(lastTurnMs = 60_000, lastAnswerAtMs = 1_000)),
        )
        val o = NotificationPlan.ongoing(withBackground, config, Toggles(), ko)
        assertEquals("작업 중 2 · 답 기다림 1", o.title)
        assertEquals(listOf("desk/t11 sct", "server/t5 beta"), o.lines)
        assertEquals(2_000, o.chronoStartMs)
    }

    @Test
    fun `the background alert goes when Claude wakes for the finished work, not before (D139)`() {
        val answered = mapOf("nas/t8" to background("nas/t8"))
        assertEquals(setOf("nas/t8"), NotificationPlan.stale(answered, mapOf("nas/t8" to s("nas/t8", "working"))))
        assertEquals(emptySet(), NotificationPlan.stale(answered, mapOf("nas/t8" to s("nas/t8", "done"))))
        assertEquals(emptySet(), NotificationPlan.stale(mapOf("nas/t8" to s("nas/t8", "working")), answered))
    }

    @Test
    fun `the English words make the same lines (D161)`() {
        assertEquals("2 working · 1 waiting for you", NotificationPlan.ongoing(state, config, Toggles(), en).title)
        assertEquals("Keeping the connection · server", NotificationPlan.ongoing(state, config, Toggles(showWorking = false), en).title)
        assertEquals("server disconnected — no alerts for now", NotificationPlan.ongoing(state.copy(links = state.links + ("server" to Link.DOWN)), config, Toggles(), en).warning)
        val blocked = NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", msg = "approve Bash: ls", name = "ha", kind = "permission"), en)
        assertEquals(AlertText("Waiting for your answer · ha", "Permission: Bash: ls · nas/t9"), blocked)
        val done = NotificationPlan.alert(Alert("nas/t8", DisplayState.DONE, 4), s("nas/t8", "done", name = "beta"), en, WorkTime(lastTurnMs = 192_000))
        assertEquals(AlertText("Done · beta · 3m 12s", "nas/t8"), done)
    }
}
