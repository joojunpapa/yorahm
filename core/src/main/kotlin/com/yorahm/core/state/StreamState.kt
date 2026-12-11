package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.TerminalChange
import com.yorahm.core.hc.TerminalInfo

/** Events the stream skipped: `seq` jumped from [after] straight to [seen]. */
data class SeqGap(val after: Long, val seen: Long)

/**
 * Sessions as one connection (one machine's `hc events`) sees them. Immutable: [apply] returns the next state.
 *
 * [filtered] = the server-side jq filter of D53 is on; it drops events on purpose, so seq gaps mean nothing then.
 */
data class StreamState(
    val host: String,
    val filtered: Boolean = false,
    val lastSeq: Long? = null,
    val sessions: Map<String, Session> = emptyMap(),
    val gaps: List<SeqGap> = emptyList(),
    val skippedLines: Int = 0,
) {
    /** [nowMs] = when the app received the line; it dates state changes that hc sends without a time. */
    fun apply(message: HcMessage, nowMs: Long): StreamState = when (message) {
        is HcMessage.Snapshot -> copy(
            lastSeq = message.seq,
            sessions = message.terminals.filter { usableAddress(canonicalAddress(host, it.address)) }
                .associate { canonicalAddress(host, it.address) to it.toSession() },
        )
        is HcMessage.Event ->
            if (usableAddress(canonicalAddress(host, message.terminal))) seen(message.seq).copy(sessions = sessions.update(message, nowMs))
            else seen(message.seq).copy(skippedLines = skippedLines + 1)
        is HcMessage.Heartbeat -> seen(message.seq, heartbeat = true)
        is HcMessage.Unknown, is HcMessage.Malformed -> copy(skippedLines = skippedLines + 1)
    }

    private fun seen(seq: Long, heartbeat: Boolean = false): StreamState {
        val last = lastSeq ?: return copy(lastSeq = seq)
        // An event should be last+1; a heartbeat repeats the last emitted seq.
        val expected = if (heartbeat) last else last + 1
        val gap = if (!filtered && seq > expected) SeqGap(last, seq) else null
        return copy(lastSeq = maxOf(last, seq), gaps = if (gap == null) gaps else gaps + gap)
    }

    private fun Map<String, Session>.update(event: HcMessage.Event, nowMs: Long): Map<String, Session> {
        val address = canonicalAddress(host, event.terminal)
        val change = event.change
        if (change is TerminalChange.Removed) return this - address
        if (change is TerminalChange.Created) return this + (address to change.terminal.toSession())
        // An event for a terminal we have not seen (e.g. joined between created and its first status) starts empty.
        val before = this[address] ?: Session(address)
        val after = when (change) {
            is TerminalChange.Status -> before.copy(
                status = change.status,
                subtasks = change.records.toSubtasks(),
                changedAtMs = if (DisplayState.of(change.status) != before.state) nowMs else before.changedAtMs,
            )
            // A turn event marks a stop (blocked or done) and carries that state. In the background stream it is the
            // only news of the stop — status done/blocked are filtered out on the server (D53) — so it sets the state.
            // Live in the foreground the status event came first; same state, nothing changes.
            is TerminalChange.Turn -> {
                val status = (before.status ?: AgentStatus("claude-code", change.state)).let {
                    if (it.state == change.state) it else it.copy(state = change.state, msg = null, kind = null)
                }
                before.copy(
                    turn = change.turn,
                    status = status,
                    changedAtMs = if (DisplayState.of(status) != before.state) nowMs else before.changedAtMs,
                )
            }
            is TerminalChange.Title -> before.copy(title = change.title)
            is TerminalChange.Foreground -> before.copy(foreground = change.name, persona = personaOf(change.argv))
            is TerminalChange.Finished -> before.copy(alive = false)
            is TerminalChange.Other, is TerminalChange.Created, TerminalChange.Removed -> before
        }
        return this + (address to after)
    }

    private fun TerminalInfo.toSession() = Session(
        address = canonicalAddress(host, address),
        name = name,
        cwd = cwd,
        title = title,
        status = status,
        turn = turn,
        parent = parent?.let { canonicalAddress(host, it) },
        foreground = foreground?.name ?: argv.firstOrNull()?.substringAfterLast('/'),
        persona = personaOf(foreground?.argv ?: argv),
        alive = state == "live",
        subtasks = records.orEmpty().toSubtasks(),
        changedAtMs = statusMs,
        labels = labels,
        createdMs = createdMs,
    )

    private fun Map<String, AgentStatus>.toSubtasks() =
        entries.sortedBy { it.key }.map { (id, r) -> Subtask(id, r.state, r.title ?: r.msg ?: id) }
}
