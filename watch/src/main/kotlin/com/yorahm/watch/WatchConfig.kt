package com.yorahm.watch

import com.yorahm.ssh.SshHost

/** App in front: every machine, everything hc sends. In the background: one machine, filtered (D47·D53). */
enum class Mode { FOREGROUND, BACKGROUND }

data class WatchConfig(
    val hosts: List<SshHost>,
    /** D47: the always-on machine; its hc relays the other machines' sessions. The first machine until one is picked (D171). */
    val backgroundHost: String = hosts.firstOrNull()?.name.orEmpty(),
    /** D86: how often a machine is asked whether it is still there. */
    val keepAliveSec: Int = 60,
    /** D15·D56: the working-sessions notification is on by default, so the background stream carries working too. */
    val workingInBackground: Boolean = true,
) {
    fun hostsFor(mode: Mode): List<SshHost> =
        if (mode == Mode.FOREGROUND) hosts else hosts.filter { it.name == backgroundHost }
}

/**
 * How long to wait before dialling again when nobody answered (D85): doubling from [firstMs] up to [maxMs]. A stream that stayed up for
 * [stableMs] counts as healthy, so the next drop starts again from [firstMs]. Up to [slowMs] only while nobody is looking, and either it
 * may well be that there is no such machine where the phone is, or the machine answers and a session system on it, other than hc, does not.
 * These waits stand still while the phone sleeps, so they last longer by the clock — one and a half to four times, on the nights it was
 * measured (2026-11-29, 12-01) — and cost nothing then.
 */
data class Backoff(val firstMs: Long = 2_000, val maxMs: Long = 60_000, val stableMs: Long = 60_000, val slowMs: Long = 5 * 60_000) {
    /** The wait after one of [previousMs]; null = the first. Never longer than [mostMs]. */
    fun next(previousMs: Long?, mostMs: Long = maxMs): Long = if (previousMs == null) firstMs else minOf(previousMs * 2, mostMs)
}
