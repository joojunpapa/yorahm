package com.yorahm.core.transcript

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** One output line of transcript.py. */
sealed interface HelperLine {
    /** [window] = what the machine sets for that Claude Code's auto-compact window (D191). */
    data class Resolved(val pid: Int, val sessionId: String, val cwd: String?, val exists: Boolean, val window: CompactWindow = CompactWindow()) : HelperLine

    /** No conversation to show: [why] = terminal · no-program · no-claude · session-id. */
    data class NotFound(val why: String) : HelperLine

    data class Page(val from: Long, val to: Long, val size: Long) : HelperLine

    /** A subagent of the session (D22): `<sessionId>/<agentId>` opens its transcript. */
    data class Subagent(val agentId: String, val description: String?, val agentType: String?, val finished: Boolean)
    data class Subagents(val list: List<Subagent>) : HelperLine

    /** The opening line of the session's last answer (D124); null when it has none. */
    data class Last(val text: String?) : HelperLine

    /** The follower stopped: the session changed (/clear) or Claude Code ended. Find the transcript again. */
    data class Moved(val why: String) : HelperLine

    /**
     * A transcript line the app understood (possibly with nothing to draw — [entries] empty). [skipped] = content
     * blocks of a kind the parser does not know, left out (counted like unreadable lines, D62).
     */
    data class Record(
        val offset: Long, val entries: List<Entry>, val skipped: Int = 0,
        /** On a reply: the model and effort it ran with (D103 shows the session's current ones). */
        val model: String? = null, val effort: String? = null,
        /** On a reply: tokens in the context at that request (usage: input + cache creation + cache read + output) — D83. */
        val contextTokens: Long? = null,
        /** D157 A: a line in a shape the parser did not expect, whose words were found anyway — counted like [skipped]. */
        val salvaged: Boolean = false,
    ) : HelperLine

    /** A line the app could not read: counted on screen so a format change is not silent (D62). */
    data class Unreadable(val offset: Long?, val type: String?) : HelperLine
}

/** What one transcript line says, in the app's terms. */
sealed interface Entry {
    /** [via] = the channel it came through (`telegram`), null when typed. [changed]: found in an unexpected shape (D157 A). */
    data class UserText(val text: String, val via: String?, val changed: Boolean = false) : Entry
    /** The files behind the pictures of the message just before — Claude Code's `[Image: source: …]` note. */
    data class UserPictures(val paths: List<String>) : Entry
    data class AssistantText(val messageId: String, val text: String, val changed: Boolean = false) : Entry
    data class Thinking(val messageId: String, val summary: String? = null) : Entry
    data class ToolUse(val id: String, val name: String, val summary: String) : Entry
    data class ToolResult(val toolUseId: String, val text: String, val isError: Boolean) : Entry
    /** Something that happened beside the conversation: a background task ended, a local command's output. */
    /** [text] = what Claude Code printed; empty for the other kinds, which the app words (D161). */
    data class Notice(val text: String, val kind: NoteKind = NoteKind.PRINTED) : Entry
    data class Command(val name: String) : Entry
    data object Compacted : Entry
    /** A turn ended: how long it took, and when ([atMs], from the record's timestamp) — D21. */
    /** [ms] null: how long is not known, for its beginning is on an earlier page. */
    data class TurnTook(val ms: Long?, val atMs: Long?) : Entry
}

/**
 * Reads Claude Code's transcript records (an undocumented format — D62). Never throws: a line it cannot read becomes
 * [HelperLine.Unreadable]. Known record kinds with nothing to draw become empty records, not unreadable ones.
 * Shapes measured 2026-12-01 on Claude Code 2.1.332–333.
 */
object TranscriptParser {
    private val json = Json { ignoreUnknownKeys = true }

    // Kinds the helper lets through that carry nothing for the screen (ai-title: hc already gives the title).
    private val QUIET = setOf("ai-title", "custom-title", "summary", "agent-name", "pr-link")

