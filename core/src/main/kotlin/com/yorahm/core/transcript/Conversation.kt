package com.yorahm.core.transcript

/** What the conversation screen draws, oldest first. [key] is stable across reloads (byte offset + block index). */
sealed interface ChatItem {
    val key: String

    /** [changed]: read from a line in an unexpected shape (D157 A) — the screen marks it. */
    /** [pictures] = the files of the pictures it carries, when Claude Code named them (shown as cards). */
    data class User(
        override val key: String, val text: String, val via: String?, val changed: Boolean = false,
        val pictures: List<String> = emptyList(),
    ) : ChatItem
    data class Assistant(override val key: String, val text: String, val changed: Boolean = false) : ChatItem

    /** The tool calls between two messages, folded into one line (D13). */
    data class Tools(override val key: String, val steps: List<ToolStep>, val thinking: Int, val summaries: List<String> = emptyList()) : ChatItem
    data class Note(override val key: String, val text: String, val kind: NoteKind = NoteKind.PRINTED) : ChatItem

    /** [label] = the / command's name; empty when [kind] is [MarkerKind.COMPACTED]. */
    data class Marker(override val key: String, val kind: MarkerKind, val label: String = "") : ChatItem

    /** The end of a turn (D21): how long it took and when it ended. */
    data class Took(override val key: String, val ms: Long?, val atMs: Long?) : ChatItem
}

data class ToolStep(val id: String, val name: String, val summary: String, val result: String?, val isError: Boolean)

enum class MarkerKind { COMPACTED, COMMAND }

/**
 * PRINTED = Claude Code's own words (a command's output, a task summary), FAILED = an agent's own words for what has ended a turn without an
 * answer; the others the app words (D161).
 */
enum class NoteKind { PRINTED, FAILED, BACKGROUND_TASK, INTERRUPTED }

/**
 * Folds transcript records into screen items (D13): tool calls and thinking between two messages become one
 * [ChatItem.Tools]; a tool's result joins its call; text blocks of one assistant message join.
 */
fun fold(records: List<HelperLine.Record>): List<ChatItem> {
    val out = mutableListOf<ChatItem>()
    var group: GroupBuilder? = null
    val stepOf = mutableMapOf<String, Pair<GroupBuilder, Int>>()
    var lastAssistantId: String? = null

    fun close() {
        group?.let { out[it.index] = it.build() }
        group = null
    }

    for (record in records.sortedBy { it.offset }) {
        record.entries.forEachIndexed { i, entry ->
            val key = "${record.offset}.$i"
            when (entry) {
                is Entry.ToolUse, is Entry.Thinking -> {
                    val g = group ?: GroupBuilder(key, out.size).also { group = it; out += ChatItem.Tools(key, emptyList(), 0) }
                    if (entry is Entry.ToolUse) {
                        stepOf[entry.id] = g to g.steps.size
                        g.steps += ToolStep(entry.id, entry.name, entry.summary, null, false)
                    } else if (entry is Entry.Thinking) {
                        g.thinking++
                        entry.summary?.let(g.summaries::add)
                    }
                    lastAssistantId = null
                }
                is Entry.ToolResult -> stepOf[entry.toolUseId]?.let { (g, at) ->
                    g.steps[at] = g.steps[at].copy(result = entry.text, isError = entry.isError)
                    if (g !== group) out[g.index] = g.build() // a late result for an already closed group
                }
                is Entry.AssistantText -> {
                    close()
                    val last = out.lastOrNull()
                    if (last is ChatItem.Assistant && lastAssistantId == entry.messageId) {
                        out[out.lastIndex] = last.copy(text = last.text + "\n\n" + entry.text, changed = last.changed || entry.changed)
                    } else {
                        out += ChatItem.Assistant(key, entry.text, entry.changed)
                    }
                    lastAssistantId = entry.messageId
                }
                is Entry.UserText -> { close(); lastAssistantId = null; out += ChatItem.User(key, entry.text, entry.via, entry.changed) }
                // Belongs to the message just before; on its own (the message on an earlier page) it shows nothing.
                is Entry.UserPictures -> (out.lastOrNull() as? ChatItem.User)?.let { out[out.lastIndex] = it.copy(pictures = it.pictures + entry.paths) }
                is Entry.Notice -> { close(); lastAssistantId = null; out += ChatItem.Note(key, entry.text, entry.kind) }
                is Entry.Command -> { close(); lastAssistantId = null; out += ChatItem.Marker(key, MarkerKind.COMMAND, entry.name) }
                Entry.Compacted -> { close(); lastAssistantId = null; out += ChatItem.Marker(key, MarkerKind.COMPACTED) }
                is Entry.TurnTook -> { close(); lastAssistantId = null; out += ChatItem.Took(key, entry.ms, entry.atMs) }
            }
        }
    }
    close()
    return out
}

private class GroupBuilder(val key: String, val index: Int) {
    val steps = mutableListOf<ToolStep>()
    var thinking = 0
    val summaries = mutableListOf<String>()
    fun build() = ChatItem.Tools(key, steps.toList(), thinking, summaries.toList())
}
