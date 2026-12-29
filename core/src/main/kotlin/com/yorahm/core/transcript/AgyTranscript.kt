package com.yorahm.core.transcript

import com.yorahm.core.hc.SystemScripts
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.SessionSystems
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Antigravity CLI (agy) transcript, model catalog and official quota helper (D236).
 * Maps each live agy PID to its exact conversation UUID via /proc/<pid>/fd so concurrent
 * sessions in the same folder never cross-contaminate.
 */
open class AgyTranscript(private val systems: SessionSystems) {
    /** For all the session systems that the app knows. */
    companion object : AgyTranscript(SessionSystems.KNOWN) {
        // A page is asked for every 1.5 s while the conversation is open, the rest now and then.
        private val pages = SystemScripts(AgyTranscript::class.java, Adapter::knows, "pages.py", "agy.py")
        private val quota = SystemScripts(AgyTranscript::class.java, Adapter::knows, "pages.py", "agy_quota.py", "agy.py")
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private val conversationId = Regex("[0-9a-f-]{36}")
    }

    fun page(terminal: String, known: String?, start: Long, end: Long = -1): String =
        pages.command("page", systems.terminal(terminal), known?.takeIf(conversationId::matches) ?: "-", start, end)

    /** For the accounts that these [terminals] use, all of one session system, and for the one that is usual on that machine. */
    fun accountUsage(terminals: List<String>): String = quota.command("account_usage", terminals.map(systems::terminal))

    fun models(): String = quota.alone.command("models")

    fun parse(output: String): Page? = runCatching { json.decodeFromString<Page>(output) }.getOrNull()

    fun parseModels(output: String): List<Model> =
        runCatching { json.decodeFromString<List<Model>>(output) }.getOrDefault(emptyList())

    fun parseAccountUsage(output: String): AccountUsageBatch? =
        runCatching { json.decodeFromString<AccountUsageBatch>(output) }.getOrNull()

    @Serializable
    data class Model(val id: String, val label: String = id)

    @Serializable
    data class AccountUsageBatch(
        val defaultProfile: String,
        val profiles: Map<String, AccountQuota>,
        val terminals: Map<String, String> = emptyMap(),
    ) {
        val retryable: Boolean get() = profiles.values.any { it.status == "retry" }

        /** With what the same machine says of the terminals of another session system. Both have asked its usual account: an answer counts, a failure not. */
        fun and(other: AccountUsageBatch) = copy(
            profiles = other.profiles + profiles.filter { (name, quota) -> quota.status != "retry" || name !in other.profiles },
            terminals = terminals + other.terminals,
        )
    }

    @Serializable
    data class AccountQuota(
        val status: String,
        val groups: List<QuotaGroup> = emptyList(),
    )

    @Serializable
    data class QuotaGroup(
        val name: String,
        val buckets: List<Bucket> = emptyList(),
    ) {
        fun activeBucket(window: String, nowMs: Long): ActiveBucket? =
            buckets.firstNotNullOfOrNull { bucket ->
                bucket.takeIf { it.window == window }?.active(nowMs)
            }
    }

    @Serializable
    data class Bucket(
        val id: String = "",
        val name: String = "",
        val window: String = "",
        @SerialName("used_percent") val used: Double? = null,
        @SerialName("resets_at") val resetAt: Long? = null,
    ) {
        fun active(nowMs: Long): ActiveBucket? {
            val pct = used?.takeIf { it.isFinite() } ?: return null
            // AGY omits reset_time when remaining_fraction == 1 (100% unused); keep it active with null resetAt.
            val reset = resetAt?.takeIf { it > nowMs / 1000 }
            if (resetAt != null && reset == null) return null
            return ActiveBucket(id, name, window, pct.toInt().coerceIn(0, 100), reset)
        }
    }

    data class ActiveBucket(
        val id: String,
        val name: String,
        val window: String,
        val used: Int,
        val resetAt: Long?,
    )

    typealias Page = TranscriptPage<Row>