    /** Must equal transcript.py SHOWN and BLOCKS (TranscriptSetsTest) — the daily watch judges by those. */
    internal val knownTypes = setOf("user", "assistant", "system", "attachment") + QUIET
    internal val knownBlocks = mapOf(
        "assistant" to setOf("text", "thinking", "redacted_thinking", "tool_use", "server_tool_use"),
        "user" to setOf("tool_result", "text", "image", "document"),
    )

    /** [sidechain]: reading a subagent's own transcript, where every record is marked isSidechain (D22). */
    fun parse(line: String, sidechain: Boolean = false): HelperLine = try {
        val root = json.parseToJsonElement(line) as? JsonObject
        if (root == null) HelperLine.Unreadable(null, null) else decode(root, sidechain)
    } catch (e: RuntimeException) { // bad JSON, or a helper line missing a field
        HelperLine.Unreadable(null, null)
    }

    private fun decode(o: JsonObject, sidechain: Boolean): HelperLine {
        when (o.str("sct")) {
            null -> Unit
            "resolved" -> return HelperLine.Resolved(o.int("pid")!!, o.str("sessionId")!!, o.str("cwd"), o.bool("exists") ?: false, compactWindow(o["window"]))
            "none" -> return HelperLine.NotFound(o.str("why") ?: "?")
            "page" -> return HelperLine.Page(o.long("from")!!, o.long("to")!!, o.long("size")!!)
            "switch", "gone" -> return HelperLine.Moved(o.str("sct")!!)
            "last" -> return HelperLine.Last(o.str("text"))
            "subagents" -> return HelperLine.Subagents((o["list"] as JsonArray).map { e ->
                val a = e as JsonObject
                HelperLine.Subagent(a.str("agentId")!!, a.str("description"), a.str("agentType"), a.bool("finished") == true)
            })
            else -> return HelperLine.Unreadable(o.long("sctOffset"), "sct:" + o.str("sct"))
        }
        val offset = o.long("sctOffset")
        val type = o.str("type")
        val entries = try {
            if (o.bool("isSidechain") == true && !sidechain) emptyList() else entries(type, o)
        } catch (e: RuntimeException) { // a known kind in an unexpected shape
            null
        }
        val salvaged = if (entries == null && offset != null) salvage(type, o, offset) else null
        if (offset == null || (entries ?: salvaged) == null) return HelperLine.Unreadable(offset, type)
        val model = if (type == "assistant") o.obj("message")?.str("model") else null
        val usage = if (model != null) o.obj("message")?.obj("usage") else null
        val tokens = usage?.let { u -> listOf("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens", "output_tokens").sumOf { u.long(it) ?: 0L } }
        return HelperLine.Record(
            offset, entries ?: salvaged!!, skippedBlocks(type, o), model, if (model != null) o.str("effort") else null, tokens,
            salvaged = salvaged != null,
        )
    }

    /**
     * D157 A: a line that holds someone's words but not in the shape read above. Dropping it lost a photo message
     * (2026-12-04) — so its words are looked for wherever they sit, shown, and marked. The hiding rules
     * (channel, tags, isMeta) still apply. Null when no words are found: it stays unreadable.
     */
    private fun salvage(type: String?, o: JsonObject, offset: Long): List<Entry>? {
        val queued = o.obj("attachment")?.takeIf { type == "attachment" && it.str("type") == "queued_command" }
        val found = when (type) {
            "user", "assistant" -> words(o["message"])
            "attachment" -> queued?.let(::words).orEmpty()
            else -> emptyList()
        }
        if (found.isEmpty()) return null
        val text = found.joinToString("\n")
        if (type == "assistant") return listOf(Entry.AssistantText(o.obj("message")?.str("id") ?: "salvaged:$offset", text, changed = true))
        val meta = (queued ?: o).bool("isMeta") == true
        return userString(text, meta).map { if (it is Entry.UserText) it.copy(changed = true) else it }
    }

    /** Marks for a picture or a file inside the text; the app shows them in the person's language (D161). */
    const val PICTURE = "[image]"
    const val FILE = "[file]"

