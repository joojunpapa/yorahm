package com.yorahm.core.hc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Turns one `hc events --json` line into an [HcMessage]. Never throws: input arrives from remote machines and a bad
 * line must not end the stream, so failures come back as [HcMessage.Malformed].
 */
object HcStreamParser {
    // hc adds fields over time; unknown ones are ignored rather than rejected.
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(line: String): HcMessage = try {
        val root = json.parseToJsonElement(line) as? JsonObject
        if (root == null) HcMessage.Malformed(line, "not a JSON object") else decode(line, root)
    } catch (e: IllegalArgumentException) { // SerializationException is an IllegalArgumentException
        HcMessage.Malformed(line, e.message ?: e::class.simpleName.orEmpty())
    }

    private fun decode(line: String, root: JsonObject): HcMessage {
        if ("terminals" in root) return snapshot(root)
        val params = root["params"]?.jsonObject
        return when (root["method"]?.jsonPrimitive?.contentOrNull) {
            // hc keeps 1,024 changes for a reader that does not keep up. After that it lets them go and sends the whole list again.
            "missed" -> snapshot(requireNotNull(params) { "missed without params" })
            "heartbeat" -> HcMessage.Heartbeat(requireNotNull(params?.get("seq")) { "heartbeat without seq" }.jsonPrimitive.long)
            "event" -> decodeEvent(requireNotNull(params) { "event without params" })
            else -> HcMessage.Unknown(line)
        }
    }

    private fun snapshot(list: JsonObject) = json.decodeFromJsonElement<SnapshotDto>(list).let { HcMessage.Snapshot(it.seq, it.terminals) }

    private fun decodeEvent(params: JsonObject): HcMessage.Event {
        val event = json.decodeFromJsonElement<EventDto>(params)
        val change = when (event.type) {
            "status" -> json.decodeFromJsonElement<StatusData>(event.data).let { TerminalChange.Status(it.status, it.records.orEmpty()) }
            "turn" -> json.decodeFromJsonElement<TurnData>(event.data).let { TerminalChange.Turn(it.state, it.turn) }
            "title" -> TerminalChange.Title(json.decodeFromJsonElement<TitleData>(event.data).title)
            "foreground" -> json.decodeFromJsonElement<ForegroundInfo>(event.data).let { TerminalChange.Foreground(it.name, it.argv, it.pid, it.start) }
            "created" -> TerminalChange.Created(json.decodeFromJsonElement<TerminalInfo>(event.data))
            "finished" -> json.decodeFromJsonElement<FinishedData>(event.data).let { TerminalChange.Finished(it.exitCode, it.reason) }
            "removed" -> TerminalChange.Removed
            else -> TerminalChange.Other(event.type, event.data)
        }
        return HcMessage.Event(event.seq, event.terminal, change)
    }

    @Serializable
    private class SnapshotDto(val seq: Long, val terminals: List<TerminalInfo>)

    @Serializable
    private class EventDto(val seq: Long, val terminal: String, val type: String, val data: JsonObject)

    @Serializable
    private class StatusData(val status: AgentStatus? = null, val records: Map<String, AgentStatus>? = null)

    @Serializable
    private class TurnData(val state: String, val turn: Long)

    @Serializable
    private class TitleData(val title: String)

    @Serializable
    private class FinishedData(@SerialName("exit_code") val exitCode: Int? = null, val reason: String? = null)
}
