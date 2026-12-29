package com.yorahm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.yorahm.R
import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.state.AgentKind
import com.yorahm.watch.AccountLimits
import com.yorahm.watch.AgyQuotaReading
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.ClaudeWeekReading
import com.yorahm.watch.CodexQuotaReading
import com.yorahm.watch.CodexQuotaView
import com.yorahm.watch.QuotaReading
import com.yorahm.watch.WatchState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class UsageDisplay(val label: Int, private val percentage: Int) {
    USED(R.string.usage_display_used, R.string.usage_percent_used),
    REMAINING(R.string.usage_display_remaining, R.string.usage_percent_remaining);

    fun percent(used: Int): Int {
        val bounded = used.coerceIn(0, 100)
        return if (this == USED) bounded else 100 - bounded
    }

    @Composable
    fun format(used: Int): String = stringResource(percentage, percent(used))
}

@Composable
private fun quotaTime(epochSec: Long): String {
    val format = DateTimeFormatter.ofPattern(
        stringResource(R.string.usage_reset_pattern), LocalConfiguration.current.locales[0],
    ).withZone(ZoneId.systemDefault())
    return format.format(Instant.ofEpochSecond(epochSec))
}

@Composable
internal fun usageResetLabel(resetAtSec: Long): String = stringResource(R.string.usage_resets, quotaTime(resetAtSec))

