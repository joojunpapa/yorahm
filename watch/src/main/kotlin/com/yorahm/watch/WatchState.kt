package com.yorahm.watch

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import com.yorahm.core.state.ownerOf
import com.yorahm.core.system.Can
import com.yorahm.core.system.SessionSystems

/** How it stands with one machine. Those that are not up say why, because what a person can do about it differs. */
enum class Link {
    CONNECTING, UP,
    /** Not wanted right now: in the background only one machine is linked. */
    CLOSED,
    /**
     * No answer, although it answered from here before, or there is a way that always leads to it. Also where the machine itself answers and none
     * of its session systems does ([SystemState.SILENT]).
     */
    DOWN,
    /** It is connected, and has nothing that keeps sessions. As long as that is so it stays connected: it is not lost, and there is nothing to dial for. */
    NO_SYSTEM,
    /** No answer, and it has never answered on this network: it is off, has a new address, or this is somebody else's Wi-Fi. */
    NOT_FOUND,
    /** Its addresses lead through a VPN that is not on. */
    NEEDS_VPN,
    /** It is at home, and the phone is not. */
    AWAY,
    /** The phone has no network, or Android holds this app's traffic back. */
    OFFLINE,
    /** Another device answers at its address — or it was set up anew. Nothing was sent there. */
    OTHER_KEY,
    /** It is the machine, and it does not let this phone in from here. */
    REFUSED,
    /** Nobody has checked its fingerprint yet, so it is not dialled. */
    UNCHECKED,
}

/** How it stands with one session system of a machine that is linked, as far as that is known. */
enum class SystemState {
    /** It tells of its sessions. */
    THERE,
    /** It gives no answer, or is missing though it had been there, and is asked again: what goes on in its sessions, and whether there are any, nobody knows. */
    SILENT,
    /** It is installed and does not run, so there are none. */
    NOT_RUNNING,
}

/** Everything the screen and the notifications draw from. Immutable; the supervisor publishes a new one per change. */
data class WatchState(
    val mode: Mode = Mode.FOREGROUND,
    val links: Map<String, Link> = emptyMap(),
    /**
     * The session systems of each machine that there is a connection to, by their names, without those that have not said a word yet. So a machine
     * that is [Link.DOWN] and has some here answers itself, and none of them does.
     */
    val systems: Map<String, Map<String, SystemState>> = emptyMap(),
    /**
     * What can be done with each session system that a machine has, by their names and in the phone's order: with one that has never said it, as
     * much as the phone can do there at most. A machine that has none stands here with nothing.
     */
    val systemsCan: Map<String, Map<String, Set<Can>>> = emptyMap(),
    /** The session systems that the phone knows. A session that is not in the list just now is one of theirs by its name. */
    val known: SessionSystems = SessionSystems.KNOWN,
    /** By way of which machine one that is up is linked, or one that refuses the phone does so: the phone does not reach it by itself (D180). */
    val via: Map<String, String> = emptyMap(),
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
    /** The terminals that [agent] runs in, by machine, of the machines that are connected. */
    fun terminals(agent: AgentKind): Map<String, List<String>> =
        sessions.values.filter { it.alive && it.agent == agent && links[ownerOf(it.address)] == Link.UP }
            .map { it.address }.sorted().groupBy(::ownerOf) { it.substringAfter('/') }

    /**
     * What the phone can do with the session at [address]. All that the screens offer, and all that goes out, is held against this. Of one that is
     * not in the list just now it is what goes for all sessions of its system.
     */
    fun can(address: String): Set<Can> = sessions[address]?.can
        ?: known.find(address.substringAfter('/'))?.let { system -> systemsCan[ownerOf(address)]?.get(system.name) ?: system.adapter.can }.orEmpty()

    /** How a person knows it. One that is not in the list is known by its address alone. */
    fun shown(address: String): String = sessions[address]?.shown ?: address

    /** What it is called, and where it has no name how a person knows it. */
    fun nameOf(address: String): String = sessions[address]?.name ?: shown(address)

    /** What of ending it, or taking it off the list, stands in its menus. One that is not in the list just now is taken to run. */
    fun end(address: String): EndRule.Entry = EndRule.entry(alive = sessions[address]?.alive != false, can(address))

    /** hc keeps the files that were sent to a session with a command of its own (`hc put`), and deletes them with it. */
    fun filesGoWith(address: String): Boolean = known.find(address.substringAfter('/')) == HcSystem

    /**
     * The session system that a new session on [host] goes to: the first that can begin one, also when it gives no answer just now, or sessions
     * would begin in two places. Null: it has none, or nothing is known of it.
     */
    fun startsIn(host: String): String? = systemsCan[host]?.let { all -> all.keys.find { Can.START in all.getValue(it) } ?: all.keys.firstOrNull() }

    /** Why no new session can be begun on [host]. Null: one can, or it is not known that none can. */
    fun noStart(host: String): NoStart? {
        val all = systemsCan[host] ?: return null
        val system = startsIn(host) ?: return NoStart(NoStart.Why.NO_SYSTEM)
        return when {
            Can.START !in all.getValue(system) -> NoStart(NoStart.Why.CANNOT, system)
            systems[host]?.get(system) == SystemState.NOT_RUNNING -> NoStart(NoStart.Why.NOT_RUNNING, system)
            else -> null
        }
    }

    /** D47: in the background everything rides on one machine; when it is not up, no alert can arrive. */
    fun backgroundBlind(config: WatchConfig): Boolean =
        mode == Mode.BACKGROUND && links[config.backgroundHost] != Link.UP

    /**
     * The session systems of [host] that give no answer while another one there does, or may be about to. Their sessions have left the list and
     * cannot ring, and without a word that would look as if there were none. (Where none of them does the machine itself counts as [Link.DOWN].)
     */
    fun silent(host: String): List<String> = if (links[host] != Link.UP) emptyList() else systems[host].orEmpty().filterValues { it == SystemState.SILENT }.keys.toList()

    /** What is to be said over the list: whose sessions are missing in it, and which machines are reached through another one: that one had better stay on. */
    val notes: List<LinkNote>
        get() {
            val whole = links.toSortedMap().entries.filter { (host, link) -> link !in QUIET || link == Link.UP && host in via }
                .groupBy({ (host, link) -> link to via[host] }, { it.key }).map { (of, hosts) -> LinkNote(of.first, hosts, through = of.second) }
            return whole + links.keys.sorted().flatMap { host -> silent(host).map { it to host } }.groupBy({ it.first }, { it.second }).map { (system, hosts) -> LinkNote(Link.DOWN, hosts, system) }
        }

    private companion object {
        /** All is well with these, or will be in a moment, or it is meant to be so. */
        val QUIET = setOf(Link.UP, Link.CONNECTING, Link.CLOSED)
    }
}

/**
 * What is to be said of these machines; those for which it is the same share one. As a rule why their sessions are not in the list. [system]: only the ones
 * that this session system keeps are missing, because it gives no answer. [through] = as in [WatchState.via].
 */
data class LinkNote(val link: Link, val hosts: List<String>, val system: String? = null, val through: String? = null)

/** Why no new session can be begun on a machine, and which [system] of its that is about. */
data class NoStart(val why: Why, val system: String = "") {
    enum class Why {
        /** Nothing there keeps sessions. */
        NO_SYSTEM,

        /** The phone cannot begin one in what the machine has. At the machine a person can. */
        CANNOT,

        /** It is installed and has to be opened there once. */
        NOT_RUNNING,
    }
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
