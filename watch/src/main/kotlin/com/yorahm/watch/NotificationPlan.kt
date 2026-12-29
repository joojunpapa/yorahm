package com.yorahm.watch

import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import com.yorahm.core.state.cleanPreview
import com.yorahm.core.state.hms
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.promptOf

/** What the ongoing notification shows (D15). The service only draws it. */
data class Ongoing(
    val title: String,
    val lines: List<String>,
    /** Start of the longest-running turn: the notification counts up from here by itself, no redraws (D15). */
    val chronoStartMs: Long?,
    /** D47: in the background with the background machine down nothing can alert — said in the notification, not hidden. */
    val warning: String?,
)

/**
 * One alert notification (D16): who, what, and the question when blocked (D20 — status.msg). [sub] = the small line
 * above it, once the answer's opening line took the text's place (D124).
 */
data class AlertText(val title: String, val text: String, val sub: String? = null)

/**
 * The notifications' words (D161), each a format string from the app's strings (values/strings_notifications.xml,
 * Korean in values-ko): the app reads them in the person's language, the tests read the same files.
 */
data class NotificationWords(
    val linkDown: String, val keepingWhy: String, val working: String, val waiting: String, val keeping: String,
    val linked: String, val waitingTitle: String, val needsLook: String, val done: String, val backgroundLeft: String,
    val permission: String, val question: String,
    /** Why nothing can alert, where it is not simply that the background machine does not answer. */
    val offline: String, val needsVpn: String, val away: String, val otherKey: String, val refused: String, val unchecked: String,
    val noSystem: String,
    /** The machine answers, and one of its session systems does not. */
    val systemSilent: String,
)

/**
 * What a session waits for, in the person's words. hc's line for it begins with a word for a machine, 「approve 」 or 「answer: 」, and one of the
 * two format strings takes its place. [needsLook] = where hc has no line. The list says it as the alerts do.
 */
data class WaitingWords(val permission: String, val question: String, val needsLook: String) {
    fun of(s: Session): String = when (val p = promptOf(s)) {
        is Prompt.Permission -> permission.format(p.what)
        is Prompt.Plan -> permission.format(p.what)
        is Prompt.Question -> question.format(p.msg ?: needsLook)
        else -> s.status?.msg?.takeIf { it.isNotBlank() } ?: needsLook
    }
}

/**
 * The line under a session in the list; [msg] = hc's (BoardRow): what it waits for, the beginning of its last answer unless the person wants
 * none ([preview], D239), or what it does. Empty: there is none.
 */
fun rowLine(session: Session?, msg: String, preview: Boolean, waiting: WaitingWords): String = when {
    msg.isBlank() -> ""
    session?.state == DisplayState.BLOCKED -> waiting.of(session).replace('\n', ' ')
    session?.state == DisplayState.DONE -> if (preview) cleanPreview(msg) else ""
    else -> msg
}

object NotificationPlan {
    /** A session whose answer is finished while its background work runs (D139) is not working: not counted, not timed. */
    fun ongoing(state: WatchState, config: WatchConfig, toggles: Toggles, words: NotificationWords): Ongoing {
        val warning = when {
            state.backgroundBlind(config) -> blind(state.links[config.backgroundHost], words).format(config.backgroundHost)
            state.mode == Mode.BACKGROUND -> state.silent(config.backgroundHost).takeIf { it.isNotEmpty() }?.let { words.systemSilent.format(config.backgroundHost, it.joinToString(", ")) }
            else -> null
        }
        val idle = idleTitle(state, config, words)
        // "Keeping the connection" alone does not say why it stays (2026-12-04) — unless the link is down, then the warning speaks.
        val idleLines = if (state.mode == Mode.BACKGROUND && warning == null) listOf(words.keepingWhy) else emptyList()
        if (!toggles.showWorking) return Ongoing(idle, idleLines, null, warning)
        val working = state.sessions.values.filter { it.alive && it.state == DisplayState.WORKING }.sortedBy { it.address }
        val waiting = state.sessions.values.count { it.alive && it.state == DisplayState.BLOCKED }
        val title = buildList {
            if (working.isNotEmpty()) add(words.working.format(working.size))
            if (waiting > 0) add(words.waiting.format(waiting))
            if (isEmpty()) add(idle)
        }.joinToString(" · ")
        val starts = working.mapNotNull { state.workTimes[it.address]?.workingSinceMs }
        return Ongoing(title, if (title == idle) idleLines else working.map { label(it) }, starts.minOrNull(), warning)
    }

