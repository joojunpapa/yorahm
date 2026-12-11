package com.yorahm.watch

import com.yorahm.ssh.SshHost

/** App in front: every machine, everything hc sends. In the background: one machine, filtered (D47·D53). */
enum class Mode { FOREGROUND, BACKGROUND }

data class WatchConfig(
    val hosts: List<SshHost>,
    /** D47: the always-on machine; its hc relays the other machines' sessions. The first machine until one is picked (D171). */
    val backgroundHost: String = hosts.firstOrNull()?.name.orEmpty(),
    /** D86: 60 s for the first test build, then measured against 300 s. */
    val keepAliveSec: Int = 60,
    /** D15·D56: the working-sessions notification is on by default, so the background stream carries working too. */
    val workingInBackground: Boolean = true,
) {
    fun hostsFor(mode: Mode): List<SshHost> =
        if (mode == Mode.FOREGROUND) hosts else hosts.filter { it.name == backgroundHost }
}

/**
 * Wait before reconnecting after a real drop (D85): doubling from [firstMs] up to [maxMs]. A stream that stayed up for
 * [stableMs] counts as healthy, so the next drop starts again from [firstMs].
 */
data class Backoff(val firstMs: Long = 2_000, val maxMs: Long = 60_000, val stableMs: Long = 60_000) {
    fun next(previousMs: Long?): Long = if (previousMs == null) firstMs else minOf(previousMs * 2, maxMs)
}
