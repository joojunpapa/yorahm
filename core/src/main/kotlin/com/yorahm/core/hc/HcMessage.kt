package com.yorahm.core.hc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * One line of `hc events --json`. The SSH layer splits the stream into complete lines; core never sees partial ones.
 *
 * `seq` is counted per connected server, not per terminal: one machine's stream relays another's sessions under its own numbering.
 */
sealed interface HcMessage {
    /** First line after connecting: every terminal the server knows, including ones relayed from other machines. */
    data class Snapshot(val seq: Long, val terminals: List<TerminalInfo>) : HcMessage

    data class Event(val seq: Long, val terminal: String, val change: TerminalChange) : HcMessage

    /** Sent every 15 s; `seq` is the last event seq the server emitted, so a gap shows up even when nothing changes. */
    data class Heartbeat(val seq: Long) : HcMessage

    /** Valid JSON that is not a message we model yet. Kept so callers can count it instead of failing the stream. */
    data class Unknown(val raw: String) : HcMessage

    data class Malformed(val raw: String, val reason: String) : HcMessage
}

sealed interface TerminalChange {
    /**
     * `status == null` means no agent reports status (a plain shell). [records] = the agent's background work
     * (subagents and `run_in_background` commands); each status event carries the whole current set.
     */
    data class Status(val status: AgentStatus?, val records: Map<String, AgentStatus> = emptyMap()) : TerminalChange

    data class Turn(val state: String, val turn: Int) : TerminalChange

    data class Title(val title: String) : TerminalChange

    data class Foreground(val name: String, val argv: List<String>) : TerminalChange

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
    val app: String,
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
)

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
    val turn: Int? = null,
    val parent: String? = null,
    val foreground: ForegroundInfo? = null,
    @SerialName("finished_ms") val finishedMs: Long? = null,
    @SerialName("exit_code") val exitCode: Int? = null,
    /** Free key=value marks (`hc run --label`); hc never reads them. SCT's own is `sct.place` (D144). */
    val labels: Map<String, String> = emptyMap(),
    @SerialName("created_ms") val createdMs: Long? = null,
)
