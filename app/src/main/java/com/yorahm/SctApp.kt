package com.yorahm

import android.app.Application
import android.app.NotificationManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yorahm.core.hc.WeekUsage
import com.yorahm.ssh.SshCredentials
import com.yorahm.ssh.SshjConnector
import com.yorahm.watch.FeedDisk
import com.yorahm.watch.FeedStore
import com.yorahm.watch.Outbox
import com.yorahm.watch.OwnSetup
import com.yorahm.watch.QuotaFeed
import com.yorahm.watch.ReadingPlace
import com.yorahm.watch.Supervisor
import com.yorahm.watch.WatchInputs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Holds the one [Supervisor] for the process: the service keeps it alive, the screen reads it. */
class SctApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var store: AppStore
        private set

    /**
     * The screen reads it as state and goes on with the next one: after new settings, and when the app comes back after the service has gone
     * with it because nothing is watched in the background (D55). It held on to the one that was stopped, and stayed at 「Connecting」.
     */
    var supervisor by mutableStateOf<Supervisor?>(null)
        private set

    /** What [supervisor] was built from. The settings may have been changed since then. */
    @Volatile
    var builtFrom: WatchInputs? = null
        private set

    /** Something is on its way over the connections that are there (D268, D254). */
    val isGoing: Boolean get() = outbox.isGoing || ownSetup.isGoing || supervisor?.busy?.value == true

    /** The settings have changed, and [supervisor] is still the one from before: until what is on its way has arrived, or the service comes to it. */
    private val _behind = MutableStateFlow(false)
    val behind: StateFlow<Boolean> = _behind

    /** Where the phone is (D180): the service listens, dialling asks. */
    val networks by lazy { PhoneNetworks(this) }

    /**
     * The conversations on screen while the app is in front (several panes on a wide screen) — quiet (D99). One that
     * comes on screen takes its alert away, so an alert is gone once its session was looked at, however it was opened
     * — not only by tapping the alert (D190).
     */
    @Volatile
    var viewing: Set<String> = emptySet()
        set(value) {
            val opened = value - field
            field = value
            if (opened.isNotEmpty()) getSystemService(NotificationManager::class.java).let { nm -> opened.forEach { nm.cancel(it, WatchService.ALERT_ID); nm.cancel(it, WatchService.UNSENT_ID) } }
        }

    /** What can keep the sessions on a machine, as far as this build knows ([knownSystems]). */
    private val systems by lazy { knownSystems(this) }

    /** D148: the conversations' readers and their copies on disk (app cache, transcripts/). */
    val feeds: FeedStore by lazy { FeedStore(scope, feedDisk, systems = systems) }
    private val feedDisk by lazy { FeedDisk(java.io.File(cacheDir, "transcripts")) }

    /**
     * D242: the usage last read — Claude's week, Codex's and Antigravity's limits — kept by the process, not the screen:
     * the screen is built again after the settings, a DeX switch or a return from the background, and showed nothing
     * until every machine had answered again (Antigravity's answer takes seconds).
     */
    internal val codexQuota by lazy { QuotaFeed.codex(SystemClock::elapsedRealtime) }
    internal val agyQuota by lazy { QuotaFeed.agy(SystemClock::elapsedRealtime) }
    var weekUsage by mutableStateOf<WeekUsage?>(null)
    /** When [weekUsage] was read, and from which machines: a newly linked machine is asked at once. */
    var weekUsageRead: Pair<Long, List<String>> = 0L to emptyList()

    /** Unsent input, per session, across tabs, the background and restarts. */
    val drafts: Drafts by lazy { Drafts(this) }

    /** Where somebody reads in the conversations that are open ([ReadingPlace]), by their addresses. */
    val places = mutableMapOf<String, ReadingPlace>()

    /** D268: messages with files on their way. */
    val outbox: Outbox by lazy { Outbox(scope, drafts) }

    /** D254: Yorahm's own session runner on the machines — kept by the app so an install finishes even if the user leaves Settings. */
    val ownSetup: OwnSetup by lazy {
        OwnSetup(
            scope,
            linked = { host, block -> supervisorOrNull()?.holding(host, block) ?: block() },
            connection = { host -> supervisorOrNull()?.connection(host) },
            changed = { host -> supervisorOrNull()?.retry(listOf(host)) },
        )
    }

    override fun onCreate() {
        super.onCreate()
        store = AppStore(this)
        scope.launch { feedDisk.trim(System.currentTimeMillis()) } // a week unopened, or past 50MB
        scope.launch { drafts.sweepAttachments() } // D233: copies of picks sent, taken back or a week old
    }

    /** Null until the machines and the key are set up (D87 — F step); the screen then says what is missing. */
    @Synchronized
    fun supervisorOrNull(): Supervisor? {
        supervisor?.let { return it }
        val from = store.watchInputs() ?: return null
        builtFrom = from
        return Supervisor(SshjConnector(), SshCredentials(from.privateKey), from.config, scope, systems = systems, around = networks, mark = store.streamMark).also { supervisor = it }
    }

    /**
     * The connections follow what is kept now. Asked wherever the settings can have changed since: they are left, the first set-up is done, the app comes or
     * goes. Whoever asks starts the service again, or stops it.
     */
    @Synchronized
    fun follow(): WatchInputs.Next = WatchInputs.leaving(builtFrom, store.watchInputs(), isGoing).also {
        if (it == WatchInputs.Next.RECONNECT || it == WatchInputs.Next.SET_UP) releaseSupervisor()
        _behind.value = it == WatchInputs.Next.LATER
    }

    /** The PC's list is kept, and that can be after the phone was put away. A service that is there takes it over; from the background Android may let none begin. */
    fun paired() { if (supervisor != null) _behind.value = true }

    /** The service stopped: drop the supervisor so the next start builds a fresh one (and rereads the settings). */
    @Synchronized
    fun releaseSupervisor() {
        supervisor?.stop()
        supervisor = null
        builtFrom = null
        _behind.value = false
    }
}
