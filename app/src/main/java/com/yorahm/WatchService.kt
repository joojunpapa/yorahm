package com.yorahm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.os.IBinder
import com.yorahm.watch.AlertText
import com.yorahm.watch.Mode
import com.yorahm.watch.SessionControl
import com.yorahm.watch.NotificationPlan
import com.yorahm.watch.Ongoing
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.yorahm.watch.NotificationWords

/**
 * Keeps the SSH connections while the app is away (D48 method 1, specialUse — D52) and draws the two kinds of
 * notification from [NotificationPlan]: the ongoing one (D15) and an alert per blocked/done (D16).
 * No push service, no relay: everything comes over the tailnet SSH links (D37).
 */
class WatchService : Service() {
    private val app get() = application as SctApp
    private val jobs = mutableListOf<Job>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var last: Ongoing? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No intent = the system restarted us after killing the process (START_STICKY): nobody is looking at the
        // screen, so watch the background way (one machine, filtered), not all three.
        val mode = Mode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: Mode.BACKGROUND.name)
        // Settings applied (G): the screen already dropped the old supervisor; let go of its flows and start the new one.
        if (intent?.action == ACTION_RENEW) unwatch()
        val sup = app.supervisorOrNull()
        createChannels()
        // Every startForegroundService needs a startForeground; repeat the last drawn content, not a placeholder —
        // the content flow only redraws on change, so a placeholder would stick (emulator, 2026-12-01).
        startForeground(ONGOING_ID, ongoing(last ?: Ongoing(getString(R.string.ongoing_connecting), emptyList(), null, null)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (sup == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (jobs.isEmpty()) {
            sup.start(mode)
            watch(sup)
        } else {
            sup.request(mode)
        }
        NightMeasure.arm(app) // D86
        return START_STICKY
    }

    // Read at each use, not kept: the person may change the app's language while the service runs (D161).
    private fun words() = NotificationWords(
        linkDown = getString(R.string.notify_link_down), keepingWhy = getString(R.string.notify_keeping_why),
        working = getString(R.string.notify_working), waiting = getString(R.string.notify_waiting),
        keeping = getString(R.string.notify_keeping), linked = getString(R.string.notify_linked),
        waitingTitle = getString(R.string.notify_waiting_title), needsLook = getString(R.string.notify_needs_look),
        done = getString(R.string.notify_done), backgroundLeft = getString(R.string.notify_background_left),
        permission = getString(R.string.notify_permission), question = getString(R.string.notify_question),
    )

    private fun watch(sup: com.yorahm.watch.Supervisor) {
        val nm = getSystemService(NotificationManager::class.java)
        val config = app.store.setup()!!.config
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
        val control = SessionControl(sup::connection)
        jobs += app.scope.launch {
            // An alert whose session went back to work (or ended) no longer holds: it goes (2026-12-02).
            var before = sup.state.value.sessions
            sup.state.collect { now ->
                NotificationPlan.stale(before, now.sessions).forEach { nm.cancel(alertId(it)) }
                before = now.sessions
            }
        }
        jobs += app.scope.launch {
            sup.alerts.collect { alert ->
                if (!NotificationPlan.shouldAlert(alert, app.viewing)) return@collect // D99
                val now = sup.state.value
                val text = NotificationPlan.alert(alert, now.sessions[alert.address], words(), now.workTimes[alert.address])
                val id = alertId(alert.address)
                nm.notify(id, alertNotification(text, alert.address, quiet = false))
                if (!alert.state.answered) return@collect
                // D124: the answer's opening line follows quietly; late, failed or dismissed meanwhile = left as it is.
                launch {
                    val answer = withTimeoutOrNull(PREVIEW_MS) { control.lastAnswer(alert.address, config.backgroundHost) }
                    if (answer != null && nm.activeNotifications.any { it.id == id }) {
                        nm.notify(id, alertNotification(NotificationPlan.withAnswer(text, answer), alert.address, quiet = true))
                    }
                }
            }
        }
        val cm = getSystemService(ConnectivityManager::class.java)
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = sup.networkChanged()
        }.also { cm.registerDefaultNetworkCallback(it) }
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
     * [session] = an alert: the tap opens that session's conversation. One request code per session —
     * pending intents that differ only in extras are the same one, so the last alert's session would win for all.
     */
    private fun openApp(session: String? = null) = PendingIntent.getActivity(
        this, session?.hashCode() ?: 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).also { i -> session?.let { i.putExtra(MainActivity.EXTRA_OPEN, it) } },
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
        jobs.forEach { it.cancel() }
        jobs.clear()
        networkCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        networkCallback = null
    }

    override fun onDestroy() {
        unwatch()
        app.releaseSupervisor()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val ACTION_RENEW = "com.yorahm.RENEW"
        private const val ONGOING_ID = 1
        private const val CH_ONGOING = "ongoing"
        private const val CH_ALERTS = "alerts"
        private const val CH_HINTS = "hints"
        private const val BATTERY_ID = 2
        private const val PREVIEW_MS = 8_000L

        /** The one alert a session has: a newer alert replaces it, and opening the session takes it away. */
        fun alertId(address: String) = address.hashCode()

        fun run(context: Context, mode: Mode) {
            context.startForegroundService(Intent(context, WatchService::class.java).putExtra(EXTRA_MODE, mode.name))
        }

        fun stop(context: Context) = context.stopService(Intent(context, WatchService::class.java))

        /** After the settings changed: watch again with a supervisor built from them, the app in front. */
        fun renew(context: Context) {
            context.startForegroundService(Intent(context, WatchService::class.java).setAction(ACTION_RENEW).putExtra(EXTRA_MODE, Mode.FOREGROUND.name))
        }
    }
}
