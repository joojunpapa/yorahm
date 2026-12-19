package com.yorahm.core.transcript

import com.yorahm.core.hc.RemotePython
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Antigravity CLI (agy) transcript, model catalog and official quota helper (D236).
 * Maps each live agy PID to its exact conversation UUID via /proc/<pid>/fd so concurrent
 * sessions in the same folder never cross-contaminate.
 */
object AgyTranscript {
    private val remote = RemotePython("agy.py", AgyTranscript::class.java)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val terminalName = Regex("[a-z0-9][a-z0-9._-]{0,31}")
    private val conversationId = Regex("[0-9a-f-]{36}")

    fun page(terminal: String, known: String?, start: Long, end: Long = -1): String {
        require(terminalName.matches(terminal))
        return remote.command("page", terminal, known?.takeIf(conversationId::matches) ?: "-", start, end)
    }

    fun accountUsage(terminals: List<String>): String {
        require(terminals.all(terminalName::matches))
        return remote.command("account_usage", *terminals.toTypedArray())
    }

    fun models(): String = remote.command("models")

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

    @Serializable
    data class Page(
        val state: String,
        val id: String? = null,
        val from: Long = 0,
        val to: Long = 0,
        val reset: Boolean = false,
        val rows: List<Row> = emptyList(),
    )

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
    fun foldRecords(rows: Collection<Row>): List<HelperLine.Record> =
        rows.groupBy { it.offset }.toSortedMap().map { (offset, group) ->
            val ordered = group.sortedBy { it.part }
            HelperLine.Record(
                offset = offset,
                entries = ordered.flatMap(Row::entries),
                model = ordered.lastOrNull { it.model != null }?.model,
                effort = ordered.lastOrNull { it.effort != null }?.effort,
                contextTokens = ordered.lastOrNull { it.tokens != null }?.tokens,
            )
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
