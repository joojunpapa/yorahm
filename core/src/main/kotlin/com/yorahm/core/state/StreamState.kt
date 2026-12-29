package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.hc.TerminalChange
import com.yorahm.core.hc.TerminalInfo
import com.yorahm.core.hc.TerminalName
import com.yorahm.core.system.Can
import com.yorahm.core.system.SystemInfo

/** Events the stream skipped: `seq` jumped from [after] straight to [seen]. */
data class SeqGap(val after: Long, val seen: Long)

/**
 * Sessions as one stream (one machine's `hc events`, say) sees them. Immutable: [apply] returns the next state.
 *
 * [from] = the session system that it was asked of. What it tells of a terminal that has another system's name is not taken: a machine can have
 * several streams, and whoever puts them together ([mergeSessions]) could not tell which of two sessions with one address is meant.
 *
 * [filtered] = the server-side jq filter of D53 is on; it drops events on purpose, so seq gaps mean nothing then.
 *
 * How many sessions it holds, and how long the lists are that it keeps for each, is not for the machine alone to say (D187): one that went
 * on naming new ones would fill the phone's memory, and nobody would hear of the other machines any more. The limits are meant to lie far
 * beyond what anybody has.
 */
data class StreamState(
    val host: String,
    val filtered: Boolean = false,
    val lastSeq: Long? = null,
    /** The seq of the last whole list. An event from before it can still be on its way then, and is in the list already. */
    val listSeq: Long = 0,
    val sessions: Map<String, Session> = emptyMap(),
    val gaps: List<SeqGap> = emptyList(),
    val skippedLines: Int = 0,
    /** Who speaks here, as it said last. Null for hc, whose lines do not say. */
    val system: SystemInfo? = null,
    val from: SessionSystem = HcSystem,
) {
    /** Whether the system runs: hc if it has told anything, all others as they say it. Null as long as nothing has come that could be understood. */
    val running: Boolean? get() = system?.running ?: if (lastSeq != null) true else null

    /** [nowMs] = when the app received the line; it dates state changes that hc sends without a time. */
    fun apply(message: HcMessage, nowMs: Long): StreamState = when (message) {
        is HcMessage.Snapshot -> copy(
            lastSeq = message.seq,
            listSeq = message.seq,
            sessions = message.terminals.filter { own(it.address) }.associate { canonicalAddress(host, it.address) to it.toSession() }.limited(),
        )
        is HcMessage.Event ->
            if (message.seq < listSeq) this
            else if (own(message.terminal)) seen(message.seq).copy(sessions = sessions.update(message, nowMs).limited())
            else seen(message.seq).copy(skippedLines = skippedLines + 1)
        is HcMessage.Heartbeat -> seen(message.seq, heartbeat = true)
        is HcMessage.Unknown, is HcMessage.Malformed -> copy(skippedLines = skippedLines + 1)
        is HcMessage.Listed -> if (message.system.name != from.name) copy(skippedLines = skippedLines + 1) else {
            val (taken, odd) = message.terminals.partition { message.system.speaksFor(it.address) }
            // One whose record cannot be read is there all the same: it stays as it was known last, or it would look as if it had gone. More than
            // with the others cannot be done with it.
            val named = message.named.filter { message.system.speaksFor(it) }.map { canonicalAddress(host, it) }.toSet()
            val kept = sessions.filterKeys(named::contains).mapValues { (_, last) -> last.copy(system = message.system, can = Can.allowed(last.can, Can.of(message.system.can))) }
            copy(
                system = message.system,
                sessions = (kept + taken.associate { canonicalAddress(host, it.address) to it.toSession(message.system) }).limited(),
                skippedLines = skippedLines + message.unread + odd.size,
            )
        }
        is HcMessage.Told ->
            if (system == null || !system.speaksFor(message.terminal.address)) copy(skippedLines = skippedLines + 1)
            else copy(sessions = (sessions + (canonicalAddress(host, message.terminal.address) to message.terminal.toSession(system))).limited())
        is HcMessage.Gone -> copy(sessions = sessions - canonicalAddress(host, message.terminal))
        is HcMessage.Unread -> copy(skippedLines = skippedLines + 1)
    }

    /** One that does not pass on the sessions of other machines has nothing to say about them. */
    private fun SystemInfo.speaksFor(terminal: String) = own(terminal) && ('/' !in terminal || Can.RELAY.word in can)

    /**
     * What the phone can do with this session of [system]: what its adapter can, as far as the system can it too, and the session's own program.
     * To one of which nobody knows which program has the keys no words go: they are written for that program.
     */
    private fun TerminalInfo.allowed(system: SystemInfo) =
        Can.allowed(from.adapter.can, Can.of(system.can), can?.let(Can::of) ?: Can.ALL, if (foreground == null) Can.ALL - Can.WORDS else Can.ALL)

    /** A name that commands can take, and one of this system's, here or on a machine whose sessions it passes on. */
    private fun own(terminal: String) = usableAddress(canonicalAddress(host, terminal)) && TerminalName.letterOf(terminal.substringAfter('/')) == from.letter

    private fun seen(seq: Long, heartbeat: Boolean = false): StreamState {
        val last = lastSeq ?: return copy(lastSeq = seq)
        // An event should be last+1; a heartbeat repeats the last emitted seq.
        val expected = if (heartbeat) last else last + 1
        val gap = if (!filtered && seq > expected) SeqGap(last, seq) else null
        return copy(lastSeq = maxOf(last, seq), gaps = if (gap == null) gaps else (gaps + gap).takeLast(GAPS))
    }

    /** One that has ended gives way before one that has not. */
    private fun Map<String, Session>.limited(): Map<String, Session> =
        if (size <= SESSIONS) this else entries.sortedByDescending { it.value.alive }.take(SESSIONS).associate { it.toPair() }

    private fun Map<String, Session>.update(event: HcMessage.Event, nowMs: Long): Map<String, Session> {
        val address = canonicalAddress(host, event.terminal)
        val change = event.change
        if (change is TerminalChange.Removed) return this - address
        // The record has a name as well, which nobody has looked at ([own]). The two are always the same, unless somebody means harm.
        if (change is TerminalChange.Created) return this + (address to change.terminal.toSession().copy(address = address))
        // An event for a terminal we have not seen (e.g. joined between created and its first status) starts empty.
        val before = this[address] ?: Session(address)
        val after = when (change) {
            is TerminalChange.Status -> before.copy(
                status = change.status,
                asks = change.records.asking(),
                subtasks = change.records.toSubtasks(),
                changedAtMs = if (DisplayState.of(change.status) != before.state) nowMs else before.changedAtMs,
            )
            // A turn event marks a stop (blocked or done) and carries that state. In the background stream it is the
            // only news of the stop — status done/blocked are filtered out on the server (D53) — so it sets the state.
            // Live in the foreground the status event came first; same state, nothing changes.
            is TerminalChange.Turn -> {
                val status = (before.status ?: AgentStatus(state = change.state)).let { // which agent it is, nobody has said yet
                    if (it.state == change.state) it else it.copy(state = change.state, msg = null, kind = null)
                }
                before.copy(
                    turn = change.turn,
                    status = status,
                    changedAtMs = if (DisplayState.of(status) != before.state) nowMs else before.changedAtMs,
                )
            }
            is TerminalChange.Title -> before.copy(title = change.title)
            is TerminalChange.Foreground -> before.copy(foreground = change.name, persona = personaOf(change.argv), foregroundPid = change.pid, foregroundStart = change.start)
            is TerminalChange.Finished -> before.copy(alive = false)
            is TerminalChange.Other, is TerminalChange.Created, TerminalChange.Removed -> before
        }
        val sameStop = after.state == DisplayState.DONE && (before.state == DisplayState.BACKGROUND || before.sameStop)
        return this + (address to after.copy(sameStop = sameStop))
    }

    private fun TerminalInfo.toSession(system: SystemInfo? = null) = Session(
        address = canonicalAddress(host, address),
        name = name,
        cwd = cwd,
        title = title,
        status = status,
        asks = records.orEmpty().asking(),
        turn = turn,
        parent = parent?.let { canonicalAddress(host, it) },
        foreground = foreground?.name ?: argv.firstOrNull()?.substringAfterLast('/'),
        persona = personaOf(foreground?.argv ?: argv),
        alive = state == "live",
        subtasks = records.orEmpty().toSubtasks(),
        changedAtMs = statusMs,
        labels = if (labels.size <= LABELS) labels else labels.entries.take(LABELS).associate { it.toPair() },
        createdMs = createdMs,
        system = system,
        show = show,
        untold = untold,
        can = if (system == null) Can.HC else allowed(system),
        cutOff = cutOff,
        conversation = conversation,
        foregroundPid = foreground?.pid,
        foregroundStart = foreground?.start,
    )

    private fun Map<String, AgentStatus>.asking() = values.firstOrNull { it.state == "blocked" }

    private fun Map<String, AgentStatus>.toSubtasks() =
        entries.sortedBy { it.key }.take(SUBTASKS).map { (id, r) -> Subtask(id, r.state, r.title ?: r.msg ?: id) }

    internal companion object {
        const val SESSIONS = 1_000

        /** These two of one session. */
        const val SUBTASKS = 200
        const val LABELS = 100

        /** Of these the last ones stay. */
        const val GAPS = 100
    }
}