    @Serializable
    data class Row(
        val offset: Long,
        val part: Int = 0,
        val kind: String,
        val id: String? = null,
        val name: String? = null,
        val text: String? = null,
        val error: Boolean = false,
        val model: String? = null,
        val effort: String? = null,
        val tokens: Long? = null,
        val at: String? = null,
        /** D233: the pictures a person's message carried — agy keeps them as uploaded copies in its own folder. */
        val pictures: List<String> = emptyList(),
    ) {
        val atMs: Long? get() = at?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

        fun entries(): List<Entry> {
            val value = text.orEmpty()
            val key = id ?: "$offset:$part"
            return when (kind) {
                "user" -> listOfNotNull(
                    value.takeIf { it.isNotBlank() || pictures.isNotEmpty() }?.let { Entry.UserText(it, null) },
                    pictures.takeIf { it.isNotEmpty() }?.let { Entry.UserPictures(it) },
                )
                "assistant" -> listOfNotNull(value.takeIf(String::isNotBlank)?.let { Entry.AssistantText(key, it) })
                "thinking" -> listOf(Entry.Thinking(key, value.takeIf(String::isNotBlank)))
                "tool" -> listOf(Entry.ToolUse(key, name ?: "tool", value))
                "result" -> listOf(Entry.ToolResult(key, value, error))
                "failed" -> listOfNotNull(value.takeIf(String::isNotBlank)?.let { Entry.Notice(it, NoteKind.FAILED) })
                else -> emptyList()
            }
        }

        fun record(): HelperLine.Record =
            HelperLine.Record(offset, entries(), model = model, effort = effort, contextTokens = tokens)
    }

    /**
     * Combine multi-part rows emitted from one JSONL line (same byte [Row.offset]) into a single
     * [HelperLine.Record] so [fold] assigns distinct `<offset>.<index>` LazyColumn keys (D236).
     */
    fun foldRecords(rows: Collection<Row>): List<HelperLine.Record> {
        var began: Long? = null // when the turn did that is being read
        var whole = false // that was on this page
        return rows.groupBy { it.offset }.toSortedMap().map { (offset, group) ->
            val ordered = group.sortedBy { it.part }
            val at = ordered.firstNotNullOfOrNull(Row::atMs)
            if (ordered.any { it.kind == "user" }) { began = at; whole = true } else began = began ?: at
            // An answer that calls no tool ends the turn (83 of 83 in six records, 2026-12-25). What wakes it again without a person has no row.
            val ends = at != null && ordered.any { it.kind == "assistant" } && ordered.none { it.kind == "tool" }
            val took = if (ends) Entry.TurnTook(began?.takeIf { whole }?.let { (at - it).coerceAtLeast(0) }, at) else null
            if (ends) { began = null; whole = true }
            HelperLine.Record(
                offset = offset,
                entries = ordered.flatMap(Row::entries) + listOfNotNull(took),
                model = ordered.lastOrNull { it.model != null }?.model,
                effort = ordered.lastOrNull { it.effort != null }?.effort,
                contextTokens = ordered.lastOrNull { it.tokens != null }?.tokens,
            )
        }
    }

    /** Human-readable model name from an agy model id (strips trailing effort when present). */
    fun displayModel(model: String): String {
        val base = model.replace(Regex("-(none|low|medium|high|xhigh|max)$"), "")
        return when {
            base == "gemini-4-neon" -> "Gemini 4 Neon"
            base == "gemini-4-carbon" -> "Gemini 4 Carbon"
            base == "gemini-4-hydrogen" -> "Gemini 4 Hydrogen"
            base == "gemini-pro-orchestrator-neon" -> "Orchestrator (Neon)"
            base == "gemini-pro-orchestrator" -> "Orchestrator (Carbon)"
            base == "gemini-pro-orchestrator-argon" -> "Orchestrator (Argon)"
            base == "claude-opus-5-5" -> "Claude Opus 5.5"
            base == "claude-sonnet-5-5" -> "Claude Sonnet 5.5"
            else -> model
        }
    }
}
