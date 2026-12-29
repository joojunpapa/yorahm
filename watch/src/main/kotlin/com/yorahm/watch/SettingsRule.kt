package com.yorahm.watch

import com.yorahm.core.system.Can

/** What the settings say of the session systems that the machines have (D264), and nothing of a machine of which that is not known. */
object SettingsRule {
    /**
     * The machines and session systems whose sessions cannot ring while the app is closed. Then the phone stays connected with one machine alone,
     * [kept] (D47), and hears of the others only what is passed on there: that is, if at all, the sessions of the same system ([Can.RELAY]). [others]:
     * the machines beside it, in their order on the screen. [listens]: the phone goes on listening at all (D55). Where it does not, none of them rings.
     */
    fun unheard(state: WatchState?, kept: String, others: List<String>, listens: Boolean): List<Pair<String, String>> {
        val there = state?.systemsCan?.get(kept).takeIf { listens } ?: return emptyList()
        val passedOn = there.filterValues { Can.RELAY in it }.keys
        return others.filter { it != kept }.flatMap { host -> (state?.systemsCan?.get(host).orEmpty().keys - passedOn).map { host to it } }
    }

    /** A session that an agent opens there has no place beside its own: nothing there keeps the word for it ([Can.LABEL]). */
    fun noPlace(state: WatchState?, host: String): Boolean = state?.systemsCan?.get(host).orEmpty().let { all -> all.isNotEmpty() && all.values.none { Can.LABEL in it } }
}
