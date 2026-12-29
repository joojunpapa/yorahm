package com.yorahm.watch

import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.Alert
import com.yorahm.core.state.StreamState
import com.yorahm.core.state.canonicalAddress
import com.yorahm.core.state.mergeSessions
import com.yorahm.core.system.Can
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.state.ownerOf
import com.yorahm.ssh.Address
import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshConnector
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshHost
import com.yorahm.ssh.patienceMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps one SSH connection per machine the current [Mode] needs, over it a stream for each of the machine's [SessionSystem]s, and folds what
 * they all tell into one [WatchState] (D46·D47·D48·D53·D85·D264).
 *
 *  - Which session systems it has a machine is asked when it is connected and when somebody opens the app. The stream of the one that nearly
 *    everybody has does not wait for that. A machine that has none stays connected, and is none that is lost ([Link.NO_SYSTEM]). One that had been
 *    there and is missing is asked for again, and told as silent meanwhile.
 *  - A stream that ends or fails is begun again after a wait of its own, over the same connection, and the others go on meanwhile. Only when
 *    none is left is the machine asked whether it still answers, and connected anew if not; how, and after what wait, is its [Dialer]'s
 *    part. A network change only checks the live connections (D85: Tailscale keeps TCP alive across Wi-Fi ↔ LTE, measured over 36 h).
 *  - One that is linked by way of the background machine ([Middle]) moves to a way of its own once there is one: the event streams first, and what is
 *    under way ends where it began.
 *  - Switching mode keeps the connections the new mode still needs and starts new streams on them; the rest close.
 *  - Every list is compared with what was known before it (acrossDrop), live events only with the last view.
 */
