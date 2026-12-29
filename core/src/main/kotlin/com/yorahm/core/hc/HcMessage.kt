package com.yorahm.core.hc

import com.yorahm.core.state.CutOff
import com.yorahm.core.state.SessionConversation
import com.yorahm.core.system.SystemInfo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject

/**
 * One line of a session system's stream ([SessionSystem.parse]), in the terms of hc, the first of them. The SSH layer splits the
 * stream into complete lines; core never sees partial ones. All systems but hc say it in one way of their own ([Whole]).
 *
 * `seq` is counted per connected server, not per terminal: one machine's stream relays another's sessions under its own numbering.
 */
sealed interface HcMessage {
    /**
     * First line after connecting: every terminal the server knows, including ones relayed from other machines. It comes again
     * where the server has left changes out, in place of all that was told before.
     */
    data class Snapshot(val seq: Long, val terminals: List<TerminalInfo>) : HcMessage

    data class Event(val seq: Long, val terminal: String, val change: TerminalChange) : HcMessage

    /** Sent every 15 s; `seq` is the last event seq the server emitted, so a gap shows up even when nothing changes. */
    data class Heartbeat(val seq: Long) : HcMessage

    /** Valid JSON that is not a message we model yet. Kept so callers can count it instead of failing the stream. */
    data class Unknown(val raw: String) : HcMessage

    data class Malformed(val raw: String, val reason: String) : HcMessage

    /**
     * What every system says that is not hc ([com.yorahm.core.system.SessionLines]): never what has changed in a session, but the session as
     * it is now, in place of all that was told of it before. So a state and the number of its stop come together, and there is no `seq`.
     */
    sealed interface Whole : HcMessage

    /**
     * Who speaks, and all the sessions there are: the first line, and again whenever everything is to be told anew. [unread] = how many
     * records were none, [named] = the sessions that these were about, where that much could be read.
     */
    data class Listed(val system: SystemInfo, val terminals: List<TerminalInfo>, val unread: Int = 0, val named: Set<String> = emptySet()) : Whole

    /** One session, new or changed. */
    data class Told(val terminal: TerminalInfo) : Whole

    /** It has left the system's list. */
    data class Gone(val terminal: String) : Whole

    /** None of these. Apart from [Malformed] and [Unknown], so that whatever such a system says is seen to be no word of hc's. */
    data class Unread(val raw: String, val reason: String) : Whole
}

sealed interface TerminalChange {
    /**
     * `status == null` means no agent reports status (a plain shell). [records] = the agent's background work
     * (subagents and `run_in_background` commands); each status event carries the whole current set.
     */
    data class Status(val status: AgentStatus?, val records: Map<String, AgentStatus> = emptyMap()) : TerminalChange

    data class Turn(val state: String, val turn: Long) : TerminalChange

    data class Title(val title: String) : TerminalChange

    data class Foreground(val name: String, val argv: List<String>, val pid: Long? = null, val start: String? = null) : TerminalChange

    /** A terminal was started after the snapshot; carries the same fields as a snapshot entry. */
    data class Created(val terminal: TerminalInfo) : TerminalChange

    /** Its program ended (`reason` = "exited", "killed", …). The terminal stays listed until [Removed]. */
    data class Finished(val exitCode: Int?, val reason: String?) : TerminalChange

    data object Removed : TerminalChange

    /** Event types not modelled yet. */
    data class Other(val type: String, val data: JsonObject) : TerminalChange
}

/** hc OSC 7501 status (also the shape of each record). `state` stays a raw string; display mapping is D9. */
@Serializable
data class AgentStatus(
    /** What the program calls itself. Null where it has not said: of all of these only the state is always there. */
    val app: String? = null,
    val state: String,
    /** Progress or question text. Present while working too, not only when blocked. */
    val msg: String? = null,
    /** Why it is blocked: "permission" for a tool approval or the folder-trust prompt (D61, observed 2026-11-28). */
    val kind: String? = null,
    /** Set on records (background work) only: what the task is. */
    val title: String? = null,
)

@Serializable
data class ForegroundInfo(
    val name: String,
    val argv: List<String> = emptyList(),
    val pid: Long? = null,
    val start: String? = null,
)

/** The record of a session. In hc's lines a field that is left out means that there is none, in a whole record that nobody knows. */
@Serializable
data class TerminalInfo(
    val address: String,
    val name: String? = null,
    val cwd: String? = null,
    val state: String,
    val argv: List<String> = emptyList(),
    val status: AgentStatus? = null,
    /** Background work by id; hc leaves the field out when there is none. */
    val records: Map<String, AgentStatus>? = null,
    @SerialName("status_ms") val statusMs: Long? = null,
    val title: String? = null,
    val turn: Long? = null,
    val parent: String? = null,
    val foreground: ForegroundInfo? = null,
    @SerialName("finished_ms") val finishedMs: Long? = null,
    @SerialName("exit_code") val exitCode: Int? = null,
    /** Free key=value marks (`hc run --label`); hc never reads them. Yorahm's own is `yorahm.place` (D144, `sct.place` before 0.2.2). */
    val labels: Map<String, String> = emptyMap(),
    @SerialName("created_ms") val createdMs: Long? = null,

    // What only a whole record tells ([HcMessage.Whole]).
    /** What it is called in the system's own windows (`w2:p1`). It can change at any time, and is no word for a command. */
    @Transient val show: String? = null,
    /** Nobody knows what the program there does or whether it says so. Null as [status] alone means that it is a shell. */
    @Transient val untold: Boolean = false,
    /** What can be done with this one, where that is less than what its system can ([SystemInfo.can]). */
    @Transient val can: Set<String>? = null,
    /** Its program is gone, but not by its own end, and what it was about is known. */
    @Transient val cutOff: CutOff? = null,
    /** Which conversation it was in last. */
    @Transient val conversation: SessionConversation? = null,
)
