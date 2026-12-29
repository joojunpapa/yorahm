package com.yorahm.watch

import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** What the phone keeps of one machine's accounts with an agent. [B] = an answer of that machine. */
interface QuotaHost<H, B> {
    /** Nothing is heard of the machine: what it said last counts as old. */
    fun offline(): H

    /** With its next answer; null = none came. */
    fun refresh(host: String, batch: B?, nowMs: Long): H
}

/** The limits of one account, as the phone has them. Agents count them in different ways, so what shows one has to know them all. */
sealed interface QuotaReading

/** What was last heard of the limits of every agent's accounts. */
class AccountLimits(val codex: CodexQuotaView, val agy: AgyQuotaView, val claudeWeek: WeekUsage? = null)

/** Claude's week over all models, all that is known of its account (D29): the same number as in the list. */
data class ClaudeWeekReading(val week: WeekUsage) : QuotaReading

/**
 * The limits of an agent's accounts, asked of every connected machine while the app is in front (Codex D208, Antigravity D236): once a
 * minute, and less and less often while it fails, down to every five.
 *
 * The app holds it, not the screen (D242), which is built again after the settings, on another display and back from the background. What
 * was read last is there at once then, and no machine is asked before its time: when that is stays known from one [poll] to the next.
 */
class QuotaFeed<H : QuotaHost<H, B>, B>(
    private val ask: suspend SessionControl.(host: String, terminals: List<String>) -> B?,
    /** An answer with a failure in it that may be over the next time. */
    private val retryable: (B) -> Boolean,
    /** A machine that has not answered yet. */
    private val unasked: H,
    /** Goes on while the phone sleeps, and does not jump when its clock is set. */
    private val elapsedMs: () -> Long,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    data class State<H : QuotaHost<H, *>>(val hosts: Map<String, H> = emptyMap(), val refreshing: Boolean = false) {
        /** [hosts]; what those said that are not [connected] counts as old. */
        fun among(connected: Collection<String>): Map<String, H> =
            hosts.mapValues { (host, kept) -> if (host in connected) kept else kept.offline() }
    }

    private val _state = MutableStateFlow(State<H>())
    val state: StateFlow<State<H>> = _state

    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val nextDue = mutableMapOf<String, Long>()
    private val failures = mutableMapOf<String, Int>()
    private var sessions: Map<String, List<String>>? = null

    /** Every machine is asked at once, or as soon as those that are being asked have answered. */
    fun refresh() { requests.trySend(Unit) }

    /** A session has started or ended: ask again. The same ones on a screen that was built again ask nothing. */
    fun sessionsAre(terminals: Map<String, List<String>>) {
        if (terminals.isNotEmpty() && terminals != sessions) refresh()
        sessions = terminals
    }

    /** Asks until it is cancelled. [terminals] = where the agent runs, by machine: a session can have an account of its own. */
    suspend fun poll(control: SessionControl, connected: List<String>, terminals: () -> Map<String, List<String>>) {
        val due = connected.associateWith { nextDue[it] ?: 0L }.toMutableMap()
        try {
            coroutineScope {
                while (isActive && due.isNotEmpty()) {
                    if (requests.tryReceive().isSuccess) due.replaceAll { _, _ -> 0L }
                    val now = elapsedMs()
                    val ready = due.filterValues { it <= now }.keys
                    if (ready.isEmpty()) {
                        val wait = (due.values.min() - now).coerceAtLeast(1)
                        if (withTimeoutOrNull(wait) { requests.receive() } != null) due.replaceAll { _, _ -> 0L }
                        continue
                    }
                    val running = terminals()
                    _state.value = _state.value.copy(refreshing = true)
                    val answers = ready.associateWith { host -> async { control.ask(host, running[host].orEmpty()) } }
                    for ((host, answer) in answers) {
                        val batch = answer.await()
                        val hosts = _state.value.hosts
                        _state.value = _state.value.copy(hosts = hosts + (host to (hosts[host] ?: unasked).refresh(host, batch, clockMs())))
                        val failed = if (batch == null || retryable(batch)) ((failures[host] ?: 0) + 1).coerceAtMost(3) else 0
                        failures[host] = failed
                        due[host] = elapsedMs() + (EVERY_MS shl failed).coerceAtMost(SELDOM_MS)
                        nextDue[host] = due.getValue(host)
                    }
                    _state.value = _state.value.copy(refreshing = false)
                }
            }
        } finally {
            _state.value = _state.value.copy(refreshing = false)
        }
    }

    companion object {
        private const val EVERY_MS = 60_000L
        private const val SELDOM_MS = 300_000L // from the third failure in a row

        fun codex(elapsedMs: () -> Long) =
            QuotaFeed(SessionControl::codexUsage, CodexTranscript.AccountUsageBatch::retryable, CodexQuotaHost(), elapsedMs)

        fun agy(elapsedMs: () -> Long) =
            QuotaFeed(SessionControl::agyUsage, AgyTranscript.AccountUsageBatch::retryable, AgyQuotaHost(), elapsedMs)
    }
}
