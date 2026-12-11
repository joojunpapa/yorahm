package com.yorahm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.yorahm.R
import com.yorahm.watch.CodexQuotaReading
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
        '/' in reading.source -> stringResource(R.string.codex_usage_source, state.sessions[reading.source]?.name ?: reading.source)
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

internal data class CodexChatUsage(val summary: String, val windows: List<String>, val source: String?)

@Composable
internal fun codexChatUsage(
    reading: CodexQuotaReading, state: WatchState, now: Long, display: UsageDisplay,
): CodexChatUsage? {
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
    return CodexChatUsage(
        summary = (ratios + listOfNotNull(stale)).joinToString(" · "),
        windows = windows.map { (window, limit) ->
            "$window ${display.format(limit.used)} · ${usageResetLabel(limit.resetAt)}"
        },
        source = quotaSourceLabel(reading, state, includeSource = false),
    )
}
