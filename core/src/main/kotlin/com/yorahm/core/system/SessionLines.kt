package com.yorahm.core.system

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.ForegroundInfo
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.TerminalInfo
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.CutOff
import com.yorahm.core.state.SessionConversation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A session system, as it introduces itself in its first line. [version] is null where nobody knows it. [can] = read, type, start, kill and
 * so on, in its own words ([Can.word]): what is not in there is never asked of it. One that does not run has no sessions, and tells them once
 * it does.
 */
data class SystemInfo(val name: String, val version: String?, val can: Set<String>, val running: Boolean)

/**
 * The lines of a session system that is not hc. It need not have a stream: the helpers on its machine make one out of what it lists, once a
 * second, so all of them say it in the same three ways.
 *
 *     {"system":"herdr","version":"0.9.5","can":["read","type"],"running":true,"terminals":[…]}    who speaks, and all its sessions
 *     {"session":{"address":"h.term_1","state":"live","status":{"state":"done"},"turn":1798004901100}}    one that is new or has changed
 *     {"removed":"h.term_1"}
 *
 * A system says only what it knows: what is left out of a record nobody knows, null says that there is none. An odd field counts as left
 * out, and an odd record takes none of the others in its list along. Where it says which session it is about, that one is known to be there
 * ([HcMessage.Listed.named]).
 */
object SessionLines {
    /** Never throws: a bad line from a machine must not end the stream. */
    fun parse(line: String): HcMessage.Whole = try {
        val root = Json.parseToJsonElement(line) as? JsonObject
        when {
            root == null -> null
            "terminals" in root -> listed(root)
            "session" in root -> record(root["session"])?.let(HcMessage::Told)
            else -> root.text("removed")?.let(HcMessage::Gone)
        } ?: HcMessage.Unread(line, "none of the three lines")
    } catch (e: IllegalArgumentException) { // SerializationException is an IllegalArgumentException
        HcMessage.Unread(line, e.message ?: e::class.simpleName.orEmpty())
    }

    private fun listed(root: JsonObject): HcMessage.Listed? {
        val system = SystemInfo(
            name = root.text("system") ?: return null,
            version = root.text("version"),
            can = root.texts("can")?.toSet() ?: return null,
            running = (root["running"] as? JsonPrimitive)?.booleanOrNull ?: return null,
        )
        val records = root["terminals"] as? JsonArray ?: return null
        val terminals = records.mapNotNull(::record)
        val named = records.mapNotNull { (it as? JsonObject)?.text("address") }.toSet() - terminals.map { it.address }.toSet()
        return HcMessage.Listed(system, terminals, unread = records.size - terminals.size, named)
    }

    /** Null where the two things are not there that every record has. */
    private fun record(of: JsonElement?): TerminalInfo? {
        val o = of as? JsonObject ?: return null
        val status = status(o["status"])
        return TerminalInfo(
            address = o.text("address") ?: return null,
            state = o.text("state")?.takeIf { it == "live" || it == "finished" } ?: return null,
            show = o.text("show")?.takeIf { it.isNotBlank() },
            name = o.text("name"), cwd = o.text("cwd"), title = o.text("title"), parent = o.text("parent"),
            foreground = (o["foreground"] as? JsonObject)?.let { front -> front.text("name")?.let { ForegroundInfo(it, front.texts("argv").orEmpty(), front.number("pid"), front.text("start")) } },
            status = status, untold = status == null && o["status"] !is JsonNull,
            records = (o["records"] as? JsonObject)?.entries?.mapNotNull { (id, of) -> status(of)?.let { id to it } }?.toMap(),
            turn = o.number("turn"), statusMs = o.number("status_ms"), createdMs = o.number("created_ms"),
            labels = (o["labels"] as? JsonObject)?.let { all -> all.keys.mapNotNull { name -> all.text(name)?.let { name to it } }.toMap() }.orEmpty(),
            can = o.texts("can")?.toSet(),
            cutOff = if (o.text("state") == "finished") when (o.text("cut_off")) {
                "restart" -> CutOff.RESTART
                "outside" -> CutOff.OUTSIDE
                else -> null
            } else null,
            conversation = conversation(o["conversation"]),
        )
    }

    private val conversationId = Regex("[A-Za-z0-9_-]{1,128}")

    private fun conversation(of: JsonElement?): SessionConversation? {
        val o = of as? JsonObject ?: return null
        val id = o.text("id")?.takeIf(conversationId::matches) ?: return null
        val agent = when (o.text("agent")) {
            "claude-code" -> AgentKind.CLAUDE
            "codex" -> AgentKind.CODEX
            "antigravity" -> AgentKind.ANTIGRAVITY
            else -> return null
        }
        return SessionConversation(agent, id)
    }

    private fun status(of: JsonElement?): AgentStatus? = (of as? JsonObject)?.let { o ->
        o.text("state")?.let { AgentStatus(o.text("app"), it, o.text("msg"), o.text("kind"), o.text("title")) }
    }

    private fun JsonElement.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.text(name: String) = this[name]?.text()
    private fun JsonObject.texts(name: String) = (this[name] as? JsonArray)?.mapNotNull { it.text() }
    private fun JsonObject.number(name: String) = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
}
