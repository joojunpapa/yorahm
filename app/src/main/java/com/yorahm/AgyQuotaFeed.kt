package com.yorahm

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.yorahm.watch.AgyQuotaHost
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.SessionControl
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** Foreground 60s poller for official `agy usage --json` quotas across connected hosts (D236). */
internal class AgyQuotaFeed {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var hosts by mutableStateOf(emptyMap<String, AgyQuotaHost>())
    var refreshing by mutableStateOf(false)
        private set

    // D242: when each machine is next due, kept across polls — a poll restarted (the app back in front, the settings
    // closed, a machine coming up) waits out the time left instead of asking every machine again at once.
    private val nextDue = mutableMapOf<String, Long>()
    private val failures = mutableMapOf<String, Int>()

    fun refresh() { requests.trySend(Unit) }

    private var sessions: Map<String, List<String>>? = null

    /** A session started or ended: ask again. The same sessions on a screen built again ask nothing (D242). */
    fun sessionsAre(terminals: Map<String, List<String>>) {
        if (terminals.isNotEmpty() && terminals != sessions) refresh()
        sessions = terminals
    }

    fun view(connected: List<String>): AgyQuotaView =
        AgyQuotaView(hosts.mapValues { (host, quota) -> if (host in connected) quota else quota.offline() })

    suspend fun poll(control: SessionControl, connected: List<String>, terminals: () -> Map<String, List<String>>) {
        val due = connected.associateWith { nextDue[it] ?: 0L }.toMutableMap()
        try {
            coroutineScope {
                while (isActive && due.isNotEmpty()) {
                    if (requests.tryReceive().isSuccess) due.replaceAll { _, _ -> 0L }
                    val now = SystemClock.elapsedRealtime()
                    val ready = due.filterValues { it <= now }.keys
                    if (ready.isEmpty()) {
                        val wait = (due.values.min() - now).coerceAtLeast(1)
                        if (withTimeoutOrNull(wait) { requests.receive() } != null) due.replaceAll { _, _ -> 0L }
                        continue
                    }
                    val routes = terminals()
                    refreshing = true
                    val replies = ready.associateWith { host ->
                        async { control.agyUsage(host, routes[host].orEmpty()) }
                    }
                    for ((host, result) in replies) {
                        val batch = result.await()
                        val previous = hosts[host] ?: AgyQuotaHost()
                        hosts = hosts + (host to previous.refresh(host, batch, System.currentTimeMillis()))
                        val failed = batch == null || batch.retryable
                        val retries = if (failed) ((failures[host] ?: 0) + 1).coerceAtMost(3) else 0
                        failures[host] = retries
                        val delay = (60_000L shl retries).coerceAtMost(300_000L)
                        due[host] = SystemClock.elapsedRealtime() + delay
                        nextDue[host] = due.getValue(host)
                    }
                    refreshing = false
                }
            }
        } finally {
            refreshing = false
        }
    }
}

@Composable
internal fun rememberAgyQuota(
    app: SctApp, control: SessionControl, started: Boolean, connected: List<String>, terminals: Map<String, List<String>>,
): AgyQuotaFeed {
    val feed = app.agyQuota // D242: the app's, so what it last read shows at once
    val currentTerminals by rememberUpdatedState(terminals)
    LaunchedEffect(feed, terminals) { feed.sessionsAre(terminals) }
    LaunchedEffect(feed, started, connected) {
        if (started) feed.poll(control, connected) { currentTerminals }
    }
    return feed
}
