package com.yorahm.core.state

/**
 * One list of sessions out of every connected stream, of which a machine has one for each of its session systems. hc relays other
 * machines' sessions, so connecting to all three (D46) sees each session up to three times. What its own machine tells wins, in whichever of
 * its streams: only one of them can have it ([StreamState]). A relayed copy is used only where none of them does, as when the machine
 * or this one system there is not connected. Relays are tried in host order so the pick does not flip between calls.
 */
fun mergeSessions(streams: Collection<StreamState>): Map<String, Session> {
    val byHost = streams.groupBy { it.host }
    val addresses = streams.flatMap { it.sessions.keys }.toSortedSet()
    return addresses.associateWith { address ->
        val owner = byHost[ownerOf(address)]?.firstNotNullOfOrNull { it.sessions[address] }
        owner ?: streams.sortedBy { it.host }.firstNotNullOf { it.sessions[address] }
    }
}
