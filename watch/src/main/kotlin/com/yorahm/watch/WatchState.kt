package com.yorahm.watch

import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime

enum class Link { CONNECTING, UP, DOWN, CLOSED }

/** Everything the screen and the notifications draw from. Immutable; the supervisor publishes a new one per change. */
data class WatchState(
    val mode: Mode = Mode.FOREGROUND,
    val links: Map<String, Link> = emptyMap(),
    /** Merged over the machines that are up right now (owner first, relay otherwise — core mergeSessions). */
    val sessions: Map<String, Session> = emptyMap(),
    val workTimes: Map<String, WorkTime> = emptyMap(),
    /** Lines the parser could not use, per machine — shown nowhere yet, kept for diagnosis. */
    val skippedLines: Map<String, Int> = emptyMap(),
    /**
     * D95: in the background the watching machine's link dropped [DropWatch.LIMIT] times within [DropWatch.WINDOW_MS]
     * — the phone may be cutting the app off (battery optimisation); the app then points to the battery setting.
     */
    val repeatedDrops: Boolean = false,
) {
    /** D47: in the background everything rides on one machine; when it is not up, no alert can arrive. */
    fun backgroundBlind(config: WatchConfig): Boolean =
        mode == Mode.BACKGROUND && links[config.backgroundHost] != Link.UP
}

/** D95: counts background drops of the watching machine in a sliding window. */
class DropWatch(private val windowMs: Long = WINDOW_MS, private val limit: Int = LIMIT) {
    private val drops = ArrayDeque<Long>()

    /** Records a drop at [nowMs]; true when the window now holds [limit] or more. */
    fun drop(nowMs: Long): Boolean {
        drops.addLast(nowMs)
        while (drops.isNotEmpty() && nowMs - drops.first() > windowMs) drops.removeFirst()
        return drops.size >= limit
    }

    fun reset() = drops.clear()

    companion object {
        const val WINDOW_MS = 30 * 60_000L
        const val LIMIT = 3
    }
}