    private val NOT_WORDS = setOf("tool_use", "server_tool_use", "tool_result", "thinking", "redacted_thinking")
    private val WORD_KEYS = listOf("text", "content", "prompt")

    /** Strings under text·content·prompt at any depth, a mark for each picture or file; tool calls and thinking left out. */
    private fun words(e: JsonElement?): List<String> = when (e) {
        is JsonPrimitive -> listOfNotNull(e.contentOrNull?.takeIf { e.isString && it.isNotBlank() })
        is JsonArray -> e.flatMap(::words)
        is JsonObject -> when (e.str("type")) {
            "image" -> listOf(PICTURE)
            "document" -> listOf(FILE)
            in NOT_WORDS -> emptyList()
            else -> WORD_KEYS.flatMap { words(e[it]) }
        }
        null -> emptyList()
    }

    /** null = a kind this parser does not know. */
    private fun entries(type: String?, o: JsonObject): List<Entry>? = when (type) {
        "user" -> user(o)
        "assistant" -> assistant(o.obj("message")!!)
        "system" -> when (o.str("subtype")) {
            "compact_boundary" -> listOf(Entry.Compacted)
            "turn_duration" -> listOfNotNull(o.long("durationMs")?.let { Entry.TurnTook(it, o.str("timestamp")?.let(::epochMs)) })
            // Claude Code 2.1.33x writes / commands and what they print here, not as user lines (/context, /model —
            // the app showed nothing for them, D119 B, 2026-12-02); the same tags as the user lines.
            "local_command" -> o.str("content")?.let { localCommand(it) } ?: emptyList()
            // Said to the person beside any answer: 「Unknown command: /effrt. Did you mean /effort?」, and nothing else is written of that
            // command; 「Usage limit reached · continuing automatically at 3pm」.
            "informational" -> listOfNotNull(o.str("content")?.takeIf { it.isNotBlank() && o.bool("isMeta") != true }?.let { Entry.Notice(it) })
            else -> emptyList() // away_summary, …: nothing for the conversation
        }
        "attachment" -> {
            val a = o.obj("attachment")!!
            if (a.str("type") != "queued_command") emptyList()
            // A message sent while Claude works: a string, or blocks when it carries pictures (2.1.33x, 2026-12-04 —
            // photos and words went missing while the parser read only the string).
            else when (val prompt = a["prompt"]) {
                is JsonArray -> userBlocks(prompt.map { it as JsonObject }, a.bool("isMeta") == true)
                else -> userString(a.str("prompt")!!, a.bool("isMeta") == true)
            }
        }
        in QUIET -> emptyList()
        else -> null
    }

    private fun skippedBlocks(type: String?, o: JsonObject): Int {
        val known = knownBlocks[type] ?: return 0
        val content = o.obj("message")?.get("content") as? JsonArray ?: return 0
        return content.count { (it as? JsonObject)?.str("type") !in known }
    }

    private fun user(o: JsonObject): List<Entry> {
        if (o.bool("isCompactSummary") == true) return emptyList() // the compact_boundary record marks the spot
        return when (val content = o.obj("message")!!["content"]) {
            is JsonPrimitive -> userString(content.content, o.bool("isMeta") == true)
            is JsonArray -> {
                val blocks = content.map { it as JsonObject }
                val results = blocks.filter { it.str("type") == "tool_result" }.map {
                    Entry.ToolResult(it.str("tool_use_id")!!, text(it["content"]), it.bool("is_error") == true)
                }
                // isMeta holds for blocks too: a loaded skill's text and a pasted picture's source path come as text
                // blocks marked isMeta (2.1.33x) — words for the model, not the person's (2026-12-05, a skill's text
                // showed as the person's message).
                results + userBlocks(blocks, o.bool("isMeta") == true)
            }
            else -> error("user content")
        }
    }

