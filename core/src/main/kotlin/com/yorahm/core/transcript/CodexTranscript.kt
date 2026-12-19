package com.yorahm.core.transcript

import com.yorahm.core.hc.RemotePython
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object CodexTranscript {
    private val remote = RemotePython("codex.py", CodexTranscript::class.java)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val terminalName = Regex("[a-z0-9][a-z0-9._-]{0,31}")
    private val threadId = Regex("[0-9a-f-]{36}")

    fun page(terminal: String, known: String?, start: Long, end: Long = -1): String {
        require(terminalName.matches(terminal))
        return remote.command("page", terminal, known?.takeIf(threadId::matches) ?: "-", start, end)
    }

    fun link(terminal: String): String {
        require(terminalName.matches(terminal))
        return remote.command("link", terminal)
    }

    fun accountUsage(terminals: List<String>): String {
        require(terminals.all(terminalName::matches))
        return remote.command("account_usage", *terminals.toTypedArray())
    }

    fun parseAccountUsage(output: String): AccountUsageBatch? =
        runCatching { json.decodeFromString<AccountUsageBatch>(output) }.getOrNull()

    @Serializable
    data class AccountUsageBatch(
        val defaultProfile: String,
        val profiles: Map<String, AccountQuota>,
        val terminals: Map<String, String>,
        val recent: Map<String, UsageReport> = emptyMap(),
    ) {
        val retryable: Boolean get() = profiles.values.any { it.status == "retry" }
    }

    @Serializable
    data class AccountQuota(
        val status: String,
        val account: String? = null,
        val limits: List<Limit> = emptyList(),
    )

    @Serializable
    data class UsageReport(val at: String? = null, val limits: List<Limit>) {
        val reportedAt: Instant? get() = at?.let { runCatching { Instant.parse(it) }.getOrNull() }

        fun activeWindow(minutes: Int, nowMs: Long): ActiveLimit? =
            limits.firstNotNullOfOrNull { limit ->
                limit.takeIf { it.minutes == minutes }?.active(nowMs)
            }
    }

    fun models() = remote.command("models")
    fun parse(output: String): Page? = runCatching { json.decodeFromString<Page>(output) }.getOrNull()
    fun parseModels(output: String): List<Model> =
        runCatching { json.decodeFromString<List<Model>>(output) }.getOrDefault(emptyList())

    @Serializable
    data class Model(val id: String, val efforts: List<String> = emptyList())

    @Serializable
    data class Page(
        val state: String,
        val id: String? = null,
        val from: Long = 0,
        val to: Long = 0,
        val reset: Boolean = false,
        val linked: Boolean = false,
        val rows: List<Row> = emptyList(),
    )

    @Serializable
    data class Limit(
        @SerialName("used_percent") val used: Double? = null,
        @SerialName("window_minutes") val minutes: Int? = null,
        @SerialName("resets_at") val resetAt: Long? = null,
    ) {
        fun active(nowMs: Long): ActiveLimit? {
            val used = used?.takeIf { it.isFinite() } ?: return null
            val reset = resetAt?.takeIf { it > nowMs / 1000 } ?: return null
            return ActiveLimit(used.toInt(), reset)
        }
    }

    data class ActiveLimit(val used: Int, val resetAt: Long)

    @Serializable
    data class Row(
        val offset: Long,
        val kind: String,
        val id: String? = null,
        val name: String? = null,
        val text: String? = null,
        val result: String? = null,
        val error: Boolean = false,
        val model: String? = null,
        val effort: String? = null,
        val tokens: Long? = null,
        val window: Long? = null,
        val limits: List<Limit> = emptyList(),
        val ms: Long? = null,
        val at: String? = null,
        /** D233: the pictures a person's message carried — Codex keeps them as copies in /tmp (codex-clipboard-…). */
        val pictures: List<String> = emptyList(),
    ) {
        fun record(): HelperLine.Record {
            val value = text.orEmpty()
            val key = id ?: offset.toString()
            val entries = when (kind) {
                "user" -> listOfNotNull(
                    value.takeIf { it.isNotBlank() || pictures.isNotEmpty() }?.let { Entry.UserText(it, null) },
                    pictures.takeIf { it.isNotEmpty() }?.let { Entry.UserPictures(it) },
                )
                "assistant" -> listOfNotNull(value.takeIf(String::isNotBlank)?.let { Entry.AssistantText(key, it) })
                "thinking" -> listOf(Entry.Thinking(key, value.takeIf(String::isNotBlank)))
                "tool" -> listOfNotNull(Entry.ToolUse(key, name ?: "tool", value), result?.let { Entry.ToolResult(key, it, error) })
                "result" -> listOf(Entry.ToolResult(key, value, error))
                "compacted" -> listOf(Entry.Compacted)
                "interrupted" -> listOf(Entry.Notice("", NoteKind.INTERRUPTED))
                "took" -> listOfNotNull(ms?.let { Entry.TurnTook(it, runCatching { Instant.parse(at).toEpochMilli() }.getOrNull()) })
                else -> emptyList()
            }
            return HelperLine.Record(offset, entries, model = model, effort = effort, contextTokens = tokens)
        }
    }
}
