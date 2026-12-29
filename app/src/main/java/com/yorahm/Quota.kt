package com.yorahm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.yorahm.core.state.AgentKind
import com.yorahm.ui.Quota
import com.yorahm.ui.Quotas
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.CodexQuotaView
import com.yorahm.watch.QuotaFeed
import com.yorahm.watch.QuotaHost
import com.yorahm.watch.SessionControl
import com.yorahm.watch.WatchState

/** The limits of the agents' accounts for the screen, asked for while the app is in front. [connected] = the machines that are up. */
@Composable
internal fun SctApp.quotas(control: SessionControl, state: WatchState, started: Boolean, connected: List<String>) = Quotas(
    codex = codexQuota.polled(control, started, connected, state.terminals(AgentKind.CODEX), ::CodexQuotaView, CodexQuotaView::hasData),
    agy = agyQuota.polled(control, started, connected, state.terminals(AgentKind.ANTIGRAVITY), ::AgyQuotaView, AgyQuotaView::hasData),
    claudeWeek = weekUsage,
)

@Composable
private fun <H : QuotaHost<H, B>, B, V> QuotaFeed<H, B>.polled(
    control: SessionControl, started: Boolean, connected: List<String>, terminals: Map<String, List<String>>,
    read: (Map<String, H>) -> V, hasData: (V) -> Boolean,
): Quota<V> {
    val current by rememberUpdatedState(terminals)
    LaunchedEffect(this, terminals) { sessionsAre(terminals) }
    LaunchedEffect(this, started, connected) { if (started) poll(control, connected) { current } }
    val held = state.collectAsState().value
    val view = read(held.among(connected))
    return Quota(view, shown = hasData(view) || terminals.isNotEmpty(), held.refreshing, this::refresh)
}
