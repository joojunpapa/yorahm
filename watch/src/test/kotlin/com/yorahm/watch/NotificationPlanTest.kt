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
    fun `it says why nothing can alert, because what helps differs`() {
        fun said(link: Link, words: NotificationWords) = NotificationPlan.ongoing(state.copy(links = state.links + ("server" to link)), config, Toggles(), words).warning
        for (link in listOf(Link.DOWN, Link.NOT_FOUND, Link.CONNECTING)) assertEquals("server disconnected — no alerts for now", said(link, en))
        assertEquals("No network — alerts are paused", said(Link.OFFLINE, en))
        assertEquals("server needs a VPN that isn't on — alerts are paused", said(Link.NEEDS_VPN, en))
        assertEquals("server can't be reached from here — alerts are paused", said(Link.AWAY, en))
        assertEquals("Another device has server's address — alerts are paused", said(Link.OTHER_KEY, en))
        assertEquals("server doesn't accept this phone from here — alerts are paused", said(Link.REFUSED, en))
        assertEquals("server: fingerprint not checked yet — no alerts", said(Link.UNCHECKED, en))
        assertEquals("server has no program that runs sessions — no alerts. You can install one in Settings", said(Link.NO_SYSTEM, en))
        assertEquals("네트워크에 연결되어 있지 않아 알림을 잠시 멈췄어요", said(Link.OFFLINE, ko))
        assertEquals("server 연결에 필요한 VPN이 꺼져 있어요 — 알림을 잠시 멈췄어요", said(Link.NEEDS_VPN, ko))
        assertEquals("여기서는 server에 연결할 수 없어요 — 알림을 잠시 멈췄어요", said(Link.AWAY, ko))
        assertEquals("server 주소에 다른 기기가 있어요 — 알림을 잠시 멈췄어요", said(Link.OTHER_KEY, ko))
        assertEquals("server: 여기서는 이 폰을 받지 않아요 — 알림을 잠시 멈췄어요", said(Link.REFUSED, ko))
        assertEquals("server: 아직 지문을 확인하지 않아 알림이 안 와요", said(Link.UNCHECKED, ko))
        assertEquals("server에 세션을 실행할 프로그램이 없어 알림이 안 와요. 설정에서 설치할 수 있어요", said(Link.NO_SYSTEM, ko))
        assertNull(said(Link.UP, en))
    }

    @Test
    fun `one session system of the background machine is silent beside another - its sessions cannot ring, and that is said`() {
        fun said(words: NotificationWords, mode: Mode = Mode.BACKGROUND, vararg systems: Pair<String, SystemState>) =
            NotificationPlan.ongoing(state.copy(mode = mode, sessions = emptyMap(), systems = mapOf("server" to systems.toMap(), "desk" to mapOf("hc" to SystemState.SILENT, "herdr" to SystemState.THERE))), config, Toggles(), words)
        val silent = arrayOf("hc" to SystemState.SILENT, "herdr" to SystemState.THERE)
        assertEquals("hc on server doesn't answer — no alerts from its sessions for now", said(en, Mode.BACKGROUND, *silent).warning)
        assertEquals("server의 hc에서 응답이 없어 그 세션 알림은 지금 안 와요", said(ko, Mode.BACKGROUND, *silent).warning)
        assertEquals(emptyList(), said(en, Mode.BACKGROUND, *silent).lines, "\"You'll hear\" would be half a truth")
        assertNull(said(en, Mode.BACKGROUND, "hc" to SystemState.THERE, "herdr" to SystemState.NOT_RUNNING).warning)
        assertNull(said(en, Mode.FOREGROUND, *silent).warning, "the list says it")
    }

    @Test
    fun `blocked alert carries the question, done says done`() {
        // the kind of answer first, then where
        val blocked = NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", msg = "approve Bash: touch probe.txt", name = "ha", kind = "permission"), ko)
        assertEquals(AlertText("답을 기다려요 · ha", "권한: Bash: touch probe.txt · nas/t9"), blocked)
        val asked = NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", msg = "Which color?", name = "ha", kind = "question"), ko)
        assertEquals("질문: Which color? · nas/t9", asked.text)
        val plan = NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", msg = "approve plan", name = "ha", kind = "permission"), ko)
        assertEquals("권한: plan · nas/t9", plan.text)
        assertEquals("확인이 필요해요 · nas/t9", NotificationPlan.alert(Alert("nas/t9", DisplayState.BLOCKED, 3), s("nas/t9", "blocked", name = "ha"), ko).text)
        val done = NotificationPlan.alert(Alert("nas/t8", DisplayState.DONE, 4), s("nas/t8", "done", name = "beta"), ko, WorkTime(lastTurnMs = 192_000))
        assertEquals(AlertText("끝났어요 · beta · 3m 12s", "nas/t8"), done)
        assertEquals(AlertText("끝났어요 · beta · 3m 12s", "D86 넣었어", "nas/t8"), NotificationPlan.withAnswer(done, "D86 넣었어"))
        // the start was not seen: no time
        assertEquals(AlertText("끝났어요 · n", "nas/t8"), NotificationPlan.alert(Alert("nas/t8", DisplayState.DONE, 4), s("nas/t8", "done"), ko, WorkTime()))
    }

    @Test
    fun `where it is says the name that the person knows from its own windows (D264)`() {
        fun shown(name: String?, state: String) = s("nas/h.term_1", state, msg = "approve Bash: ls", kind = "permission").copy(name = name, show = "w2:p1")
        fun said(name: String?, state: DisplayState) = NotificationPlan.alert(Alert("nas/h.term_1", state, 3), shown(name, state.name.lowercase()), en, WorkTime(lastTurnMs = 1_000))
        assertEquals(AlertText("Waiting for your answer · login", "Permission: Bash: ls · nas/w2:p1"), said("login", DisplayState.BLOCKED))
        assertEquals(AlertText("Waiting for your answer · nas/w2:p1", "Permission: Bash: ls · nas/w2:p1"), said(null, DisplayState.BLOCKED))
        assertEquals(AlertText("Done · login · 1s", "nas/w2:p1"), said("login", DisplayState.DONE))
        assertEquals(AlertText("Done · nas/w2:p1 · 1s", "nas/w2:p1 · background work left"), said(null, DisplayState.BACKGROUND))
        assertEquals(AlertText("Done · nas/h.term_1", "nas/h.term_1"), NotificationPlan.alert(Alert("nas/h.term_1", DisplayState.DONE, 3), null, en))
        val working = state.copy(sessions = mapOf("nas/h.term_1" to shown("login", "working")), workTimes = emptyMap())
        assertEquals(listOf("nas/w2:p1 login"), NotificationPlan.ongoing(working, config, Toggles(), en).lines)
    }

    @Test
    fun `the list says what a session waits for as the alerts do, without hc's words for a machine (D124)`() {
        fun line(state: String?, msg: String?, kind: String? = null, preview: Boolean = true, words: NotificationWords = ko) =
            rowLine(s("nas/t9", state, msg, kind = kind), msg.orEmpty(), preview, WaitingWords(words.permission, words.question, words.needsLook))
        assertEquals("권한: Update: /home/u/backup.sh", line("blocked", "approve Update: /home/u/backup.sh", "permission"))
        assertEquals("Permission: Update: /home/u/backup.sh", line("blocked", "approve Update: /home/u/backup.sh", "permission", words = en))
        assertEquals("권한: plan", line("blocked", "approve plan", "permission"))
        assertEquals("질문: Red or blue? (Red · Blue)", line("blocked", "answer: Red or blue?\n(Red · Blue)", "question"))
        assertEquals("trust this folder", line("blocked", "trust this folder", "permission"), "no such word before it")
        assertEquals("", line("blocked", null, "permission"), "nothing to say but that it waits, and the list's heading does")
        // Every other line is the agent's own, whatever it begins with.
        assertEquals("approve Bash: ls", line("working", "approve Bash: ls"))
        assertEquals(listOf("answer: 42", ""), listOf(true, false).map { line("done", "**answer:** `42`", preview = it) }, "the last answer (D239)")
        assertEquals("1 shell still running", line("working", "1 shell still running", preview = false))
        assertEquals("Look at the notes", rowLine(null, "Look at the notes", false, WaitingWords("", "", "")), "a task under a session")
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
