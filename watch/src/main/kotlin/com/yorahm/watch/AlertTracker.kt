package com.yorahm.watch

import com.yorahm.core.state.Alert
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import com.yorahm.core.state.alertsBetween
import com.yorahm.core.state.observe

/**
 * Turns merged views into alerts (D16 rules = core alertsBetween, D80) and keeps work times (D21).
 *
 * The baseline keeps every session it has seen, also while its machine is down or out of the merge (background mode):
 * when the session comes back after a drop, it is compared with what it was before (D85), not treated as first sight.
 */
class AlertTracker {
    private var baseline: Map<String, Session> = emptyMap()
    private var times: Map<String, WorkTime> = emptyMap()

    /** [acrossDrop] = this view comes from a fresh snapshot (connect, reconnect, mode switch), not a live event. */
    fun update(merged: Map<String, Session>, nowMs: Long, acrossDrop: Boolean): List<Alert> {
        val alerts = alertsBetween(baseline, merged, acrossDrop)
        times = times + merged.mapValues { (address, s) ->
            val firstSight = address !in times
            (times[address] ?: WorkTime()).observe(s.state, nowMs, firstSight)
        }
        baseline = baseline + merged
        return alerts
    }

    fun workTimes(): Map<String, WorkTime> = times
}