    /** What the person sent as blocks: their words, with a mark for each picture or file. */
    private fun userBlocks(blocks: List<JsonObject>, meta: Boolean): List<Entry> {
        val words = blocks.mapNotNull {
            when (it.str("type")) {
                "text" -> it.str("text")
                "image" -> PICTURE
                "document" -> FILE
                else -> null
            }
        }
        return if (words.isEmpty()) emptyList() else userString(words.joinToString("\n"), meta)
    }

    private val PICTURE_SOURCE = Regex("""^\[Image: source: (.+)\]$""")

    /**
     * 2026-12-17: a picture sent from the phone becomes `[Image #n]` in the message, and its file only shows in the
     * model-only note after it. Hiding model-only notes (2026-12-05) took the pictures' cards away with them.
     */
    private fun pictureSources(raw: String): List<Entry>? {
        val lines = raw.lines().map(String::trim).filter(String::isNotEmpty)
        val paths = lines.map { PICTURE_SOURCE.matchEntire(it)?.groupValues?.get(1)?.trim() ?: return null }
        return if (paths.isEmpty()) null else listOf(Entry.UserPictures(paths))
    }

    private val TAGGED = Regex("""^\s*<([a-z-]+)[\s>]""")
    private val CHANNEL = Regex("""<channel\s+source="([^"]*)"[^>]*>(.*?)</channel>""", RegexOption.DOT_MATCHES_ALL)
    private val REMINDER = Regex("""<system-reminder>.*?</system-reminder>""", RegexOption.DOT_MATCHES_ALL)
    private val PASTED = Regex("""</?pasted[^>]*>""")
    private const val INTERRUPTED = "[Request interrupted by user"

    /** A user-side string: typed text, a channel message, or one of Claude Code's tagged notes. */
    private fun userString(raw: String, meta: Boolean): List<Entry> {
        CHANNEL.find(raw)?.let { m ->
            return listOf(Entry.UserText(m.groupValues[2].trim(), m.groupValues[1].substringAfterLast(':')))
        }
        if (meta) return pictureSources(raw) ?: emptyList() // reminders and caveats Claude Code adds for the model
        return when (TAGGED.find(raw)?.groupValues?.get(1)) {
            "command-name", "bash-input", in PRINTED -> localCommand(raw)
            "local-command-caveat", "system-reminder" -> emptyList()
            "task-notification" -> listOf(tag(raw, "summary")?.let { Entry.Notice(plain(it)) } ?: Entry.Notice("", NoteKind.BACKGROUND_TASK))
            // Claude Code records a stop as a user line (「[Request interrupted by user…]」) — it is a note, not a message.
            else -> if (raw.startsWith(INTERRUPTED)) listOf(Entry.Notice("", NoteKind.INTERRUPTED))
            else PASTED.replace(REMINDER.replace(raw, ""), "").trim().takeIf { it.isNotEmpty() }?.let { listOf(Entry.UserText(it, null)) } ?: emptyList()
        }
    }

    private val ANSI = Regex("\u001B\\[[0-9;]*[A-Za-z]")
    private val NAMED = Regex("(`+)(.+?)\\1")
    private val PRINTED = listOf("local-command-stdout", "local-command-stderr", "bash-stdout", "bash-stderr")

    /** A / command, or one that somebody at the desk gave the shell (「!ls」), as a marker; what either has printed as a note. */
    private fun localCommand(raw: String): List<Entry> = when (TAGGED.find(raw)?.groupValues?.get(1)) {
        "command-name" -> listOf(Entry.Command(tag(raw, "command-name") ?: "?"))
        "bash-input" -> listOf(Entry.Command("! " + tag(raw, "bash-input").orEmpty()))
        else -> PRINTED.mapNotNull { by -> tag(raw, by)?.let { printed(it, shell = by.startsWith("bash")) }?.takeIf(String::isNotEmpty)?.let { Entry.Notice(it) } }
    }

    /**
     * As it stands on the terminal: without colours, and without the backticks that Claude Code puts round a name (「Kept model as `Haiku 5.5`」;
     * two of them where the name has one itself) and draws bold. What the [shell] printed it leaves as it is.
     */
    private fun printed(text: String, shell: Boolean): String {
        val words = ANSI.replace(text, "")
        return plain(if (shell) words else NAMED.replace(words) { it.groupValues[2].removeSurrounding(" ") }).trim()
    }

