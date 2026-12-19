package com.yorahm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.yorahm.watch.KeepAliveNight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * D86 on the phone: one night of [KeepAliveNight], run by the app itself. Each alarm tick switches the
 * background link's keepalive to the block's value and writes a mark in the format of the battery nights
 * (a script outside this repo); screen and charger changes are logged so touched blocks can be left out.
 * At the end the log goes over SFTP to the watching machine (`~/yorahm-files/_measure/`), so no cable is needed.
 *
 * One complete night, then it stays done. Nothing here asks for a permission: plain allow-while-idle alarms.
 */
object NightMeasure {
    private const val PREFS = "d86"
    private const val REMOTE_DIR = "yorahm-files/_measure"

    /**
     * Called whenever the watch service starts: plans tonight, recovers a run after the process died, retries upload.
     * Debug builds only: D86 is settled (60 s), and a release must not change a keepalive and upload a log on its
     * first night (security review 2026-12-05).
     */
    fun arm(app: SctApp) {
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val p = prefs(app)
        val now = System.currentTimeMillis()
        when (p.getString("phase", null)) {
            null -> plan(app, now)
            "armed", "waiting", "running" -> schedule(app, minOf(p.getLong("startMs", now), now + 60_000))
            "done" -> if (!p.getBoolean("uploaded", false)) app.scope.launch { upload(app) }
        }
    }

    /** Debug builds only (adb `--es d86trial 1`): the whole cycle in six minutes, plugged or not, to check it works. */
    fun trial(app: SctApp) {
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val now = System.currentTimeMillis()
        prefs(app).edit().clear()
            .putString("phase", "running").putLong("startMs", now).putLong("runStartMs", now)
            .putLong("stopMs", now + 6 * 60_000).putLong("warmupMs", 60_000).putInt("lastBlock", -1)
            .putString("log", "d86-trial-${now / 1000}.log").apply()
        schedule(app, now)
    }

    internal suspend fun tick(app: SctApp) {
        val p = prefs(app)
        val now = System.currentTimeMillis()
        val stopMs = p.getLong("stopMs", 0)
        when (p.getString("phase", null)) {
            "armed", "waiting" -> {
                if (now < p.getLong("startMs", 0)) return schedule(app, minOf(p.getLong("startMs", 0), now + KeepAliveNight.TICK_MS))
                if (KeepAliveNight.tooLate(now, stopMs)) {
                    write(app, "night skipped ${Metrics.snapshot(app, null)}")
                    return plan(app, now)
                }
                val (plugged, level) = Metrics.battery(app)
                if (!KeepAliveNight.canStart(plugged, level)) {
                    if (p.getString("phase", null) == "armed") write(app, "night waiting ${Metrics.snapshot(app, null)}")
                    p.edit().putString("phase", "waiting").apply()
                    return schedule(app, now + KeepAliveNight.TICK_MS)
                }
                p.edit().putString("phase", "running").putLong("runStartMs", now).putInt("lastBlock", -1).apply()
                run(app, now)
            }
            "running" -> run(app, now)
        }
    }

    private suspend fun run(app: SctApp, now: Long) {
        val p = prefs(app)
        Events.ensure(app)
        val blocks = KeepAliveNight.blocks(p.getLong("runStartMs", now), p.getLong("stopMs", now), p.getLong("warmupMs", KeepAliveNight.WARMUP_MS))
        if (p.getInt("lastBlock", -1) == -1) {
            write(app, "night plan " + blocks.joinToString(" | ") { "${it.index}:${it.condition} ${Instant.ofEpochMilli(it.startMs)}" } +
                " end ${Instant.ofEpochMilli(blocks.last().endMs)}")
        }
        // Not made here: without the watch service (background watching off) nothing is connected — logged as OFF.
        val sup = app.supervisor
        val block = KeepAliveNight.blockAt(blocks, now)
        if (block == null) {
            sup?.setKeepAlive(app.store.setup()?.config?.keepAliveSec ?: 60)
            write(app, "night mark end ${Metrics.snapshot(app, sup?.keepAliveSec)}")
            Events.release(app)
            p.edit().putString("phase", "done").apply()
            upload(app)
            return
        }
        val want = block.condition.keepAliveSec
        if (block.index != p.getInt("lastBlock", -1)) {
            sup?.setKeepAlive(want)
            val cond = if (sup == null) "OFF" else block.condition.name
            write(app, "night mark block=${block.index} cond=$cond ${Metrics.snapshot(app, sup?.keepAliveSec)}")
            p.edit().putInt("lastBlock", block.index).apply()
        } else if (sup != null && sup.keepAliveSec != want) {
            // The process was restarted mid-block: the new supervisor came up with the default.
            sup.setKeepAlive(want)
            write(app, "night event REAPPLY ka=$want")
        }
        schedule(app, KeepAliveNight.nextTick(blocks, now))
    }

