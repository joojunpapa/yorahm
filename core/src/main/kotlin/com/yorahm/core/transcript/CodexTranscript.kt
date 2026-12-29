package com.yorahm.core.transcript

import com.yorahm.core.hc.SystemScripts
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.SessionSystems
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

open class CodexTranscript(private val systems: SessionSystems) {
    /** For all the session systems that the app knows. */
    companion object : CodexTranscript(SessionSystems.KNOWN) {
        // A page is asked for every 1.5 s while the conversation is open, the rest now and then. Only linking types something.
        private const val HOME = "/com/yorahm/core/hc/codex_home.py"
        private fun parts(needs: (Adapter) -> List<String>?, vararg files: String) = SystemScripts(CodexTranscript::class.java, needs, HOME, *files, "codex.py")
        private val pages = parts(Adapter::knows, "pages.py")
        private val quota = parts(Adapter::knows, "pages.py", "codex_quota.py")
        private val linking = parts(Adapter::presses, "/com/yorahm/core/hc/replies.py", "/com/yorahm/core/hc/press.py", "/com/yorahm/core/hc/agent_box.py", "pages.py", "codex_link.py")
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private val threadId = Regex("[0-9a-f-]{36}")
    }

    fun page(terminal: String, known: String?, start: Long, end: Long = -1): String =
        pages.command("page", systems.terminal(terminal), known?.takeIf(threadId::matches) ?: "-", start, end)

    fun link(terminal: String): String = linking.command("link", systems.terminal(terminal))

    /** For the accounts that these [terminals] use, all of one session system, and for the one that is usual on that machine. */
    fun accountUsage(terminals: List<String>): String = quota.command("account_usage", terminals.map(systems::terminal))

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

        /** With what the same machine says of the terminals of another session system. Both have asked its usual account: an answer counts, a failure not. */
        fun and(other: AccountUsageBatch) = copy(
            profiles = other.profiles + profiles.filter { (name, quota) -> quota.status != "retry" || name !in other.profiles },
            terminals = terminals + other.terminals, recent = recent + other.recent,
        )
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

    fun models() = quota.alone.command("models")
    fun parse(output: String): Page? = runCatching { json.decodeFromString<Page>(output) }.getOrNull()
    fun parseModels(output: String): List<Model> =
        runCatching { json.decodeFromString<List<Model>>(output) }.getOrDefault(emptyList())

    @Serializable
    data class Model(val id: String, val efforts: List<String> = emptyList())

    typealias Page = TranscriptPage<Row>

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
                // The end of a turn: with words where an error is what has ended it.
                "interrupted" -> listOfNotNull(Entry.Notice("", NoteKind.INTERRUPTED), failure())
                "took" -> listOfNotNull(failure(), ms?.let { Entry.TurnTook(it, runCatching { Instant.parse(at).toEpochMilli() }.getOrNull()) })
                "failed" -> listOfNotNull(failure())
                else -> emptyList()
            }
            return HelperLine.Record(offset, entries, model = model, effort = effort, contextTokens = tokens)
        }

        private fun failure() = text?.takeIf(String::isNotBlank)?.let { Entry.Notice(it, NoteKind.FAILED) }
    }
}
