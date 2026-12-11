package com.yorahm.core.transcript

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * D157 B: a transcript line with the words taken out, so a person can hand over what the app could not read without
 * handing over the conversation. Keys, kinds, ids, times, the Claude Code version and tool names stay; every other
 * text becomes "x". The same rules as tools/transcript-shapes.py (TranscriptShapeTest runs both), so a shape pasted
 * into an issue goes straight into a test sample (shapes-*.jsonl, D157 C).
 */
object TranscriptShape {
    private val json = Json { ignoreUnknownKeys = true }

    private val KEEP_KEYS = setOf(
        "type", "subtype", "role", "name", "stop_reason", "level", "id", "tool_use_id", "uuid", "parentUuid",
        "isMeta", "isSidechain", "isCompactSummary", "is_error", "version", "timestamp", "trigger",
    )

    /** A key that reads like a field name. Anything else (a path, a sentence used as a key) may be someone's data. */
    private val PLAIN_KEY = Regex("^[A-Za-z_][A-Za-z0-9_-]{0,39}$")
    private val TAG = Regex("""^\s*<([a-z-]+)""")
    private val COMMAND = Regex("<command-name>(.*?)</command-name>")

    /** The line's shape as one JSON line; null when it is not a JSON object. The helper's sctOffset is left out. */
    fun of(raw: String): String? {
        val o = parse(raw) ?: return null
        var out = blank(JsonObject(o - "sctOffset")) as JsonObject
        val message = out.obj("message")
        when (val content = o.obj("message")?.get("content")) {
            is JsonPrimitive -> if (content.isString) out = out.set("message", message!!.set("content", JsonPrimitive(userString(content.content))))
            is JsonArray -> out = out.set("message", message!!.set("content", JsonArray((message["content"] as JsonArray).map(::withoutInput))))
            else -> Unit
        }
        val prompt = o.obj("attachment")?.get("prompt")
        if (o.str("type") == "attachment" && prompt is JsonPrimitive && prompt.isString) {
            out = out.set("attachment", out.obj("attachment")!!.set("prompt", JsonPrimitive(userString(prompt.content))))
        }
        return out.toString()
    }

    /** A tool call's input, whatever its fields, as one blank command: field names of other tools say nothing the parser needs. */
    private fun withoutInput(b: JsonElement): JsonElement =
        if (b is JsonObject && b.str("type") == "tool_use") b.set("input", JsonObject(mapOf("command" to JsonPrimitive("x")))) else b

    /**
     * The kind of line, short enough to compare: type / subtype / attachment type / what the words sit in
     * (`str`, block types in `[…]`, keys in `{…}`). The line of 2026-12-04 = attachment/queued_command/[text,image].
     */
    fun signature(raw: String): String {
        val o = parse(raw) ?: return "bad-json"
        if (o.str("sct") == "bad") return "bad-json" // the helper's mark for a line that was not JSON
        val attachment = o.obj("attachment")
        val body = attachment?.get("prompt") ?: o.obj("message")?.get("content")
        return listOfNotNull(o.str("type") ?: "?", o.str("subtype"), attachment?.str("type"), body?.let(::kinds)).joinToString("/")
    }

    /** The Claude Code version that wrote the line. */
    fun version(raw: String): String? = parse(raw)?.str("version")

    /** What was wrong with a line the screen could not wholly show; null when nothing was. */
    fun why(line: HelperLine): OddWhy? = when (line) {
        is HelperLine.Unreadable -> OddWhy.Unreadable
        is HelperLine.Record -> when {
            line.salvaged -> OddWhy.Salvaged
            line.skipped > 0 -> OddWhy.Skipped(line.skipped)
            else -> null
        }
        else -> null
    }

    /** What was wrong with a line (D157); the app words it (D161). */
    sealed interface OddWhy {
        data object Unreadable : OddWhy

        /** Its shape changed; only its words were kept. */
        data object Salvaged : OddWhy

        /** [fields] fields the parser does not know were left out. */
        data class Skipped(val fields: Int) : OddWhy
    }

    /** The report's words, from the app's strings (D161). */
    interface ReportWords {
        fun why(why: OddWhy): String
        fun header(lines: Int): String
        val textLeftOut: String
        fun lines(n: Int): String
        val notJson: String
    }

    /** One kind of odd line in a conversation: what was wrong, which kind, how many, one shape. */
    data class Group(val why: OddWhy, val signature: String, val count: Int, val shape: String?)

    /** [odd] = each line's raw text with what the parser made of it. One group per kind, most first. */
    fun groups(odd: List<Pair<String, HelperLine>>): List<Group> =
        odd.mapNotNull { (raw, line) -> why(line)?.let { Triple(it, signature(raw), raw) } }
            .groupBy { it.first to it.second }
            .map { (k, v) -> Group(k.first, k.second, v.size, of(v.first().third)) }
            .sortedByDescending { it.count }

    /** The text Copy shape puts on the clipboard: a plain report a person can paste into an issue. */
    fun report(odd: List<Pair<String, HelperLine>>, words: ReportWords): String {
        val versions = odd.mapNotNull { version(it.first) }.distinct().sorted()
        val groups = groups(odd)
        return buildString {
            append(words.header(groups.sumOf { it.count }))
            if (versions.isNotEmpty()) append(" (Claude Code ${versions.joinToString(", ")})")
            append("\n").append(words.textLeftOut).append("\n")
            groups.forEachIndexed { i, g ->
                append("\n${i + 1}. ${words.why(g.why)} · ${g.signature} · ${words.lines(g.count)}\n")
                append(g.shape ?: words.notJson).append('\n')
            }
        }
    }

    private fun parse(raw: String): JsonObject? = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    private fun blank(v: JsonElement, key: String? = null): JsonElement = when (v) {
        is JsonPrimitive -> if (v.isString && key !in KEEP_KEYS) JsonPrimitive("x") else v
        is JsonArray -> JsonArray(v.map { blank(it) })
        is JsonObject -> {
            var hidden = 0
            JsonObject(v.entries.associate { (k, x) -> (if (PLAIN_KEY.matches(k)) k else "k${++hidden}") to blank(x, k) })
        }
    }

    /** A user-side string kept only as the tag skeleton the parser reads it by (channel, command, notification). */
    private fun userString(s: String): String {
        val tag = TAG.find(s)?.groupValues?.get(1)
        return when {
            tag == "channel" -> """<channel source="plugin:telegram:telegram" chat_id="1" message_id="1" user="1" ts="x">x</channel>"""
            tag == "task-notification" -> "<task-notification>\n<task-id>x</task-id>\n<status>completed</status>\n<summary>x</summary>\n</task-notification>"
            tag == "command-name" -> "<command-name>${COMMAND.find(s)?.groupValues?.get(1) ?: "/x"}</command-name>\n<command-message>x</command-message>\n<command-args></command-args>"
            tag != null -> "<$tag>x</$tag>"
            else -> "x"
        }
    }

    private fun kinds(e: JsonElement): String = when (e) {
        is JsonPrimitive -> if (e.isString) "str" else "value"
        is JsonArray -> e.map { (it as? JsonObject)?.str("type") ?: kinds(it) }.distinct().joinToString(",", "[", "]")
        is JsonObject -> e.keys.sorted().joinToString(",", "{", "}")
    }

    private fun JsonObject.set(key: String, value: JsonElement) = JsonObject(this + (key to value))
}