    /** The cause, because what helps differs: the VPN, the network, the PC — or nothing but going home. */
    private fun blind(link: Link?, words: NotificationWords): String = when (link) {
        Link.OFFLINE -> words.offline
        Link.NEEDS_VPN -> words.needsVpn
        Link.AWAY -> words.away
        Link.OTHER_KEY -> words.otherKey
        Link.REFUSED -> words.refused
        Link.UNCHECKED -> words.unchecked
        Link.NO_SYSTEM -> words.noSystem
        Link.DOWN, Link.NOT_FOUND, Link.CONNECTING, Link.CLOSED, Link.UP, null -> words.linkDown
    }

    /**
     * In the background only the background machine is linked on purpose (D47) — "Connected 1/3" read as two machines
     * down, so it names that machine instead. A word for watching read as creepy (2026-12-04, D170): it says what it does.
     */
    private fun idleTitle(state: WatchState, config: WatchConfig, words: NotificationWords): String =
        if (state.mode == Mode.BACKGROUND) words.keeping.format(config.backgroundHost)
        else words.linked.format(state.links.count { it.value == Link.UP }, state.links.size)

    /**
     * Alerts that no longer hold (2026-12-02): a session that went back to work after its done or waiting alert —
     * someone answered or sent more, or Claude woke for its finished background work (D139) — or whose program ended.
     * Its alert goes; the ongoing notification counts it as working. A session missing from the view is left alone:
     * its machine's link may just have dropped.
     */
    fun stale(before: Map<String, Session>, after: Map<String, Session>): Set<String> =
        before.keys.filterTo(mutableSetOf()) { address ->
            val now = after[address] ?: return@filterTo false
            !now.alive || (now.state == DisplayState.WORKING && before.getValue(address).state != DisplayState.WORKING)
        }

    /** D99: the session on screen right now does not ring — the person is already looking at it. */
    fun shouldAlert(alert: Alert, viewing: Set<String>): Boolean = alert.address !in viewing

    fun alert(alert: Alert, session: Session?, words: NotificationWords, work: WorkTime? = null): AlertText {
        val who = session?.let { label(it) } ?: alert.address
        val where = session?.shown ?: alert.address
        return when (alert.state) {
            // What kind of answer it wants, then the words — and where, like the done alert.
            DisplayState.BLOCKED -> AlertText(
                words.waitingTitle.format(session?.name ?: where),
                listOf(session?.let(WaitingWords(words.permission, words.question, words.needsLook)::of) ?: words.needsLook, where).joinToString(" · "),
            )
            // Who and how long in the title, where in the text (2026-12-02 evening: the small line above was easy to
            // miss) — the answer's opening line later takes the text, the address moves up (withAnswer, D124).
            // A turn the app did not see start (begun before it connected) has no time.
            DisplayState.DONE -> AlertText(doneTitle(session?.name ?: where, work, words), where)
            // D139: the answer is there like any done one; the text says the session is not quite idle yet.
            DisplayState.BACKGROUND -> AlertText(doneTitle(session?.name ?: where, work, words), "$where · ${words.backgroundLeft}")
            else -> AlertText(who, alert.state.name)
        }
    }

    private fun doneTitle(who: String, work: WorkTime?, words: NotificationWords): String =
        listOfNotNull(words.done, who, work?.lastTurnMs?.let(::hms)).joinToString(" · ")

    /** D124: the answer's opening line in front, like a message; the address moves to the line above. */
    fun withAnswer(done: AlertText, answer: String): AlertText = done.copy(text = answer, sub = done.text)

    private fun label(s: Session) = listOfNotNull(s.shown, s.name).joinToString(" ")
}