@Composable
internal fun quotaSourceLabel(reading: CodexQuotaReading, state: WatchState, includeSource: Boolean): String? {
    val source = when {
        '/' in reading.source -> stringResource(R.string.codex_usage_source, state.nameOf(reading.source))
        includeSource || reading.stale -> reading.source
        else -> null
    }
    val time = reading.updatedAtMs?.let { quotaTime(it / 1000) }
    val freshness = when {
        reading.stale && time != null -> stringResource(R.string.codex_quota_last_checked, time)
        reading.stale -> stringResource(R.string.codex_quota_session_only)
        time != null -> stringResource(R.string.codex_quota_checked, time)
        else -> null
    }
    return listOfNotNull(source, freshness).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** The limits of one agent's accounts. [shown] = they have a place in the list: some are known, or a session of that agent runs. */
class Quota<V>(val view: V, val shown: Boolean, val refreshing: Boolean, val refresh: () -> Unit)

/** The list shows all of them, a conversation those of its own agent. */
class Quotas(val codex: Quota<CodexQuotaView>, val agy: Quota<AgyQuotaView>, private val claudeWeek: WeekUsage?) {
    val accounts get() = AccountLimits(codex.view, agy.view, claudeWeek)
}

/** For the ⋯ of a conversation: the limits of [agent]'s accounts are asked for now. Null for one without any. */
@Composable
internal fun Quotas.refreshEntry(agent: AgentKind): MenuEntry? = when (agent) {
    AgentKind.CODEX -> MenuEntry(stringResource(R.string.codex_quota_refresh), onClick = codex.refresh)
    AgentKind.ANTIGRAVITY -> MenuEntry(stringResource(R.string.agy_quota_refresh), onClick = agy.refresh)
    else -> null
}

internal data class ChatUsage(val summary: String, val windows: List<String>, val source: String?)

/** The limits over a conversation, each agent's in its own words. [model] = the one it runs: Antigravity has limits by the model's maker. */
@Composable
internal fun chatUsage(reading: QuotaReading, state: WatchState, now: Long, display: UsageDisplay, model: String?): ChatUsage? = when (reading) {
    is CodexQuotaReading -> codexChatUsage(reading, state, now, display)
    is AgyQuotaReading -> agyChatUsage(reading, now, display, model)
    is ClaudeWeekReading -> {
        val week = "${stringResource(R.string.codex_weekly)} ${display.format(reading.week.percent)}"
        ChatUsage(week, listOf(listOfNotNull(week, reading.week.resetsAtSec?.let { usageResetLabel(it) }).joinToString(" · ")), stringResource(R.string.codex_quota_last_checked, quotaTime(reading.week.asOfSec)))
    }
}

@Composable
private fun codexChatUsage(
    reading: CodexQuotaReading, state: WatchState, now: Long, display: UsageDisplay,
): ChatUsage? {
    val windows = reading.report.limits.mapNotNull { limit ->
        val minutes = limit.minutes?.takeIf { it > 0 } ?: return@mapNotNull null
        val active = limit.active(now) ?: return@mapNotNull null
        val window = when {
            minutes == 7 * 1440 -> stringResource(R.string.codex_weekly)
            minutes % 1440 == 0 -> stringResource(R.string.codex_days, minutes / 1440)
            minutes % 60 == 0 -> stringResource(R.string.codex_hours, minutes / 60)
            else -> stringResource(R.string.codex_minutes, minutes)
        }
        window to active
    }
    if (windows.isEmpty()) return null
    val ratios = windows.mapIndexed { index, (window, limit) ->
        val percent = if (index == windows.lastIndex) display.format(limit.used) else "${display.percent(limit.used)}%"
        "$window $percent"
    }
    val stale = if (reading.stale) stringResource(R.string.codex_quota_last_recorded) else null
    return ChatUsage(
        summary = (ratios + listOfNotNull(stale)).joinToString(" · "),
        windows = windows.map { (window, limit) ->
            "$window ${display.format(limit.used)} · ${usageResetLabel(limit.resetAt)}"
        },
        source = quotaSourceLabel(reading, state, includeSource = false),
    )
}

@Composable
internal fun agyQuotaSourceLabel(reading: AgyQuotaReading, includeSource: Boolean): String? {
    val source = if (includeSource || reading.stale) reading.source else null
    val time = reading.checkedAtMs?.let { quotaTime(it / 1000) }
    val freshness = when {
        reading.stale && time != null -> stringResource(R.string.codex_quota_last_checked, time)
        time != null -> stringResource(R.string.codex_quota_checked, time)
        else -> null
    }
    return listOfNotNull(source, freshness).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun agyChatUsage(
    reading: AgyQuotaReading, now: Long, display: UsageDisplay, activeModel: String? = null,
): ChatUsage? {
    val activeGroups = reading.groups.mapNotNull { group ->
        val buckets = group.buckets.mapNotNull { it.active(now) }
        if (buckets.isEmpty()) null else group.name to buckets
    }
    if (activeGroups.isEmpty()) return null
    val isThirdParty = activeModel?.startsWith("claude-") == true || activeModel?.startsWith("gpt-") == true
    val primaryGroup = activeGroups.firstOrNull { (name, _) ->
        if (isThirdParty) "claude" in name.lowercase() || "gpt" in name.lowercase()
        else "gemini" in name.lowercase()
    } ?: activeGroups.first()
    val primaryWeekly = primaryGroup.second.firstOrNull { it.window == "weekly" }
    val primaryFiveHour = primaryGroup.second.firstOrNull { it.window == "5h" }
    val summaryParts = buildList {
        val pairs = listOfNotNull(
            primaryFiveHour?.let { stringResource(R.string.codex_hours, 5) to it.used },
            primaryWeekly?.let { stringResource(R.string.codex_weekly) to it.used },
        ).ifEmpty { primaryGroup.second.map { it.window to it.used } }
        pairs.forEachIndexed { index, (label, used) ->
            val pct = if (index == pairs.lastIndex) display.format(used) else "${display.percent(used)}%"
            add("$label $pct")
        }
        if (reading.stale) add(stringResource(R.string.codex_quota_last_recorded))
    }
    val detailLines = buildList {
        for ((groupName, buckets) in activeGroups) {
            for (bucket in buckets) {
                val windowLabel = when (bucket.window) {
                    "weekly" -> stringResource(R.string.codex_weekly)
                    "5h" -> stringResource(R.string.codex_hours, 5)
                    else -> bucket.name.ifBlank { bucket.window }
                }
                val reset = bucket.resetAt?.let { " · ${usageResetLabel(it)}" }.orEmpty()
                val prefix = if (activeGroups.size > 1) "$groupName · " else ""
                add("$prefix$windowLabel ${display.format(bucket.used)}$reset")
            }
        }
    }
    return ChatUsage(
        summary = summaryParts.joinToString(" · "),
        windows = detailLines,
        source = agyQuotaSourceLabel(reading, includeSource = false),
    )
}
