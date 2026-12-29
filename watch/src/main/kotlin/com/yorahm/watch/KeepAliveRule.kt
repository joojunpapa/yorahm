package com.yorahm.watch

import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session

/**
 * How often a machine is asked whether it is still there (D86·D280).
 *
 * While nobody is looking, traffic wakes the radio, so a machine whose sessions are all at rest is asked every five minutes instead of every minute.
 * Anything that may ring soon, or whose state is not known yet, stays at a minute. A night measurement (D86) overrides this until it ends.
 */
object KeepAliveRule {
    const val ACTIVE_SEC = 60
    const val CALM_SEC = 300

    /**
     * Seconds between keepalives for one link, or 0 while the phone has no usable network.
     *
     * [ready] = the link is up and every session system counted on it has reported its sessions (or the machine has none).
     * [hearsWork] = a session that begins to work is told of while the app is closed: without that nobody knows whether all are at rest (D55).
     * [sessions] = the sessions visible through that link (own and relayed).
     * [forcedSec] = fixed interval set by a night measurement (D86); wins over the automatic rule while set.
     */
    fun intervalSec(
        usable: Boolean,
        mode: Mode,
        ready: Boolean,
        hearsWork: Boolean,
        sessions: Collection<Session>,
        activeSec: Int = ACTIVE_SEC,
        calmSec: Int = CALM_SEC,
        forcedSec: Int? = null,
    ): Int {
        if (!usable) return 0
        if (forcedSec != null) return forcedSec
        if (mode == Mode.FOREGROUND || !ready || !hearsWork) return activeSec
        return if (sessions.any(::needsFastCheck)) activeSec else calmSec
    }

    /** Alive and working, waiting for an answer, or in an unknown state (including [Session.untold]). */
    fun needsFastCheck(session: Session): Boolean =
        session.alive && (session.untold || session.asks != null || session.state in FAST_STATES)

    private val FAST_STATES = setOf(
        DisplayState.WORKING,
        DisplayState.BACKGROUND,
        DisplayState.BLOCKED,
        DisplayState.UNKNOWN,
    )
}
