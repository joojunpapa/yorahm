package com.yorahm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.os.IBinder
import com.yorahm.watch.AlertText
import com.yorahm.watch.Mode
import com.yorahm.watch.NotificationPlan
import com.yorahm.watch.Ongoing
import com.yorahm.watch.Outbox
import com.yorahm.watch.Supervisor
import com.yorahm.watch.WatchInputs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.yorahm.watch.NotificationWords

/**
 * Keeps the SSH connections while the app is away (D48 method 1, specialUse — D52) and draws the two kinds of
 * notification from [NotificationPlan]: the ongoing one (D15) and an alert per blocked/done (D16).
 * No push service, no relay of ours: everything comes over the SSH links to the person's own machines (D37).
 */
class WatchService : Service() {
    private val app get() = application as SctApp
    private val jobs = mutableListOf<Job>()

    /** The one whose flows [jobs] follow. After new settings the app has another. */
    private var watched: Supervisor? = null
    private var awake: BroadcastReceiver? = null
    @Volatile private var last: Ongoing? = null
    @Volatile private var mode = Mode.BACKGROUND
    @Volatile private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No intent = the system restarted us after killing the process (START_STICKY): nobody is looking at the
        // screen, so watch the background way (one machine, filtered), not all three.
        lastStart = startId
        mode = Mode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: Mode.BACKGROUND.name)
        val sup = app.supervisorOrNull()
        createChannels()
        // Every startForegroundService needs a startForeground; repeat the last drawn content, not a placeholder —
        // the content flow only redraws on change, so a placeholder would stick (emulator, 2026-12-01).
        startForeground(ONGOING_ID, ongoing(last ?: Ongoing(getString(R.string.ongoing_connecting), emptyList(), null, null)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (sup == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        keep(sup)
        NightMeasure.arm(app) // D86
        leaveIfDone() // what was on its way can have ended before this start came
        return START_STICKY
    }

    private fun keep(sup: Supervisor) {
        if (sup === watched) {
            sup.request(mode)
        } else {
            // Settings applied (G): the old supervisor has been dropped already; let go of its flows and start the new one.
            unwatch()
            watched = sup
            app.networks.start(sup::networkChanged)
            sup.start(mode)
            watch(sup)
        }
    }

    // Read at each use, not kept: the person may change the app's language while the service runs (D161).
    private fun words() = NotificationWords(
        linkDown = getString(R.string.notify_link_down), keepingWhy = getString(R.string.notify_keeping_why),
        working = getString(R.string.notify_working), waiting = getString(R.string.notify_waiting),
        keeping = getString(R.string.notify_keeping), linked = getString(R.string.notify_linked),
        waitingTitle = getString(R.string.notify_waiting_title), needsLook = getString(R.string.notify_needs_look),
        done = getString(R.string.notify_done), backgroundLeft = getString(R.string.notify_background_left),
        permission = getString(R.string.notify_permission), question = getString(R.string.notify_question),
        offline = getString(R.string.notify_offline), needsVpn = getString(R.string.notify_needs_vpn), away = getString(R.string.notify_away),
        otherKey = getString(R.string.notify_other_key), refused = getString(R.string.notify_refused), unchecked = getString(R.string.notify_unchecked),
        noSystem = getString(R.string.notify_no_system), systemSilent = getString(R.string.notify_system_silent),
    )

    private fun watch(sup: Supervisor) {
        val nm = getSystemService(NotificationManager::class.java)
        val config = checkNotNull(app.builtFrom).config // the supervisor's own, whatever has been saved since
        jobs += app.scope.launch {
            sup.state.map { NotificationPlan.ongoing(it, config, app.store.toggles(), words()) }.distinctUntilChanged()
                .collect { last = it; nm.notify(ONGOING_ID, ongoing(it)) }
        }
        jobs += app.scope.launch {
            // D95: the background link keeps dropping and the app is not exempt from battery optimisation → point to
            // the setting (never ask for the exemption itself — Play policy). At most once a day.
            sup.state.map { it.repeatedDrops }.distinctUntilChanged().collect { repeated ->
                if (repeated && !batteryExempt() && app.store.batteryHintDue(System.currentTimeMillis())) {
                    nm.notify(BATTERY_ID, ours(CH_HINTS)
                        .setContentTitle(getString(R.string.battery_title))
                        .setContentText(getString(R.string.battery_text))
                        .setStyle(Notification.BigTextStyle().bigText(getString(R.string.battery_long)))
                        .setContentIntent(PendingIntent.getActivity(this@WatchService, 1,
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)), PendingIntent.FLAG_IMMUTABLE))
                        .setAutoCancel(true)
                        .build())
                }
            }
        }
        val control = sup.control()
        jobs += app.scope.launch {
            // An alert whose session went back to work (or ended) no longer holds: it goes (2026-12-02).
            var before = sup.state.value.sessions
            sup.state.collect { now ->
                NotificationPlan.stale(before, now.sessions).forEach { nm.cancel(it, ALERT_ID) }
                before = now.sessions
            }
        }
        jobs += app.scope.launch {
            sup.alerts.collect { alert ->
                if (!NotificationPlan.shouldAlert(alert, app.viewing)) return@collect // D99
                val now = sup.state.value
                val text = NotificationPlan.alert(alert, now.sessions[alert.address], words(), now.workTimes[alert.address])
                nm.notify(alert.address, ALERT_ID, alertNotification(text, alert.address, quiet = false))
                if (!alert.state.answered) return@collect
                // D124: the answer's opening line follows quietly; late, failed or dismissed meanwhile = left as it is.
                launch {
                    val answer = withTimeoutOrNull(PREVIEW_MS) { control.lastAnswer(alert.address, config.backgroundHost) }
                    if (answer != null && nm.activeNotifications.any { it.tag == alert.address && it.id == ALERT_ID }) {
                        nm.notify(alert.address, ALERT_ID, alertNotification(NotificationPlan.withAnswer(text, answer), alert.address, quiet = true))
                    }
                }
            }
        }
        jobs += app.scope.launch {
            // The conversation says itself how it ended, if somebody looks at it. Told before the service may go.
            var told = emptySet<String>()
            combine(app.outbox.messages, sup.busy, app.behind, app.ownSetup.machines) { all, _, _, _ -> all.filterValues { !it.seen && it.end is Outbox.End.Failed } }.collect { unsent ->
                (unsent - told - app.viewing).forEach { (address, message) -> nm.notify(address, UNSENT_ID, unsentNotification(address, message)) }
                told = unsent.keys
                leaveIfDone()
            }
        }
        // In Doze the phone sleeps for long stretches, and the waits and life signs stand still with it (D86).
        val power = getSystemService(PowerManager::class.java)
        awake = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { if (!power.isDeviceIdleMode) sup.wake() }
        }.also { registerReceiver(it, IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED), RECEIVER_NOT_EXPORTED) }
    }

    /**
     * On a locked phone only the title shows when the person chose to hide sensitive content (D124 — an answer or a
     * question can hold paths and settings). [quiet] = an update that must not ring again.
     */
    private fun alertNotification(text: AlertText, address: String, quiet: Boolean): Notification {
        val public = ours(CH_ALERTS).setContentTitle(text.title).build()
        return ours(CH_ALERTS)
            .setContentTitle(text.title)
            .setContentText(text.text)
            .setStyle(Notification.BigTextStyle().bigText(text.text))
            .also { b -> text.sub?.let(b::setSubText) }
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setOnlyAlertOnce(quiet)
            .setContentIntent(openApp(address))
            .setAutoCancel(true)
            .build()
    }

    /**
     * D268: where nothing is watched in the background the service stays only until what was on its way has ended. And settings that were changed meanwhile
     * count from then on.
     */
    private fun leaveIfDone() {
        if (app.isGoing) return
        if (mode == Mode.BACKGROUND && !app.store.toggles().backgroundWatch) stopSelfResult(lastStart) // not where the app has come back meanwhile
        else if (app.behind.value) mainExecutor.execute {
            // Not by a start of its own: from the background Android may refuse one.
            if (watched != null && app.follow() == WatchInputs.Next.RECONNECT) app.supervisorOrNull()?.let(::keep)
        }
    }

    /** Where the session was being told as the connection went, nobody knows whether it was: the person looks, and is not asked to send twice. */
    private fun unsentNotification(address: String, message: Outbox.Message): Notification = ours(CH_ALERTS)
        .setContentTitle(getString(if (message.unknown) R.string.notify_unknown else R.string.notify_unsent, message.name ?: address))
        .setContentText(getString(if (message.unknown) R.string.notify_unknown_text else R.string.notify_unsent_text))
        .setContentIntent(openApp(address))
        .setAutoCancel(true)
        .build()

    private fun ongoing(o: Ongoing): Notification {
        val lines = listOfNotNull(o.warning) + o.lines
        val b = ours(CH_ONGOING)
            .setContentTitle(o.title)
            .setContentText(lines.firstOrNull() ?: "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
        if (lines.size > 1) b.setStyle(Notification.InboxStyle().also { s -> lines.forEach { s.addLine(it) } })
        o.chronoStartMs?.let { b.setWhen(it).setUsesChronometer(true).setShowWhen(true) }
        return b.build()
    }

    /**
     * Every notification of ours carries the same mark. Two of an app's notifications get grouped by the system, and
     * when their icons differ the group's summary shows the launcher icon in the status bar instead (measured
     * 2026-12-06, Android 17: the battery hint's system icon beside the ongoing one). The extra keeps the mark on the
     * notification itself too: Android 17 draws the launcher icon there unless asked not to (earlier versions ignore it).
     */
    private fun ours(channel: String): Notification.Builder = Notification.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_stat_sct)
        .addExtras(Bundle().apply { putBoolean(Notification.EXTRA_PREFER_SMALL_ICON, true) })

    /**
     * [session] = an alert: the tap opens that session's conversation. The session is also what tells one intent from another —
     * pending intents that differ only in extras are the same one, so the last alert's session would win for all.
     */
    private fun openApp(session: String? = null) = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).also { i ->
            session?.let { i.setIdentifier(it).putExtra(MainActivity.EXTRA_OPEN, it).putExtra(MainActivity.EXTRA_TOKEN, app.store.openToken) }
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ONGOING, getString(R.string.channel_ongoing), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERTS, getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_HINTS, getString(R.string.channel_hints), NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun batteryExempt() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun unwatch() {
        watched = null
        jobs.forEach { it.cancel() }
        jobs.clear()
        app.networks.stop()
        awake?.let(::unregisterReceiver)
        awake = null
    }

    override fun onDestroy() {
        unwatch()
        app.releaseSupervisor()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val ONGOING_ID = 1
        private const val CH_ONGOING = "ongoing"
        private const val CH_ALERTS = "alerts"
        private const val CH_HINTS = "hints"
        private const val BATTERY_ID = 2
        private const val PREVIEW_MS = 8_000L

        /**
         * The one alert a session has, posted under its address: a newer alert replaces it, and opening the session takes it away. The
         * address itself, not a number made of it: two can make the same one, and a machine could pick its own to match (D187).
         */
        const val ALERT_ID = 3

        /** D268: a message with files that did not arrive while nobody looked. */
        const val UNSENT_ID = 4

        /** With the supervisor that the app has: when the settings have changed that is another one, and the old one's flows are let go. */
        fun run(context: Context, mode: Mode) {
            context.startForegroundService(Intent(context, WatchService::class.java).putExtra(EXTRA_MODE, mode.name))
        }

        fun stop(context: Context) = context.stopService(Intent(context, WatchService::class.java))
    }
}
