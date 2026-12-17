package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import com.yorahm.watch.AgyQuotaReading
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.CodexQuotaReading
import com.yorahm.core.hc.WeekUsage
import androidx.compose.material3.TextButton
import com.yorahm.watch.CodexQuotaView
import com.yorahm.core.state.BoardRow
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.ago
import com.yorahm.core.state.answeredAtMs
import com.yorahm.core.state.Section
import com.yorahm.core.state.boardRows
import com.yorahm.core.state.cleanPreview
import com.yorahm.watch.Link
import com.yorahm.watch.WatchState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.yorahm.R

/** The session list (D9·D19·D20·D21·D26): core's board order, one row per session, background work under it. */
@Composable
fun SessionList(
    state: WatchState, nowMs: Long, t: Tokens, usage: WeekUsage?,
    display: UsageDisplay, quota: CodexQuotaView, showQuota: Boolean, refreshingQuota: Boolean, refreshQuota: () -> Unit,
    agyQuota: AgyQuotaView, showAgyQuota: Boolean, refreshingAgyQuota: Boolean, refreshAgyQuota: () -> Unit,
    onOpen: (String) -> Unit, onNew: () -> Unit, onEnd: (String) -> Unit,
    onSettings: () -> Unit, modifier: Modifier = Modifier,
    /** D131: on a wide screen a row can be dragged to a pane; this is the drag. */
    rowModifier: (String) -> Modifier = { Modifier },
    /**
     * Desk: while the mouse is over the list, the rows hold still. A working session's message changes its row
     * between one and two lines and sessions change sections, so everything under it moved while the pointer was on
     * its way — a drag picked up the row that had slid under it (2026-12-03; measured on the emulator).
     */
    holdWhileHovered: Boolean = false,
    /** D151: a row's ⋮ shows only while the mouse is over the row (desk, as Paseo's desktop); a phone shows it always. */
    menuOnHover: Boolean = false,
    /** D151: the desk's sidebar sits one step up from the panes, which takes the place of a line between them. */
    background: androidx.compose.ui.graphics.Color = t.background,
    /** D239: show a single-line last-reply preview on done sessions when available. */
    donePreview: Boolean = true,
) {
    val live = boardRows(state.sessions.values) // D145: waiting, working, the rest — phone and desk, as hcl
    var hovered by remember { mutableStateOf(false) }
    val held = remember { mutableStateOf(live) }
    SideEffect { if (!hovered) held.value = live }
    val rows = if (holdWhileHovered && hovered) held.value else live
    // A header before the first row of each section, then the rows in board order — each under a key of its own, so
    // a row keeps its place in the list (and a drag that started on it) when rows above come and go.
    val entries: List<Pair<String, Any>> = buildList {
        var section: Section? = null
        val seen = mutableMapOf<String, Int>()
        for (row in rows) {
            if (row.section != section) { section = row.section; add("section:${row.section}" to row.section) }
            val base = if (row.subtask) "task:${row.address}:${row.label}" else "session:${row.address}"
            val n = seen.merge(base, 1, Int::plus)!!
            add((if (n == 1) base else "$base#$n") to row)
        }
    }
    val counts = live.filter { !it.subtask }.groupingBy { it.section }.eachCount()
    val codexReadings = quota.summaries(nowMs)
    val agyReadings = agyQuota.summaries(nowMs)
    var expandedQuota by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier.background(background).then(if (holdWhileHovered) Modifier.hoverFlag { hovered = it } else Modifier),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = Gap.l),
    ) {
        item { LinkBar(state, t, onNew, onSettings) }
        usage?.let { u -> item {
            val title = stringResource(R.string.usage_week, display.format(u.percent))
            val resets = u.resetsAtSec?.let { usageResetLabel(it) }
            UsageBar(listOfNotNull(title, resets).joinToString(" · "), u.percent, t, display)
        } }
        for (reading in codexReadings) {
            val key = "quota:${reading.account ?: reading.source}"
            item(key = key) {
                CodexUsageRow(
                    reading, state, nowMs, display, t, showSource = codexReadings.size > 1,
                    expanded = expandedQuota == key,
                    onToggle = { expandedQuota = if (expandedQuota == key) null else key },
                    refreshing = refreshingQuota, refresh = refreshQuota,
                )
            }
        }
        if (showQuota && codexReadings.isEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = Gap.l), verticalAlignment = Alignment.CenterVertically) {
                if (!refreshingQuota) {
                    Text(stringResource(R.string.codex_quota_unavailable), color = t.muted, style = SctType.meta)
                }
                Spacer(Modifier.weight(1f))
                QuotaRefreshButton(refreshingQuota, refreshQuota)
            }
        }
        for (reading in agyReadings) {
            val key = "agy-quota:${reading.source}"
            item(key = key) {
                AgyUsageRow(
                    reading, nowMs, display, t, showSource = agyReadings.size > 1,
                    expanded = expandedQuota == key,
                    onToggle = { expandedQuota = if (expandedQuota == key) null else key },
                    refreshing = refreshingAgyQuota, refresh = refreshAgyQuota,
                )
            }
        }
        if (showAgyQuota && agyReadings.isEmpty()) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = Gap.l), verticalAlignment = Alignment.CenterVertically) {
                if (!refreshingAgyQuota) {
                    val reason = when {
                        agyQuota.unauthenticated() -> R.string.agy_quota_unauthenticated
                        agyQuota.missing() -> R.string.agy_quota_missing
                        else -> R.string.agy_quota_unavailable
                    }
                    Text(stringResource(reason), Modifier.weight(1f), color = t.muted, style = SctType.meta)
                } else {
                    Spacer(Modifier.weight(1f))
                }
                AgyQuotaRefreshButton(refreshingAgyQuota, refreshAgyQuota)
            }
        }
        if (rows.isEmpty() && state.links.isNotEmpty() && state.links.values.none { it == Link.UP }) item {
            Text(
                stringResource(R.string.list_connect_failed),
                Modifier.padding(Gap.l), color = t.muted, style = SctType.row,
            )
        }
        items(entries, key = { it.first }, contentType = { it.second::class }) { (_, entry) ->
            when (entry) {
                is Section -> SectionHeader(entry, counts[entry] ?: 0, t)
                is BoardRow -> SessionRow(entry, state, nowMs, t, onOpen, onEnd, rowModifier, menuOnHover, donePreview)
            }
        }
        // The board shows live sessions only (like hcl); ended ones that were not removed stay in hc until rm (D98).
        val finished = state.sessions.values.filter { !it.alive }.sortedBy { it.address }
        if (finished.isNotEmpty()) item {
            var open by rememberSaveable { mutableStateOf(false) }
            Column {
                Text(
                    pluralStringResource(R.plurals.list_finished, finished.size, finished.size) + if (open) " ▾" else " ▸",
                    Modifier.fillMaxWidth().clickable { open = !open }.padding(start = Gap.l, top = Gap.l, bottom = Gap.xs),
                    color = t.muted, style = SctType.sub, fontWeight = FontWeight.Medium,
                )
                if (open) finished.forEach { s ->
                    Text(
                        listOfNotNull(s.address, s.name).joinToString("  ") + "   · " + stringResource(R.string.list_tap_to_remove),
                        Modifier.fillMaxWidth().padding(horizontal = Gap.s).clip(Corner.control).clickable { onEnd(s.address) }
                            .padding(horizontal = Gap.s, vertical = Gap.s),
                        color = t.idle, style = SctType.row,
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkBar(state: WatchState, t: Tokens, onNew: () -> Unit, onSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = Gap.l, end = Gap.s, top = Gap.s, bottom = Gap.xs),
        horizontalArrangement = Arrangement.spacedBy(Gap.m), verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((host, link) in state.links.toSortedMap()) {
            val color = when (link) {
                Link.UP -> t.done
                Link.CONNECTING -> t.working
                Link.DOWN -> t.blocked
                Link.CLOSED -> t.idle
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(color)
                Text(" $host", color = t.muted, style = SctType.sub)
            }
        }
        Spacer(Modifier.weight(1f))
        Text(
            "+ " + stringResource(R.string.new_session), Modifier.clip(Corner.pill).background(t.raisedHigh).clickable(onClick = onNew).padding(horizontal = Gap.m, vertical = 6.dp),
            color = t.text, style = SctType.sub,
        )
        // The setup screen again — background machine, pairing again, the key
        RoundIconButton(SctIcons.Gear, stringResource(R.string.settings), t, onSettings, fill = null, tint = t.muted)
    }
}

@Composable
private fun CodexUsageRow(
    reading: CodexQuotaReading, state: WatchState, nowMs: Long, display: UsageDisplay, t: Tokens,
    showSource: Boolean, expanded: Boolean, onToggle: () -> Unit, refreshing: Boolean, refresh: () -> Unit,
) {
    val week = reading.report.activeWindow(7 * 24 * 60, nowMs)
    val title = week?.let {
        "${stringResource(R.string.codex_usage_week, display.format(it.used))} · ${usageResetLabel(it.resetAt)}"
    } ?: "Codex"
    val source = if (showSource) state.sessions[reading.source]?.name ?: reading.source else null
    val stale = if (reading.stale) stringResource(R.string.codex_quota_last_recorded) else null
    val label = listOfNotNull(title, source, stale).joinToString(" · ")
    val action = stringResource(if (expanded) R.string.codex_quota_collapse else R.string.codex_quota_expand)
    Column(Modifier.fillMaxWidth().padding(horizontal = Gap.l)) {
        Column(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
                .padding(vertical = Gap.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = t.muted, style = SctType.meta)
                Icon(
                    SctIcons.Down, contentDescription = null,
                    modifier = Modifier.size(Gap.l).rotate(if (expanded) 180f else 0f), tint = t.muted,
                )
            }
            week?.let { UsageMeter(it.used, t, display) }
        }
        if (expanded) {
            val short = reading.report.activeWindow(5 * 60, nowMs)
            if (short != null) {
                val label = stringResource(R.string.codex_usage_five_hours, display.format(short.used))
                Text(
                    "$label · ${usageResetLabel(short.resetAt)}", Modifier.padding(top = Gap.xs),
                    color = t.muted, style = SctType.meta,
                )
                UsageMeter(short.used, t, display)
            }
            quotaSourceLabel(reading, state, includeSource = false)?.let {
                Text(it, Modifier.padding(top = Gap.xs), color = t.muted, style = SctType.meta)
            }
            QuotaRefreshButton(refreshing, refresh, Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun QuotaRefreshButton(refreshing: Boolean, refresh: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = refresh, enabled = !refreshing, modifier = modifier) {
        Text(
            stringResource(if (refreshing) R.string.codex_quota_refreshing else R.string.codex_quota_refresh),
            style = SctType.meta,
        )
    }
}

@Composable
private fun AgyQuotaRefreshButton(refreshing: Boolean, refresh: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = refresh, enabled = !refreshing, modifier = modifier) {
        Text(
            stringResource(if (refreshing) R.string.agy_quota_refreshing else R.string.agy_quota_refresh),
            style = SctType.meta,
        )
    }
}

@Composable
private fun AgyUsageRow(
    reading: AgyQuotaReading, nowMs: Long, display: UsageDisplay, t: Tokens,
    showSource: Boolean, expanded: Boolean, onToggle: () -> Unit, refreshing: Boolean, refresh: () -> Unit,
) {
    val primaryGroup = reading.groups.firstOrNull { "gemini" in it.name.lowercase() } ?: reading.groups.firstOrNull()
    val week = primaryGroup?.activeBucket("weekly", nowMs)
    val title = week?.let {
        val base = stringResource(R.string.agy_usage_week, display.format(it.used))
        listOfNotNull(base, it.resetAt?.let { r -> usageResetLabel(r) }).joinToString(" · ")
    } ?: "Antigravity"
    val source = if (showSource) reading.source else null
    val stale = if (reading.stale) stringResource(R.string.codex_quota_last_recorded) else null
    val label = listOfNotNull(title, source, stale).joinToString(" · ")
    val action = stringResource(if (expanded) R.string.agy_quota_collapse else R.string.agy_quota_expand)
    Column(Modifier.fillMaxWidth().padding(horizontal = Gap.l)) {
        Column(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
                .padding(vertical = Gap.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = t.muted, style = SctType.meta)
                Icon(
                    SctIcons.Down, contentDescription = null,
                    modifier = Modifier.size(Gap.l).rotate(if (expanded) 180f else 0f), tint = t.muted,
                )
            }
            week?.let { UsageMeter(it.used, t, display) }
        }
        if (expanded) {
            for (group in reading.groups) {
                val isPrimary = group == primaryGroup
                val activeBuckets = group.buckets.mapNotNull { it.active(nowMs) }
                val shownBuckets = if (isPrimary && week != null) activeBuckets.filterNot { it.window == "weekly" } else activeBuckets
                for (bucket in shownBuckets) {
                    val windowLabel = when (bucket.window) {
                        "weekly" -> stringResource(R.string.codex_weekly)
                        "5h" -> stringResource(R.string.codex_hours, 5)
                        else -> bucket.name.ifBlank { bucket.window }
                    }
                    val prefix = if (reading.groups.size > 1) "${group.name} · " else ""
                    val reset = bucket.resetAt?.let { " · ${usageResetLabel(it)}" }.orEmpty()
                    Text(
                        "$prefix$windowLabel ${display.format(bucket.used)}$reset",
                        Modifier.padding(top = Gap.xs), color = t.muted, style = SctType.meta,
                    )
                    UsageMeter(bucket.used, t, display)
                }
            }
            agyQuotaSourceLabel(reading, includeSource = false)?.let {
                Text(it, Modifier.padding(top = Gap.xs), color = t.muted, style = SctType.meta)
            }
            AgyQuotaRefreshButton(refreshing, refresh, Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun UsageBar(label: String, used: Int, t: Tokens, display: UsageDisplay) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Gap.l, vertical = Gap.xs)) {
        Text(label, color = t.muted, style = SctType.meta)
        UsageMeter(used, t, display)
    }
}

@Composable
private fun UsageMeter(used: Int, t: Tokens, display: UsageDisplay) {
    Box(Modifier.fillMaxWidth().padding(top = Gap.xs).height(4.dp).clip(Corner.pill).background(t.raisedHigh)) {
        Box(
            Modifier.fillMaxWidth(display.percent(used) / 100f).height(4.dp).clip(Corner.pill)
                .background(if (used >= 90) t.blocked else t.working),
        )
    }
}

@Composable
private fun SectionHeader(section: Section, count: Int, t: Tokens) {
    val title = when (section) {
        Section.NEED -> stringResource(R.string.section_need)
        Section.TOP -> stringResource(R.string.section_top)
        Section.WORK -> stringResource(R.string.section_work)
    }
    Text("$title  $count", Modifier.padding(start = Gap.l, top = Gap.l, bottom = Gap.xs), color = t.muted, style = SctType.sub, fontWeight = FontWeight.Medium)
}

@Composable
private fun SessionRow(
    row: BoardRow, state: WatchState, nowMs: Long, t: Tokens, onOpen: (String) -> Unit, onEnd: (String) -> Unit,
    rowModifier: (String) -> Modifier, menuOnHover: Boolean, donePreview: Boolean,
) {
    val session = state.sessions[row.address]
    val indent = (row.depth * 18).dp
    var over by remember(row.address) { mutableStateOf(false) }
    // Subtasks open with their session (their own window is D22, 3c). D151: a rounded row, lit while pressed or pointed at.
    val tap = if (row.subtask) Modifier else rowModifier(row.address).clip(Corner.control).clickable { onOpen(row.address) }
    // The ⋮ brings its own room on the right.
    val end = if (row.subtask) Gap.s else 0.dp
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gap.xs).then(tap)
            .then(if (menuOnHover) Modifier.hoverFlag { over = it } else Modifier)
            // The desk's sidebar is already raised: a pointed-at row goes one step higher.
            .background(if (over && !row.subtask) t.raisedHigh else androidx.compose.ui.graphics.Color.Transparent, Corner.control)
            .padding(start = Gap.m + indent, end = end, top = Gap.s, bottom = Gap.s),
        verticalAlignment = Alignment.Top,
    ) {
        if (row.depth > 0) Text(if (row.subtask) "┄ " else "└─ ", color = t.muted, style = SctType.row)
        val state0 = if (row.subtask) null else session?.state
        Box(Modifier.padding(top = 6.dp)) { Dot(state0?.let(t::of) ?: t.idle) }
        Column(Modifier.padding(start = Gap.s + 2.dp).weight(1f)) {
            Row {
                Text(
                    if (row.subtask) row.label else "${row.address}  ${row.label}",
                    color = t.text, style = SctType.row, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text(right(row, state, nowMs), Modifier.padding(start = Gap.s), color = t.muted, style = SctType.meta)
            }
            if (!row.subtask) {
                val sub = listOfNotNull(session?.cwd?.substringAfterLast('/'), row.address.substringBefore('/')).joinToString(" · ")
                Text(sub + (row.parentElsewhere?.let { "  ← $it" } ?: ""), color = t.muted, style = SctType.meta)
            }
            val isDone = !row.subtask && session?.state == DisplayState.DONE
            val shownMsg = when {
                row.msg.isBlank() -> ""
                isDone && !donePreview -> ""
                isDone -> cleanPreview(row.msg)
                else -> row.msg
            }
            if (shownMsg.isNotBlank()) Text(
                shownMsg, color = t.muted, style = SctType.meta,
                maxLines = if (isDone) 1 else 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (!row.subtask) RowMenu(row.address, t, onEnd, shown = !menuOnHover || over, Modifier.align(Alignment.CenterVertically))
    }
}

/**
 * D137: the row's own menu — End… for now (the caller asks before ending). 40dp wide to hit with a thumb; no taller
 * than the row's two lines of text, so rows keep their height.
 */
@Composable
private fun RowMenu(address: String, t: Tokens, onEnd: (String) -> Unit, shown: Boolean, modifier: Modifier) {
    var open by remember(address) { mutableStateOf(false) }
    // Hidden (desk, pointer elsewhere) keeps its room, so the time beside it does not jump when the pointer comes.
    Box(modifier.size(40.dp), contentAlignment = Alignment.Center) {
        if (shown || open) {
            Box(Modifier.size(32.dp).clip(Corner.pill).clickable(onClickLabel = stringResource(R.string.menu)) { open = true }, contentAlignment = Alignment.Center) {
                Text("⋮", color = t.muted, style = SctType.row, fontWeight = FontWeight.Bold)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = Corner.surface, containerColor = t.raised) {
            DropdownMenuItem(text = { Text(stringResource(R.string.end_ellipsis), style = SctType.row) }, onClick = { open = false; onEnd(address) })
        }
    }
}

/**
 * Working: elapsed time counting up (D21). Done: time since the last answer, 12m. Answered with its
 * background work still running: Background · 12m (D139). Otherwise the state word (or the program for a plain shell).
 */
@Composable
private fun right(row: BoardRow, state: WatchState, nowMs: Long): String {
    if (row.subtask) return row.word
    val session = state.sessions[row.address] ?: return row.word
    val work = state.workTimes[row.address]
    val since = work?.takeIf { it.working }?.elapsedMs(nowMs)
    if (since != null && session.state == DisplayState.WORKING) return elapsed(since)
    val ago = answeredAtMs(session, work)?.let { ago(nowMs - it) }
    if (session.state == DisplayState.BACKGROUND) return listOfNotNull(stringResource(R.string.list_background), ago).joinToString(" · ")
    return ago ?: row.word
}

fun elapsed(ms: Long): String {
    val s = ms / 1000
    return if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
}

@Composable
private fun Dot(color: androidx.compose.ui.graphics.Color) {
    Box(Modifier.size(9.dp).background(color, CircleShape))
}

/** Whether a mouse is over this — Enter and Exit only; the events go on to what is under it. */
private fun Modifier.hoverFlag(onChange: (Boolean) -> Unit) = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            when (e.type) {
                androidx.compose.ui.input.pointer.PointerEventType.Enter -> onChange(true)
                androidx.compose.ui.input.pointer.PointerEventType.Exit -> onChange(false)
            }
        }
    }
}
