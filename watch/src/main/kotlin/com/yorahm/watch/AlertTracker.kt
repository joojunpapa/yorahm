package com.yorahm.watch

import com.yorahm.core.state.Alert
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import com.yorahm.core.state.alertsBetween
import com.yorahm.core.state.knownAfter
import com.yorahm.core.state.observe
import com.yorahm.core.state.ownerOf

/**
 * Turns merged views into alerts (D16 rules = core alertsBetween, D80) and keeps work times (D21).
 *
 * The baseline keeps what is known of every session it has seen, also while its machine is down or out of the merge
 * (background mode): when the session comes back after a drop, it is compared with what it was before (D85), not treated
 * as first sight. Not for ever: this lives as long as the app does, and each session that ever was would stay in it
 * (D187, [GONE]).
 */
class AlertTracker {
    // Those that were seen last stand at the end of both.
    private var baseline: Map<String, Session> = emptyMap()
    private var times: Map<String, WorkTime> = emptyMap()

    /**
     * What each stream has listed before, by its machine and its system. By stream, because one machine's list may lack what the others' relays
     * showed: at the app's start desk's own list comes after server's copy of it, and nothing in it is news. Nor is anything in the first list
     * of another system there.
     */
    private val listed = mutableMapOf<Pair<String, String?>, Listed>()

    /** The [machines] whose sessions it had, and those of which something was [letGo] since. */
    private class Listed(val machines: Set<String>, val letGo: Set<String> = emptySet())

    /** Those that came after their machine had been listed. The first that is known of what such a one does is news, though nobody could tell at first. */
    private var begun: Set<String> = emptySet()

    /**
     * [acrossDrop] = this view comes from a fresh list (connect, reconnect, mode switch), not a live event. [from], [system] = whose line has
     * made it: the machine, and its session system if that tells whole records; null = hc. Only the sessions of this system are looked at, so
     * that nothing which one says makes a session of another ring. (hc's can look different with no line of its own: when a machine is down, a
     * relay's copy takes their place.)
     */
    fun update(merged: Map<String, Session>, nowMs: Long, acrossDrop: Boolean, from: String? = null, system: String? = null): List<Alert> {
        val told = merged.filterValues { it.system?.name == system }
        val stream = from?.let { it to system }
        // Where something was let go all the old answers in the next list would pass for new. What comes in between stands in no list, so it is new.
        val known = stream?.let { listed[it] }?.run { if (acrossDrop) machines - letGo else machines }.orEmpty()
        begun = begun + told.keys.filter { it !in times && ownerOf(it) in known }
        val alerts = alertsBetween(baseline, told, acrossDrop, known)
            .filter { it.address in baseline || it.address in begun } // the others were in the first list, only nobody knew their state
        if (acrossDrop && stream != null) listed[stream] = Listed(told.keys.mapTo(mutableSetOf(from), ::ownerOf))
        times = times - told.keys + told.mapValues { (address, s) ->
            val firstSight = address !in baseline
            (times[address] ?: WorkTime()).observe(s.state, nowMs, firstSight)
        }
        baseline = baseline - told.keys + told.mapNotNull { (address, s) -> knownAfter(baseline[address], s)?.let { address to it } }
        val forgotten = times.keys.filter { it !in merged }.dropLast(GONE).toSet()
        if (forgotten.isNotEmpty()) {
            times = times - forgotten
            baseline = baseline - forgotten
            begun = begun - forgotten
            val owners = forgotten.mapTo(mutableSetOf(), ::ownerOf)
            listed.replaceAll { _, had -> Listed(had.machines, had.letGo + owners) }
        }
        return alerts
    }

    fun workTimes(): Map<String, WorkTime> = times

    internal companion object {
        /**
         * So many are remembered that are not in the list any more. They have ended, or their machine is not linked: which of the two nobody
         * can tell, so the ones that were seen last stay.
         */
        const val GONE = 1_000
    }
}
