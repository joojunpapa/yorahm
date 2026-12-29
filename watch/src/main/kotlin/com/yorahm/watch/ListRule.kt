package com.yorahm.watch

import com.yorahm.core.state.Session

/** What the list shows of the machines, and of the sessions that have ended (D9, D98). What is said over it: [WatchState.notes]. */
object ListRule {
    /** The dot beside a machine's name. */
    enum class Dot {
        /** Its sessions are in the list. */
        WELL,

        COMING,

        /** Something keeps it away that ought not to. */
        WRONG,

        /** Nothing is wrong with it. It waits for a network, for the person, or for something that keeps sessions. */
        WAITS,
    }

    fun dot(link: Link): Dot = when (link) {
        Link.UP -> Dot.WELL
        Link.CONNECTING -> Dot.COMING
        Link.DOWN, Link.NOT_FOUND, Link.OTHER_KEY, Link.REFUSED -> Dot.WRONG
        Link.CLOSED, Link.NEEDS_VPN, Link.AWAY, Link.OFFLINE, Link.UNCHECKED, Link.NO_SYSTEM -> Dot.WAITS
    }

    /** One that has ended and is listed still, for as long as nobody takes it off or until it leaves by itself. */
    data class Ended(val session: Session, val entry: EndRule.Entry)

    fun ended(state: WatchState): List<Ended> = state.sessions.values.filter { !it.alive && it.cutOff == null }.sortedBy { it.address }.map { Ended(it, state.end(it.address)) }

    /** One that did not end by itself. It stands on top: somebody was in the middle of something there. [again] = it can be opened as it was. */
    data class CutOff(val session: Session, val again: Boolean, val entry: EndRule.Entry)

    fun cutOff(state: WatchState): List<CutOff> =
        state.sessions.values.filter { !it.alive && it.cutOff != null }.sortedBy { it.address }.map { CutOff(it, EndRule.opensAgain(it), state.end(it.address)) }
}
