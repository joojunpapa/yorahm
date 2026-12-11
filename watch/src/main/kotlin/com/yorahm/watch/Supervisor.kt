package com.yorahm.watch

import com.yorahm.core.hc.HcCommands
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcStreamParser
import com.yorahm.core.state.Alert
import com.yorahm.core.state.StreamState
import com.yorahm.core.state.mergeSessions
import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshConnector
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps one SSH connection per machine the current [Mode] needs and folds their `hc events` into one [WatchState]
 * (D46·D47·D48·D53·D85).
 *
 *  - A machine reconnects only after its stream actually ends or fails, after [Backoff]. A network change only probes
 *    the live connections (D85: Tailscale keeps TCP alive across Wi-Fi ↔ LTE, measured over 36 h).
 *  - Switching mode keeps the connections the new mode still needs and starts a new stream on them; the rest close.
 *  - Every snapshot is compared with what was known before it (acrossDrop), live events only with the last view.
 */
class Supervisor(
    private val connector: SshConnector,
    private val credentials: SshCredentials,
    private val config: WatchConfig,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val backoff: Backoff = Backoff(),
) {
    private val _state = MutableStateFlow(WatchState())
    val state: StateFlow<WatchState> = _state

    private val _alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 64)
    val alerts: SharedFlow<Alert> = _alerts

    private val lock = Mutex()
    private val tracker = AlertTracker()
    private val drops = DropWatch()
    private val streams = mutableMapOf<String, StreamState>()
    private val links = mutableMapOf<String, HostLink>()
    private var mode = Mode.FOREGROUND
    private var started = false

    /** D86: the keepalive the links use now — the night measurement switches it; new connections take it too. */
    @Volatile
    var keepAliveSec: Int = config.keepAliveSec
        private set

    fun start(initial: Mode) {
        check(!started) { "already started" }
        started = true
        scope.launch { setMode(initial) }
    }

    @Volatile
    private var requested: Mode? = null

    /**
     * From the service, one call per start command, in order. Each call is applied in its own coroutine and those can
     * run out of order (back to the list, home, open again within a second), so each applies the *latest* request —
     * the last one asked always wins. (Once on the emulator, 2026-12-01, the other two machines stayed closed after returning to the
     * front; not reproduced, cause unconfirmed — this race is the one visible in the code.)
     */
    fun request(newMode: Mode) {
        requested = newMode
        scope.launch { setMode(requested ?: newMode) }
    }

    suspend fun setMode(newMode: Mode) = lock.withLock {
        if (newMode == Mode.FOREGROUND) { drops.reset(); _state.value = _state.value.copy(repeatedDrops = false) } // seen; count afresh
        mode = newMode
        val wanted = config.hostsFor(newMode).associateBy { it.name }
        (links.keys - wanted.keys).toList().forEach { name ->
            links.remove(name)?.stop()
            streams.remove(name)
            setLink(name, Link.CLOSED)
        }
        for ((name, host) in wanted) {
            val existing = links[name]
            if (existing == null) {
                links[name] = HostLink(host).also { it.start() }
            } else {
                // Same connection, new stream; the gap check follows the new stream's filtering.
                streams[name]?.let { streams[name] = it.copy(filtered = newMode == Mode.BACKGROUND) }
                existing.restartStream()
            }
        }
        publish()
    }

    /** The live connection to [host], for work beside the event stream (the conversation view, D97). Null when not up. */
    suspend fun connection(host: String): SshConnection? = lock.withLock { links[host]?.connection }

    /** D86: changes the keepalive of every live link and of the links made from now on. */
    suspend fun setKeepAlive(sec: Int) = lock.withLock {
        keepAliveSec = sec
        links.values.forEach { it.connection?.setKeepAlive(sec) }
    }

    /** D85: on a network change, check the live connections instead of dropping them. */
    fun networkChanged() {
        links.values.forEach { it.probe() }
    }

    fun stop() {
        links.values.forEach { it.stop() }
        links.clear()
    }

    private fun command(): String =
        if (mode == Mode.FOREGROUND) HcCommands.full else HcCommands.background(config.workingInBackground)

    private suspend fun onMessage(host: String, message: HcMessage) = lock.withLock {
        val before = streams[host] ?: StreamState(host, filtered = mode == Mode.BACKGROUND)
        streams[host] = before.apply(message, clock())
        val alerts = tracker.update(merged(), clock(), acrossDrop = message is HcMessage.Snapshot)
        publish()
        alerts.forEach { _alerts.tryEmit(it) }
    }

    private suspend fun onLink(host: String, link: Link) = lock.withLock {
        // A machine that is down leaves the merge, so its sessions fall back to a relay copy (or disappear from the
        // screen); the tracker still remembers them for the comparison after reconnect.
        if (link != Link.UP) streams.remove(host)
        if (link == Link.DOWN && mode == Mode.BACKGROUND && host == config.backgroundHost && drops.drop(clock())) {
            _state.value = _state.value.copy(repeatedDrops = true)
        }
        setLink(host, link)
        publish()
    }

    private fun setLink(host: String, link: Link) {
        _state.value = _state.value.copy(links = _state.value.links + (host to link))
    }

    private fun merged() = mergeSessions(streams.values)

    private fun publish() {
        _state.value = _state.value.copy(
            mode = mode,
            sessions = merged(),
            workTimes = tracker.workTimes(),
            skippedLines = streams.mapValues { it.value.skippedLines },
        )
    }

    /** One machine: connect, hold a stream, reconnect after a real drop. */
    private inner class HostLink(private val host: SshHost) {
        private var job: Job? = null
        private var streamJob: Job? = null
        @Volatile
        var connection: SshConnection? = null
            private set
        private val restart = Channel<Unit>(Channel.CONFLATED)

        fun start() {
            job = scope.launch {
                var wait: Long? = null
                while (true) {
                    onLink(host.name, Link.CONNECTING)
                    val up = clock()
                    try {
                        connector.connect(host, credentials, keepAliveSec).use { c ->
                            connection = c
                            onLink(host.name, Link.UP)
                            holdStreams(c)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // fall through to reconnect
                    } finally {
                        connection = null
                    }
                    onLink(host.name, Link.DOWN)
                    wait = if (clock() - up >= backoff.stableMs) null else wait
                    wait = backoff.next(wait)
                    delay(wait)
                }
            }
        }

        /** Runs the stream for the current mode; a mode switch restarts it on the same connection. */
        private suspend fun holdStreams(c: SshConnection) = coroutineScope {
            while (true) {
                val ended = CompletableDeferred<Unit>()
                streamJob = launch {
                    try {
                        c.lines(command()).collect { line -> onMessage(host.name, HcStreamParser.parse(line)) }
                    } finally {
                        ended.complete(Unit)
                    }
                }
                val restarted = select {
                    ended.onAwait { false }
                    restart.onReceive { true }
                }
                if (!restarted) return@coroutineScope // the stream ended or failed: drop the connection, reconnect
                streamJob?.cancel()
                streamJob?.join()
            }
        }

        fun restartStream() {
            restart.trySend(Unit)
        }

        fun probe() {
            val c = connection ?: return
            scope.launch {
                val alive = withTimeoutOrNull(PROBE_TIMEOUT_MS) { runCatching { c.exec("true") }.isSuccess } ?: false
                if (!alive) streamJob?.cancel(CancellationException("probe failed"))
            }
        }

        fun stop() {
            job?.cancel()
        }
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 10_000L
    }
}
