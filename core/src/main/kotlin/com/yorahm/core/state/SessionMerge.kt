package com.yorahm.core.state

/**
 * One list of sessions out of every connected stream. hc relays other machines' sessions, so connecting to all three
 * (D46) sees each session up to three times. The owner's own stream wins; a relayed copy is used only while the
 * owner is not connected. Relays are tried in host order so the pick does not flip between calls.
 */
fun mergeSessions(streams: Collection<StreamState>): Map<String, Session> {
    val byHost = streams.associateBy { it.host }
    val addresses = streams.flatMap { it.sessions.keys }.toSortedSet()
    return addresses.associateWith { address ->
        val owner = byHost[ownerOf(address)]?.sessions?.get(address)
        owner ?: streams.sortedBy { it.host }.firstNotNullOf { it.sessions[address] }
    }
}