    private fun plan(app: SctApp, now: Long) {
        val zone = ZoneId.systemDefault()
        val start = KeepAliveNight.nextStart(now, zone)
        val day = LocalDate.ofInstant(Instant.ofEpochMilli(start), zone).format(DateTimeFormatter.BASIC_ISO_DATE)
        prefs(app).edit().putString("phase", "armed").putLong("startMs", start)
            .putLong("stopMs", KeepAliveNight.stopAfter(start, zone)).putString("log", "d86-$day.log").apply()
        // Inexact alarms may fire up to 3/4 of their lead late, so the wait to midnight is walked in short steps.
        schedule(app, minOf(start, now + KeepAliveNight.TICK_MS))
    }

    private val uploading = AtomicBoolean(false)

    private suspend fun upload(app: SctApp) {
        if (!uploading.compareAndSet(false, true)) return
        try {
            val p = prefs(app)
            val name = p.getString("log", null) ?: return
            val file = logFile(app, name).takeIf { it.exists() } ?: return
            val host = app.store.setup()?.config?.backgroundHost ?: return
            val sup = app.supervisor ?: return
            val c = withTimeoutOrNull(30_000) {
                var c = sup.connection(host)
                while (c == null) { delay(1_000); c = sup.connection(host) }
                c
            } ?: return
            val ok = runCatching { file.inputStream().use { c.upload("$REMOTE_DIR/$name", it) } }.isSuccess
            if (ok) p.edit().putBoolean("uploaded", true).apply()
        } finally {
            uploading.set(false)
        }
    }

    private fun schedule(app: SctApp, atMs: Long) {
        val pending = PendingIntent.getBroadcast(
            app, 0, Intent(app, NightReceiver::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        app.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending)
    }

    @Synchronized
    private fun write(app: SctApp, text: String) {
        val name = prefs(app).getString("log", null) ?: return
        logFile(app, name).apply { parentFile?.mkdirs() }.appendText("${Instant.now()} $text\n")
    }

    private fun logFile(app: SctApp, name: String) = File(app.filesDir, "measure/$name")

    private fun prefs(app: SctApp) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    const val ACTION_TICK = "com.yorahm.D86_TICK"

    /** Screen and charger changes during the run: a block with any of them is left out of the averages. */
    private object Events {
        private var receiver: BroadcastReceiver? = null

        @Synchronized
        fun ensure(app: SctApp) {
            if (receiver != null) return
            receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    // The night report (outside this repo) matches SCREEN_ON / POWER_CONNECTED — Android names the charger ones ACTION_…
                    val name = intent.action?.substringAfterLast('.')?.removePrefix("ACTION_")
                    write(app, "night event $name ${Metrics.snapshot(app, app.supervisor?.keepAliveSec)}")
                }
            }.also {
                app.registerReceiver(it, IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                    addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                }, Context.RECEIVER_NOT_EXPORTED)
            }
        }

        @Synchronized
        fun release(app: SctApp) {
            receiver?.let { runCatching { app.unregisterReceiver(it) } }
            receiver = null
        }
    }

    /**
     * Counters at every mark (as the battery nights). Battery % is too coarse (1 % ≈ 49 mAh on a 4900 mAh phone), so the
     * charge counter (µAh) carries the whole-phone drain; CPU time and bytes are this app alone.
     */
    private object Metrics {
        fun battery(context: Context): Pair<Boolean, Int> {
            val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            return ((b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0) to (b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
        }

        fun snapshot(context: Context, keepAliveSec: Int?): String {
            val bm = context.getSystemService(BatteryManager::class.java)
            val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val pm = context.getSystemService(PowerManager::class.java)
            val uid = Process.myUid()
            return listOf(
                "chargeUah=${bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)}",
                "level=${b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)}",
                "plugged=${b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)}",
                "tempDeci=${b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)}",
                "cpuMs=${Process.getElapsedCpuTime()}",
                "rxB=${TrafficStats.getUidRxBytes(uid)}",
                "txB=${TrafficStats.getUidTxBytes(uid)}",
                "elapsedMs=${SystemClock.elapsedRealtime()}",
                "interactive=${pm.isInteractive}",
                "idle=${pm.isDeviceIdleMode}",
                "ka=${keepAliveSec ?: "none"}",
            ).joinToString(" ")
        }
    }
}

/** The alarm tick (non-exported). Holds the wakeup until the tick, upload included, is done — at most 45 s. */
class NightReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NightMeasure.ACTION_TICK) return
        val app = context.applicationContext as SctApp
        val pending = goAsync()
        app.scope.launch {
            try {
                withTimeoutOrNull(45_000) { NightMeasure.tick(app) }
            } finally {
                pending.finish()
            }
        }
    }
}