    /** Claude Code writes the words of a notice, of an error and of the shell as XML: 「make &amp;&amp; make test」. */
    private fun plain(xml: String) = xml.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun assistant(message: JsonObject): List<Entry> {
        val id = message.str("id")!!
        return (message["content"] as JsonArray).mapNotNull { element ->
            val b = element as JsonObject
            when (b.str("type")) {
                "text" -> Entry.AssistantText(id, b.str("text")!!)
                "thinking", "redacted_thinking" -> Entry.Thinking(id)
                "tool_use", "server_tool_use" -> Entry.ToolUse(b.str("id")!!, b.str("name")!!, ToolSummary.of(b.str("name")!!, b.obj("input")))
                else -> null
            }
        }
    }

    private fun tag(s: String, name: String): String? =
        Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(s)?.groupValues?.get(1)?.trim()

    /** Tool output: a string, or blocks of text and images. */
    private fun text(content: JsonElement?): String = when (content) {
        null -> ""
        is JsonPrimitive -> content.contentOrNull.orEmpty()
        is JsonArray -> content.joinToString("\n") { b ->
            (b as? JsonObject)?.let { if (it.str("type") == "image") PICTURE else it.str("text") }.orEmpty()
        }
        else -> ""
    }
}

private fun epochMs(iso: String): Long? = runCatching { java.time.Instant.parse(iso).toEpochMilli() }.getOrNull()

/** claude-sonnet-5-5 → Sonnet 5.5 (what Claude Code prints); unknown shapes come back as they are. */
fun modelName(id: String): String {
    val m = Regex("""^claude-([a-z]+)-(\d+)-(\d+)""").find(id) ?: return id
    return m.groupValues[1].replaceFirstChar { it.uppercase() } + " " + m.groupValues[2] + "." + m.groupValues[3]
}

/** The one line that says what a tool call did (D13). */
object ToolSummary {
    private val KEY = mapOf(
        "Bash" to "command", "Read" to "file_path", "Edit" to "file_path", "Write" to "file_path",
        "NotebookEdit" to "notebook_path", "Grep" to "pattern", "Glob" to "pattern", "WebFetch" to "url",
        "WebSearch" to "query", "Task" to "description", "Agent" to "description", "Skill" to "skill",
    )

    fun of(name: String, input: JsonObject?): String {
        if (input == null) return ""
        // MCP tools by their own name (mcp__plugin_telegram_telegram__reply → reply). Without a key the first text
        // field would be shown — for a Telegram reply that is the chat id, not the message.
        val key = KEY[name] ?: MCP_KEY[name.substringAfterLast("__")].takeIf { name.startsWith("mcp__") }
        val chosen = key?.let { input.str(it) } ?: input.values.firstNotNullOfOrNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
        return chosen?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(MAX).orEmpty()
    }

    /** mcp__plugin_telegram_telegram__reply → reply (telegram). */
    fun displayName(name: String): String {
        if (!name.startsWith("mcp__")) return name
        val parts = name.removePrefix("mcp__").split("__")
        val server = parts.first().removePrefix("plugin_").substringAfterLast('_')
        return if (parts.size < 2) name else "${parts.last()} ($server)"
    }

    private val MCP_KEY = mapOf("reply" to "text", "edit_message" to "text", "react" to "emoji", "download_attachment" to "file_id")

    private const val MAX = 200
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** The helper's {"all", "models"} (D191); nothing set when absent or of another shape. */
private fun compactWindow(e: JsonElement?): CompactWindow {
    val o = e as? JsonObject ?: return CompactWindow()
    val models = o.obj("models")?.mapNotNull { (model, v) -> (v as? JsonPrimitive)?.longOrNull?.let { model to it } }?.toMap()
    return CompactWindow(o.long("all"), models.orEmpty())
}
