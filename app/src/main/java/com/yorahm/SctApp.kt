package com.yorahm

import android.app.Application
import android.app.NotificationManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yorahm.core.hc.WeekUsage
import com.yorahm.ssh.SshjConnector
import com.yorahm.watch.FeedDisk
import com.yorahm.watch.FeedStore
import com.yorahm.watch.Supervisor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Holds the one [Supervisor] for the process: the service keeps it alive, the screen reads it. */
class SctApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var store: AppStore
        private set
    var supervisor: Supervisor? = null
        private set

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
            if (opened.isNotEmpty()) getSystemService(NotificationManager::class.java).let { nm -> opened.forEach { nm.cancel(WatchService.alertId(it)) } }
        }

    /** D148: the conversations' readers and their copies on disk (app cache, transcripts/). */
    val feeds: FeedStore by lazy { FeedStore(scope, feedDisk) }
    private val feedDisk by lazy { FeedDisk(java.io.File(cacheDir, "transcripts")) }

    /**
     * D242: the usage last read — Claude's week, Codex's and Antigravity's limits — kept by the process, not the screen:
     * the screen is built again after the settings, a DeX switch or a return from the background, and showed nothing
     * until every machine had answered again (Antigravity's answer takes seconds).
     */
    internal val codexQuota by lazy { CodexQuotaFeed() }
    internal val agyQuota by lazy { AgyQuotaFeed() }
    var weekUsage by mutableStateOf<WeekUsage?>(null)
    /** When [weekUsage] was read, and from which machines: a newly linked machine is asked at once. */
    var weekUsageRead: Pair<Long, List<String>> = 0L to emptyList()

    /** Unsent input, per session, across tabs, the background and restarts. */
    val drafts: Drafts by lazy { Drafts(this) }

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
        val setup = store.setup() ?: return null
        return Supervisor(SshjConnector(), setup.credentials, setup.config, scope).also { supervisor = it }
    }

    /** The service stopped: drop the supervisor so the next start builds a fresh one (and rereads the settings). */
    @Synchronized
    fun releaseSupervisor() {
        supervisor?.stop()
        supervisor = null
    }
}
