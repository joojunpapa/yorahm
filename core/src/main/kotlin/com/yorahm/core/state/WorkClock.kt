package com.yorahm.core.state

/**
 * Work time for one session (D21). Times are when the app saw the change, not hc's `status_ms`: that one moves on
 * every progress message (hcl pitfall) and relayed sessions may not carry it at all.
 *
 * [workingSinceMs] null while working = the app joined mid-turn, so the start is unknown.
 */
data class WorkTime(
    val working: Boolean = false,
    val workingSinceMs: Long? = null,
    val lastTurnMs: Long? = null,
    val lastAnswerAtMs: Long? = null,
) {
    fun elapsedMs(nowMs: Long): Long? = if (working) workingSinceMs?.let { nowMs - it } else null
}

/**
 * Feeds merged session states in arrival order. A turn starts on entering WORKING and ends on DONE, BACKGROUND, IDLE
 * or ERROR. BLOCKED keeps the clock running: the turn is not over, it is waiting for an answer.
 *
 * BACKGROUND ends the turn as DONE does (D139): the answer is there, and the hours a background shell may still take
 * are not work time. Claude waking when that work ends is WORKING again — a turn of its own; a DONE with no WORKING
 * seen since the BACKGROUND ends nothing a second time.
 */
fun WorkTime.observe(state: DisplayState, nowMs: Long, firstSight: Boolean = false): WorkTime = when (state) {
    DisplayState.WORKING ->
        if (working) this else copy(working = true, workingSinceMs = if (firstSight) null else nowMs)
    DisplayState.BLOCKED ->
        if (working) this else copy(working = true, workingSinceMs = null)
    DisplayState.DONE, DisplayState.BACKGROUND ->
        if (working) finish(nowMs).copy(lastAnswerAtMs = nowMs) else this
    DisplayState.IDLE, DisplayState.ERROR ->
        if (working) finish(nowMs) else this
    DisplayState.UNKNOWN, DisplayState.NO_AGENT -> this
}

private fun WorkTime.finish(nowMs: Long) =
    copy(working = false, lastTurnMs = workingSinceMs?.let { nowMs - it }, workingSinceMs = null)

/**
 * When the last answer came, for the list's "since the last answer" — only while the session sits
 * answered: done, or done but for its background work (D139).
 * The switch the app saw live, else hc's status_ms from the snapshot (the session's [Session.changedAtMs]).
 */
fun answeredAtMs(session: Session, work: WorkTime?): Long? =
    if (!session.state.answered) null else work?.lastAnswerAtMs ?: session.changedAtMs

/** 45s · 12m · 3h · 2d — whole units, rounded down (s, m, h, d). */
fun ago(ms: Long): String {
    val s = maxOf(0L, ms) / 1000
    return when {
        s < 60 -> "${s}s"
        s < 3_600 -> "${s / 60}m"
        s < 86_400 -> "${s / 3_600}h"
        else -> "${s / 86_400}d"
    }
}

/** 45s · 3m 12s · 1h 5m 3s — how long a turn took, for the done alert (h m s). */
fun hms(ms: Long): String {
    val s = maxOf(0L, ms) / 1000
    return listOf(s / 3_600 to "h", (s / 60) % 60 to "m", s % 60 to "s").filter { it.first > 0 }
        .joinToString(" ") { "${it.first}${it.second}" }.ifEmpty { "0s" }
}