class Supervisor(
    private val connector: SshConnector,
    private val credentials: SshCredentials,
    private val config: WatchConfig,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val backoff: Backoff = Backoff(),
    /** What can keep the sessions on a machine, as far as the phone knows. */
    private val systems: SessionSystems = SessionSystems.KNOWN,
    private val around: Surroundings = JavaSurroundings(),
    /** A word that this phone alone has, for its streams: by it a machine tells those that were left behind when the phone's address went ([RemoteCommand.newest]). */
    private val mark: String? = null,
) {
    private val _state = MutableStateFlow(WatchState(known = systems))
    val state: StateFlow<WatchState> = _state

    private val _alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 64)
    val alerts: SharedFlow<Alert> = _alerts

    private val lock = Mutex()
    private val tracker = AlertTracker()
    private val drops = DropWatch()
    /** [stop] walks through it on the app's main thread, while others fill it under the lock. */
    private val links: MutableMap<String, HostLink> = ConcurrentHashMap()
    /** What is under way on each machine and needs it linked, whatever the mode ([holding]). */
    private val held = mutableMapOf<String, MutableSet<Any>>()
    private val _busy = MutableStateFlow(false)

    /** Something is under way on some machine ([holding]). */
    val busy: StateFlow<Boolean> = _busy

    /** Those that were let go last, by their machines: what is known of these holds when they are linked again. */
    private val parted = mutableMapOf<String, HostLink>()

    /** [stop] was called: another one watches by now, with other settings perhaps. */
    @Volatile
    private var over = false
    @Volatile
    private var mode = Mode.FOREGROUND

    private var started = false
    private val phone = MutableStateFlow(PhoneNetwork.UNTOLD)

    /** The background machine's own link, as the others need to know it. */
    private val middle = MutableStateFlow<Middle.State>(Middle.State.Away)

    /** D95: when the phone last changed networks; a link that falls right after that was not cut off by the battery's care. */
    @Volatile
    private var movedAtMs: Long? = null

    /** D86: fixed keepalive set by the night measurement; null = automatic (D280). */
    @Volatile
    var keepAliveForced: Int? = null
        private set

    @Volatile
    private var lastKeepAliveSec: Int = config.keepAliveSec

    /** D86·D280: the keepalive the background link uses now (or the forced night value, or the default before it is linked). */
    val keepAliveSec: Int
        get() = keepAliveForced ?: lastKeepAliveSec

    fun start(initial: Mode) {
        check(!started) { "already started" }
        started = true
        request(initial)
    }

    @Volatile
    private var requested: Mode? = null

    /**
     * From the service, one call per start command, in order. Each call is applied in its own coroutine and those can
     * run out of order (back to the list, home, open again within a second), so each applies the *latest* request —
     * the last one asked always wins, the one of [start] among them: the system starts the service again while somebody opens the app, and
     * the app was in front then with all but one machine closed. (Seen once on the emulator, 2026-12-01; whether by this is not known.)
     */
    fun request(newMode: Mode) {
        requested = newMode
        scope.launch { lock.withLock { change(requested ?: newMode) } }
    }

    suspend fun setMode(newMode: Mode): Unit = lock.withLock { change(newMode) }

    private fun change(newMode: Mode) {
        if (over) return
        if (newMode == Mode.FOREGROUND) { drops.reset(); _state.value = _state.value.copy(repeatedDrops = false) } // seen; count afresh
        mode = newMode
        if (newMode == Mode.FOREGROUND || config.backgroundHost !in links) dialled()
        val wanted = config.hostsFor(newMode).associateBy { it.name }
        (links.keys - wanted.keys - held.keys).toList().forEach(::letGo)
        for ((name, host) in wanted) {
            val existing = links[name]
            if (existing == null) linkTo(host)
            else {
                // Same connection, new streams; the gap check follows their filtering. A connection that no longer carries anything shows as the old ones end
                // (SshConnection.lines).
                existing.streams.forEach { s -> s.told = s.told?.copy(filtered = newMode == Mode.BACKGROUND) }
                if (existing.live != null) existing.beginAnew()
                if (newMode == Mode.FOREGROUND) { existing.nudge(); existing.ask() }
            }
        }
        publish()
    }

    /**
     * The live connection to [host], for work beside the event streams (the conversation view, D97). Null when there is none. It can be there while
     * the machine counts as down, because none of its session systems answers. What is under way on it is finished, also when the app leaves the
     * screen meanwhile.
     */
    suspend fun connection(host: String): SshConnection? = lock.withLock { links[host]?.live }?.let { Beside(host, it) }

    /**
     * [block] with [host] linked for as long as it takes, a message with photos on its way there for instance. In the background only one machine
     * stays linked (D47): the others were let go the moment the app left the screen, and what was going up was cut off (2026-12-24).
     */
    suspend fun <T> holding(host: String, block: suspend () -> T): T {
        val hold = Any()
        lock.withLock {
            if (over) return@withLock
            held.getOrPut(host) { mutableSetOf() } += hold
            _busy.value = true
            // Let go just before: the app was quicker than what was to be sent.
            if (started && host !in links) config.hosts.firstOrNull { it.name == host }?.let(::linkTo)
        }
        // On a connection that is dead without a sign nothing ever ends.
        val limit = scope.launch { delay(HELD_MAX_MS); release(host, hold) }
        try {
            return block()
        } finally {
            limit.cancel()
            withContext(NonCancellable) { release(host, hold) }
        }
    }

    private suspend fun release(host: String, hold: Any) = lock.withLock {
        val left = held[host] ?: return@withLock
        if (!left.remove(hold) || left.isNotEmpty()) return@withLock
        held -= host
        if (host in links && config.hostsFor(mode).none { it.name == host }) { letGo(host); publish() }
        _busy.value = held.isNotEmpty()
    }

    private fun linkTo(host: SshHost) {
        links[host.name] = HostLink(host, parted.remove(host.name)).also { it.start() }
    }

    private fun letGo(host: String) {
        links.remove(host)?.let { it.stop(); parted[host] = it }
        setLink(host, Link.CLOSED)
        setVia(host, null)
    }

    private inner class Beside(private val host: String, private val live: Live) : SshConnection by live.connection {
        override suspend fun exec(command: String) = holding(host) { live.using { it.exec(command) } }
        override suspend fun exec(command: String, input: ByteArray) = holding(host) { live.using { it.exec(command, input) } }
        override suspend fun upload(remotePath: String, input: java.io.InputStream) = holding(host) { live.using { it.upload(remotePath, input) } }
        override suspend fun download(remotePath: String, output: java.io.OutputStream, maxBytes: Long) = holding(host) { live.using { it.download(remotePath, output, maxBytes) } }
        override suspend fun size(remotePath: String) = live.using { it.size(remotePath) }
        override suspend fun readRange(remotePath: String, offset: Long, length: Int) = live.using { it.readRange(remotePath, offset, length) }

        /** One that goes on without an end is no reason to keep a connection that another has replaced. It ends with it then, and quietly: whoever listens begins anew. */
        override fun lines(command: String): Flow<String> = flow {
            val on = live.now()
            emitAll(on.connection.lines(command).catch { if (on.now() === on) throw it })
        }
    }

    /** The connection of a [HostLink], until another one takes its place. */
    private class Live(linked: Linked) {
        val connection = linked.connection
        val at = linked.at
        val through = linked.through
        private val users = MutableStateFlow(0)
        private var next: Live? = null

        /** Of no use any more: it has fallen, or a better one is there. */
        val over = CompletableDeferred<Unit>()

        /** Something is under way on it. */
        val busy get() = users.value > 0

        @Synchronized
        fun now(): Live = next?.now() ?: this

        @Synchronized
        fun giveWay(to: Live) { next = to }

        /** [work] on this one, or on the one that has replaced it. It ends where it began. */
        suspend fun <T> using(work: suspend (SshConnection) -> T): T {
            val on = enter()
            try {
                return work(on.connection)
            } finally {
                on.users.update { it - 1 }
            }
        }

        @Synchronized
        private fun enter(): Live = next?.enter() ?: also { users.update { it + 1 } }

        private var appliedKeepAlive: Int = -1

        @Synchronized
        fun applyKeepAlive(sec: Int) {
            if (appliedKeepAlive == sec) return
            appliedKeepAlive = sec
            connection.setKeepAlive(sec)
        }

        /** Once nothing is under way on it any more. After [giveWay] nothing begins. */
        suspend fun closeWhenIdle() = try {
            users.first { it == 0 }
        } finally {
            connection.close()
        }
    }

    /** What the phone does to sessions, over these connections and by what is known here of the sessions. */
    fun control() = SessionControl(::connection, startsIn = ::startsIn, systems = systems, state = { state.value })

    /**
     * The session system that a new session on [host] goes to ([WatchState.startsIn]). Null: it has none. While the machine is being asked this
     * waits, unless the very first one speaks: none goes before that.
     */
    suspend fun startsIn(host: String): SessionSystem? {
        val link = lock.withLock { links[host] } ?: return systems.all.first() // not linked, so nothing will come of it anyway
        val speaks = lock.withLock { link.streams.firstOrNull()?.takeIf { it.state == SystemState.THERE }?.system }
        if (speaks != systems.all.first()) link.asking.first { !it }
        return lock.withLock { state.value.startsIn(host) }?.let { name -> systems.all.find { it.name == name } }
    }

    /** D86: fixes the keepalive of every live link and new links to [sec]; null returns to the automatic rule (D280). */
    suspend fun setKeepAlive(sec: Int?) = lock.withLock {
        keepAliveForced = sec
        refreshKeepAlive()
    }

    /** For a connection that is just being made, before its session systems have reported. */
    private fun initialInterval(): Int = KeepAliveRule.intervalSec(
        usable = phone.value.usable,
        mode = mode,
        ready = false,
        hearsWork = config.workingInBackground,
        sessions = emptyList(),
        activeSec = config.keepAliveSec,
        forcedSec = keepAliveForced,
    )

    private fun intervalFor(link: HostLink): Int {
        val said = link.known || systems.all.size == 1 && link.streams.any { it.told?.running != null }
        val ready = link.live != null && said && link.counted.all { it.told != null && !it.silent }
        val sessions = link.streams.flatMap { it.told?.sessions?.values.orEmpty() }
        return KeepAliveRule.intervalSec(
            usable = phone.value.usable,
            mode = mode,
            ready = ready,
            hearsWork = config.workingInBackground,
            sessions = sessions,
            activeSec = config.keepAliveSec,
            forcedSec = keepAliveForced,
        )
    }

    private fun refreshKeepAlive() {
        links.values.forEach { link ->
            val sec = intervalFor(link)
            link.lives().forEach { it.applyKeepAlive(sec) }
        }
        lastKeepAliveSec = links[config.backgroundHost]?.let(::intervalFor) ?: initialInterval()
    }

    /** What Android has told last, while it is only the routes of the VPN that are others, and the wait for what else comes together with that. */
    private var rerouted: PhoneNetwork? = null
    private var gathering: Job? = null
    private val told = Any()

    /**
     * Where the phone is now. Machines that are not linked are dialled from there at once; the live connections are only checked, not dropped
     * (D85) — and not while there is no network, since a VPN's outlive a gap. An equal value is no change. Routes that come and go with the machines of others
     * do so in bursts, and each change has every machine asked whether it is still there: those that come together count once.
     */
    fun networkChanged(now: PhoneNetwork) {
        synchronized(told) {
            rerouted = null
            val before = phone.value
            if (now == before) return
            if (now.place != before.place) return moved(now)
            rerouted = now
            if (gathering == null) gathering = scope.launch {
                delay(ROUTES_MS)
                synchronized(told) { gathering = null; rerouted?.let(::moved); rerouted = null }
            }
        }
    }

    private fun moved(now: PhoneNetwork) {
        val before = phone.value
        // Told to be on its way it has to be dialled, or the others wait for nothing.
        if (now.place != before.place || links[config.backgroundHost]?.dialer?.matters(before, now) == true) dialled()
        phone.value = now
        if (now.place.copy(blocked = before.blocked) != before.place) movedAtMs = clock() // being held back is no move: it is what D95 looks for
        scope.launch {
            lock.withLock {
                links.values.forEach { link ->
                    val sec = intervalFor(link)
                    link.lives().forEach { tell(it, sec) }
                }
                lastKeepAliveSec = links[config.backgroundHost]?.let(::intervalFor) ?: initialInterval()
                check(anew = now.place != before.place)
            }
        }
    }

    private fun tell(on: Live, sec: Int) { on.applyKeepAlive(sec); on.connection.setReachable(phone.value.usable) }

    /** Without a network the silence of a machine says nothing, so a check that is under way is over as well. [anew] = one under way begins again. */
    private fun check(anew: Boolean) = links.values.forEach { if (phone.value.usable) it.probe(anew) else it.leaveOff() }

    /** The phone was asleep for long: what stood still goes on now, and the live connections are checked. */
    fun wake() {
        scope.launch { lock.withLock { check(anew = false); links.values.forEach { it.nudge(forget = false) } } }
    }

    /** Somebody asks for these machines now, and may have put right what kept them away. The background machine may be the only way to them. */
    fun retry(hosts: Collection<String>) {
        scope.launch {
            lock.withLock {
                dialled()
                links.filter { (name, link) -> name in hosts || name == config.backgroundHost && link.live == null }.values.forEach { it.nudge(); it.ask() }
            }
        }
    }

    /** The background machine is about to be dialled, if it is not linked. The others start in the same moment, and must not find it given up. */
    private fun dialled() = middle.compareAndSet(Middle.State.Away, Middle.State.Coming)

    fun stop() {
        over = true
        // Each is taken out and stopped by itself: one that came in between a walk through all and the clearing was thrown away still dialling.
        links.keys.forEach { links.remove(it)?.stop() }
        // Whoever was just linking a machine as this was called has done so by the time the lock is free.
        scope.launch { lock.withLock { links.values.forEach { it.stop() }; links.clear(); held.clear(); _busy.value = false } }
    }

    private fun command(system: SessionSystem): String =
        if (mode == Mode.FOREGROUND) system.full else system.background(config.workingInBackground)

    /**
     * The one that is to stay. Not the first look at a new way: there the one that it is to replace still counts. With the names of the machine and of the
     * session system in its mark, since somebody may have one machine in the list twice, and a machine may have several systems: they would end each other's
     * for ever.
     */
    private fun lasting(host: SshHost, system: SessionSystem): String =
        command(system).let { if (mark == null) it else RemoteCommand.newest("$mark-${system.name}-${host.name}".replace(Regex("[^A-Za-z0-9._-]"), "-").take(140), it) }

    /** A change in what is known of [link]. One that was let go meanwhile has no say any more, and another may stand in its place: null then. */
    private suspend fun <T> about(link: HostLink, change: () -> T): T? = lock.withLock { if (links[link.name] === link) change() else null }

    /** The same for one of its streams: that of a system which is not there has no say either. */
    private suspend fun <T> about(link: HostLink, stream: Stream, change: () -> T): T? = about(link) { if (stream in link.there) change() else null }

    /** These session systems are there, the machine has said, [waited] after it was asked before; null: somebody has just opened the app, or taps. */
    private suspend fun onFound(link: HostLink, said: List<SessionSystem>, waited: Long?) = about(link) {
        link.streams = systems.all.mapNotNull { system ->
            val had = link.streams.find { it.system == system }
            when {
                // One that tells of its sessions is there whatever the machine says: its program can be missing for a moment, as it is brought up to date.
                system in said || had?.state == SystemState.THERE -> (had ?: Stream(system)).also { it.found() }
                had != null && had.misses(lookedMs = if (mode == Mode.FOREGROUND) waited ?: 0 else 0) -> had
                else -> null
            }
        }
        link.known = true
        if (link.there.isEmpty()) setLink(link.name, Link.NO_SYSTEM)
        publish()
    }

    /**
     * After how long the machine is asked for its session systems once more, when [waited] was the last time. Null: not before somebody opens the
     * app or it is connected anew. It is asked on as long as nothing can ring there, as long as one is missing that had been there, and as long as it
     * has never said which it has: there may be one of which nobody hears then. Soon at first, for an hc that is being brought up to date is missing
     * for a moment; then every minute, as somebody may be installing one just now. In a pocket more seldom, unless it can be hc that is found.
     * Also one that is taken for gone may come back, and it would without a word: it is asked for ever more seldom, so that costs next to nothing.
     */
    private suspend fun askAgain(link: HostLink, waited: Long?): Long? = about(link) {
        val awaited = link.counted.filter { it.missingMs != null }.map { it.system }
        val said = link.known || systems.all.size == 1 && link.streams.any { it.told?.running != null } // that one is all that there could be
        when {
            !said || link.there.isEmpty() || awaited.isNotEmpty() -> backoff.next(waited, longest(forHc = link.there.isEmpty() || HcSystem in awaited))
            link.streams.any { it.gone } -> backoff.next(maxOf(waited ?: 0, backoff.maxMs), Long.MAX_VALUE)
            else -> null
        }
    }

    /**
     * The longest wait before what is silent is tried once more. Nobody is looking while the app is closed, and each try costs packets. But hc's
     * alerts are what people have the app for: when it can be hc that speaks again this is a minute then too.
     */
    private fun longest(forHc: Boolean) = if (mode == Mode.FOREGROUND || forHc) backoff.maxMs else backoff.slowMs

    private suspend fun onMessage(link: HostLink, stream: Stream, message: HcMessage) = about(link, stream) {
        val told = (stream.told ?: StreamState(link.name, filtered = mode == Mode.BACKGROUND, from = stream.system)).apply(message, clock())
        stream.told = told
        if (told.running != null && stream.silent) {
            stream.silent = false
            setLink(link.name, Link.UP)
        }
        if (link.name == config.backgroundHost) message.owners(link.name).forEach { name -> links[name]?.let { if (it.live == null) it.dialer.seen() } }
        val list = message is HcMessage.Snapshot || message is HcMessage.Listed && message.system == told.system // one that was taken
        val alerts = tracker.update(merged(), clock(), acrossDrop = list, from = link.name, system = stream.system.name.takeIf { message is HcMessage.Whole })
        publish()
        alerts.forEach { _alerts.tryEmit(it) }
    }

    /**
     * The machines that a line from [host] has word of. hc says nothing when it loses another machine, and sends its whole list again once it has it back
     * (0.1.21, measured), so one that is named was there just now.
     */
    private fun HcMessage.owners(host: String): Set<String> = when (this) {
        is HcMessage.Snapshot -> terminals.mapTo(mutableSetOf()) { ownerOf(canonicalAddress(host, it.address)) }
        is HcMessage.Event -> setOf(ownerOf(canonicalAddress(host, terminal)))
        is HcMessage.Listed -> terminals.mapTo(mutableSetOf()) { ownerOf(canonicalAddress(host, it.address)) }
        is HcMessage.Told -> setOf(ownerOf(canonicalAddress(host, terminal.address)))
        else -> emptySet()
    }

    /**
     * How it stands with its connection: only here [Middle] and [WatchState.via] follow that, for a machine whose session systems are all silent is still
     * linked. [through] = the machine by way of which that is so; [at] = where one that is up was found; [fell]: a connection that was there is gone.
     */
    private suspend fun onLink(link: HostLink, now: Link, through: String? = null, at: Address? = null, fell: Boolean = false) = about(link) {
        // A machine that is down leaves the merge, so its sessions fall back to a relay copy (or disappear from the
        // screen); the tracker still remembers them for the comparison after reconnect.
        if (now != Link.UP) link.streams.forEach { it.forget() }
        else (link.streams - link.there.toSet()).forEach { it.silent = true } // what was missing is so still, until the machine says otherwise
        // One that fell because the phone went elsewhere, or into a tunnel, tells nothing about the battery's care (D95).
        val cutOff = fell && phone.value.joined != null && movedAtMs.let { it == null || clock() - it > MOVED_MS }
        if (cutOff && mode == Mode.BACKGROUND && link.name == config.backgroundHost && drops.drop(clock())) {
            _state.value = _state.value.copy(repeatedDrops = true)
        }
        setLink(link.name, now)
        setVia(link.name, through)
        publish()
        if (link.name == config.backgroundHost) middle.value = when {
            at != null -> Middle.State.There(at)
            now == Link.CONNECTING -> Middle.State.Coming
            else -> Middle.State.Away
        }
    }

    /** One that gave no answer is only being tried: that takes some seconds, and for so long an empty list would pass for the truth. */
    private suspend fun onBegun(link: HostLink, stream: Stream) = about(link, stream) {
        stream.open = true
        if (!stream.silent) setLink(link.name, Link.UP)
        publish()
    }

    /**
     * What it had told leaves the merge, as with a machine that is down. One where none is left that speaks, or may be about to, counts as down (D85):
     * nobody tells what goes on there. True when no stream is left at all.
     */
    private suspend fun onEnded(link: HostLink, stream: Stream) = about(link, stream) {
        stream.forget()
        stream.silent = true
        if (link.there.none { it.open && !it.silent }) setLink(link.name, Link.DOWN)
        publish()
        link.there.none { it.open }
    }

    private fun setLink(host: String, link: Link) {
        _state.value = _state.value.copy(links = _state.value.links + (host to link))
    }

    private fun setVia(host: String, through: String?) {
        _state.value = _state.value.run { copy(via = if (through == null) via - host else via + (host to through)) }
    }

    private fun told() = links.mapValues { (_, link) -> link.streams.mapNotNull { it.told } }.filterValues { it.isNotEmpty() }

    private fun merged() = mergeSessions(told().values.flatten())

    private fun publish() {
        _state.value = _state.value.copy(
            mode = mode,
            systems = links.mapValues { (_, link) -> link.counted.mapNotNull { s -> s.state?.let { s.system.name to it } }.toMap() }.filterValues { it.isNotEmpty() },
            systemsCan = links.mapValues { (_, link) -> link.counted.associate { it.system.name to it.can } },
            sessions = merged(),
            workTimes = tracker.workTimes(),
            skippedLines = told().mapValues { (_, all) -> all.sumOf { it.skippedLines } },
        )
        refreshKeepAlive()
    }

    /** The stream of one session system on one machine, as far as it is known. Changes only under the [lock]. [guessed]: nobody has said yet that it is there. */
    private class Stream(val system: SessionSystem, private var guessed: Boolean = false) {
        /** Null: nothing, or nothing that still holds. */
        var told: StreamState? = null
            set(value) { field = value; value?.system?.let { can = Can.allowed(system.adapter.can, Can.of(it.can)) } }

        /** What can be done with it. That holds while it is silent, too. */
        var can: Set<Can> = system.adapter.can
            private set

        /** It has begun, and has not ended by itself. */
        var open = false

        /** It has ended by itself, or is missing on the machine, and the system has not said a word since. */
        var silent = false

        /** Null: it is there. Else the machine says that it is missing, and so long the app has been open since. */
        var missingMs: Long? = null
            private set

        val state: SystemState? get() = if (silent) SystemState.SILENT else told?.running?.let { if (it) SystemState.THERE else SystemState.NOT_RUNNING }

        fun forget() { told = null; open = false; silent = false }

        /** The machine says that it is there, or it has said so itself. */
        fun found() {
            if (missingMs != null) forget()
            missingMs = null
            guessed = false
        }

        /**
         * It is missing, and nobody waits for it any more. As it is brought up to date its program is missing for a moment, so one that is missing counts as
         * one that gives no answer. Or somebody has taken it off the machine: that is taken for sure when it has not come back for five minutes in which
         * somebody could see that it is waited for.
         */
        val gone get() = (missingMs ?: 0) >= GONE_MS

        /** The machine says that it is not there. False: there is nothing of it that could be missed. [lookedMs] = so much longer the app has been open meanwhile. */
        fun misses(lookedMs: Long): Boolean {
            if (guessed || state == SystemState.NOT_RUNNING) return false
            forget()
            silent = true
            missingMs = (missingMs ?: 0) + lookedMs
            return true
        }
    }

    /**
     * One machine: connect, hold a stream for each of its session systems, connect again after a real drop, and move once there is a better way.
     * [before] = its link until it was let go: in a pocket only one machine stays linked, and what the others had is not to be found out anew each
     * time that the app is opened.
     */
    private inner class HostLink(private val host: SshHost, before: HostLink?) {
        val name get() = host.name

        /**
         * One for each session system that is there, and for one that had been and is missing, in the phone's order. Until the machine has said which those
         * are it is the first one that the phone knows, and after a drop those of before. Changes only under the [lock], and is read without it here.
         */
        @Volatile
        var streams: List<Stream> = before?.streams?.onEach { it.forget() } ?: listOf(Stream(systems.all.first(), guessed = true))
        val there get() = streams.filter { it.missingMs == null }

        /** Those that a person hears of. Where there is none at all, that is what is said. */
        val counted get() = if (there.isEmpty()) emptyList() else streams.filter { !it.gone }

        /** It has said once which are there. */
        var known = false
        private val questions = MutableStateFlow(0)

        /** The machine has not yet said which are there, and will within some seconds, or not at all. */
        val asking = MutableStateFlow(false)
        private val wayIn = config.hosts.firstOrNull { it.name == config.backgroundHost && it.name != host.name }?.let { Middle(it, middle) }
        val dialer = Dialer(host, connector, credentials, ::initialInterval, phone, around, backoff, { mode == Mode.BACKGROUND }, clock, wayIn)
        private val nudges = MutableStateFlow(0)

        /** With each of its steps every stream begins anew, for the mode of that moment ([keep]). */
        private val anew = MutableStateFlow(0)
        private var job: Job? = null
        private var probing: Job? = null
        @Volatile
        var live: Live? = null
            private set

        /** Those that have given way to a better one, for as long as something is under way on them. */
        private val leaving: MutableSet<Live> = ConcurrentHashMap.newKeySet()
        fun lives(): Collection<Live> = leaving + listOfNotNull(live)

        fun start() {
            job = scope.launch {
                var lookMs = LOOK_FIRST_MS
                while (true) {
                    var on = Live(dialer.connect { link, through -> onLink(this@HostLink, link, through) })
                    while (true) {
                        val up = clock()
                        behind = false // its streams will be the ones for the mode of that moment
                        live = on
                        tell(on, initialInterval()) // the network may have gone, or come, while it was being made
                        val better = try {
                            hold(on, lookMs)
                        } catch (e: Throwable) {
                            live = null
                            on.connection.close()
                            throw e
                        }
                        // One that does not hold would only make the conversation begin anew again and again.
                        if (on.through == null) lookMs = if (clock() - up < backoff.stableMs) LOOK_LATER_MS else LOOK_FIRST_MS
                        if (better == null) {
                            live = null
                            on.connection.close()
                            onLink(this@HostLink, Link.DOWN, fell = true)
                            dialer.fell(upMs = clock() - up)
                            break
                        }
                        val old = on
                        leaving += old
                        old.giveWay(better)
                        // It begins whatever happens: let go in this very moment, nobody else would close that connection.
                        @OptIn(DelicateCoroutinesApi::class)
                        launch(start = CoroutineStart.ATOMIC) { try { old.closeWhenIdle() } finally { leaving -= old } }
                        on = better
                    }
                }
            }
        }

        /**
         * Until it is of no use any more: null then. One that leads through the middle also ends when a better one is found: that one then. What the sessions
         * were stays told as it moves, or the list would blink.
         */
        private suspend fun hold(on: Live, lookMs: Long): Live? {
            var better: Live? = null
            try {
                asking.value = true
                onLink(this, if (there.isEmpty()) Link.NO_SYSTEM else Link.UP, on.through, on.at)
                coroutineScope {
                    launch { on.connection.ended(); on.over.complete(Unit) } // without a stream nothing else would tell
                    launch { keepAll(on) }
                    if (on.through != null) launch { better = ownWay(lookMs); on.over.complete(Unit) }
                    on.over.await()
                    coroutineContext.cancelChildren()
                }
            } catch (e: CancellationException) {
                better?.connection?.close()
                throw e
            } catch (_: Exception) {
                // it fell
            } finally {
                asking.value = false
            }
            return better
        }

        /**
         * A way without the machine in the middle, on which the sessions can be had ([tells]). Looked for on every new network, when the app comes to the front,
         * and now and then while it is there; at first soon, because what was only slow to answer is there by then.
         */
        private suspend fun ownWay(firstMs: Long): Live {
            var wait = firstMs
            val change = combine(phone, nudges, ::Pair)
            var from = change.first()
            while (true) {
                withTimeoutOrNull(wait) { change.first { (at, asked) -> asked != from.second || dialer.matters(from.first, at) } }
                from = change.first()
                wait = LOOK_MS
                if (mode == Mode.BACKGROUND) continue // only what is on its way keeps it linked, and that ends where it is
                val found = dialer.direct()?.let(::Live) ?: continue
                try {
                    if (tells(found.connection)) return found
                } catch (e: CancellationException) {
                    found.connection.close()
                    throw e
                }
                found.connection.close()
            }
        }

        /**
         * One of the session systems that speak on the way that is there, or are about to, says its list on this one too: that, since a login's own scripts may
         * say a line first. Where there is none, or all are silent, the machine has to say which it has, or it would never leave the way through the middle.
         */
        private suspend fun tells(c: SshConnection): Boolean {
            val speak = lock.withLock { there.filter { !it.silent }.let { all -> all.filter { it.state != null }.ifEmpty { all } }.map { it.system } }
            if (speak.isEmpty()) return answer(c) != null
            val lists = speak.map { system -> c.lines(command(system)).map(system::parse).filter { it is HcMessage.Snapshot || it is HcMessage.Listed }.catch { } }
            return withTimeoutOrNull(BEGIN_MS) { lists.merge().firstOrNull() } != null
        }

        /** Which session systems are there is to be asked again: somebody has opened the app, or taps. */
        fun ask() = questions.update { it + 1 }

        /** A stream for each session system that is there, and for one that is found later as well. */
        private suspend fun keepAll(on: Live): Unit = coroutineScope {
            val kept = mutableMapOf<Stream, Job>()
            fun keepThem() = there.let { all ->
                (kept.keys - all.toSet()).forEach { kept.remove(it)?.cancel() }
                for (stream in all) kept.getOrPut(stream) { launch { keep(stream, on) } }
            }
            keepThem()
            questions.collectLatest {
                var waited: Long? = null
                while (true) {
                    asking.value = true
                    answer(on.connection)?.let { onFound(this@HostLink, it, waited) } // no answer leaves everything as it was
                    keepThem()
                    asking.value = false
                    waited = askAgain(this@HostLink, waited) ?: break
                    delay(waited)
                }
            }
        }

        /** Which of them the machine says are there; null: it says nothing in time, or nothing that can be understood. */
        private suspend fun answer(on: SshConnection): List<SessionSystem>? {
            var said: List<SessionSystem>? = null
            try {
                // To its end, which comes with the answer: to break it off then would only take more packets.
                withTimeoutOrNull(ASK_TIMEOUT_MS) { on.lines(systems.here).collect { line -> said = systems.found(line) ?: said } }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive() // asked anew, or let go
            }
            return said
        }

        /**
         * One stream for as long as there is the connection: from the beginning with each change of mode, and again whenever it has ended. Each has a
         * loop of its own, so that one that hangs, or that cannot be had, keeps none of the others waiting.
         */
        private suspend fun keep(stream: Stream, on: Live): Unit = anew.collectLatest {
            var waited: Long? = null
            var failed = 0
            while (true) {
                val from = clock()
                var nothing = true // not a line, and no end either: as good as never begun
                onBegun(this, stream)
                try {
                    on.connection.lines(lasting(host, stream.system)).collect { line ->
                        nothing = false
                        onMessage(this, stream, stream.system.parse(line))
                    }
                    nothing = false
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive() // another mode, or let go
                }
                failed = if (nothing) failed + 1 else 0
                val lasted = clock() - from
                val asked = nudges.value
                // That it says nothing can be because it is not there, and that the machine is about to say. Until then it is no silence yet.
                if (stream.told?.running == null) asking.first { !it }
                // That a stream is over says nothing about the connection. While another one goes on, that one would tell; after the last the machine
                // is asked. It may answer and still take no more commands on this connection: when it has not twice in a row, a new one is made. Not
                // while something is under way on it, which may be just what leaves no room for a command, and would be cut off (D268).
                if (onEnded(this, stream) == true && (failed > 1 && !on.busy || !answers(on))) on.over.complete(Unit)
                waited = backoff.next(waited.takeIf { lasted < backoff.stableMs }, longest(forHc = stream.system == HcSystem))
                if (withTimeoutOrNull(waited) { nudges.first { it != asked } } != null) waited = null
            }
        }

        /** Only judged with a network, as in [check]: when that goes in the middle of it, it is asked anew once there is one again. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun answers(on: Live): Boolean =
            phone.map { it.usable }.distinctUntilChanged().mapLatest { if (it) on.connection.alive(patienceFor(on)) else null }.filterNotNull().first()

        /**
         * The streams are still those for the mode before. To end one one has to hear from the machine: where nothing comes through, its silence would cost the
         * connection, and with it the photo that is on its way (D268). So that waits until there is a network again, and with something on its way until the
         * machine has answered from there. With nothing at stake a dead connection is found out soonest by ending its streams.
         */
        @Volatile
        private var behind = false

        fun beginAnew() {
            if (phone.value.usable && (probing == null || live?.busy != true)) anew.update { it + 1 } else behind = true
        }

        /**
         * Somebody is looking, or the phone is awake again: whatever waits for a clock, for a way to the machine, for a better one, or for a session system
         * that gave no answer, is tried now.
         */
        fun nudge(forget: Boolean = true) {
            dialer.nudge(forget)
            nudges.update { it + 1 }
        }

        fun probe(anew: Boolean) {
            val on = live ?: return
            if (!anew && probing != null) return // while such changes kept coming, a dead one was never found out
            leaveOff() // the phone has gone on: the machine gets its time from here
            val patience = patienceFor(on)
            probing = scope.launch {
                val there = on.connection.alive(patience)
                lock.withLock {
                    currentCoroutineContext().ensureActive()
                    probing = null
                    // It may have ended by itself meanwhile, and another one be there. That one was not asked, and may be behind as well.
                    if (!there && live === on) on.over.complete(Unit)
                    else if (behind && live != null) { behind = false; this@HostLink.anew.update { it + 1 } }
                }
            }
        }

        private fun patienceFor(on: Live) = if (on.busy) on.connection.patienceMs(PROBE_TIMEOUT_MS) else PROBE_TIMEOUT_MS

        fun leaveOff() {
            probing?.cancel()
            probing = null
        }

        fun stop() {
            job?.cancel()
        }
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 10_000L

        /** Longer than the five seconds that each system has for its answer. */
        const val ASK_TIMEOUT_MS = 10_000L
        const val GONE_MS = 5 * 60_000L

        /** So long a VPN's routes are gathered. Whoever waits for the first of them waits as long. */
        const val ROUTES_MS = 1_500L
        const val MOVED_MS = 60_000L

        /** When a machine that is linked by way of another one is looked for from here again. */
        const val LOOK_FIRST_MS = 20_000L
        const val LOOK_MS = 5 * 60_000L

        /** After a way of its own that did not hold. */
        const val LOOK_LATER_MS = 10 * 60_000L

        /** The first line of a stream is the list of all sessions, which is there at once. */
        const val BEGIN_MS = 10_000L

        /** A hundred megabytes, the most that is taken (D14), over a slow mobile network take some ten minutes. */
        const val HELD_MAX_MS = 15 * 60_000L
    }
}
