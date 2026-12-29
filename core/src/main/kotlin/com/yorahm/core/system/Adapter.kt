package com.yorahm.core.system

import com.yorahm.core.hc.RemotePython

/**
 * The files that know one session system on its machine, for each thing that a command can need of them, in the order in which they go out:
 * behind what every script begins with ([RemotePython.COMMON]) and in front of the helpers, which know the agents and no system. What a
 * system has to do for them stands at the head of system/system.py.
 *
 * hc's come in pieces: a terminal is read every second or two, and what is sent for that takes time on the way.
 */
class Adapter(
    /** To read a terminal, and no more. */
    val reads: List<String>,
    /** To know a session, and who runs there. */
    val knows: List<String>,
    /** To know all of its sessions. */
    val lists: List<String>,
    /** To know whether it is there. That is asked whenever the phone has connected, also in a pocket, so nothing else goes along. */
    val here: List<String> = lists,
    /** To press keys, and to end a session. Null as long as the phone cannot type, start or end anything there. */
    val presses: List<String>? = null,
    /** To put a message into an agent's input box, and pictures. */
    val messages: List<String>? = presses,
    /** To type the command of a new session into its shell. */
    val launches: List<String>? = messages,
    /** To answer a dialog with words, beside what [presses] has. */
    dialogText: List<String> = emptyList(),
    /** Says why something did not go in the words that the phone has for it. */
    val actionReplies: List<String> = emptyList(),
    /** To stop an agent. */
    val stops: List<String>? = presses,
    /** What it can beyond hc. */
    extraCan: Set<Can> = emptySet(),
) {
    /** For a dialog that is answered with words. */
    val answers: List<String>? = presses?.let { (it + dialogText).distinct() }

    /** The most that the phone can do there, whatever the system says that it can. */
    val can: Set<Can> = if (presses == null) setOf(Can.READ, Can.RELAY) else Can.HC + extraCan

    /** One that is small has a single [file] for everything. */
    constructor(file: String) : this(whole(file), whole(file), whole(file))

    private companion object {
        fun whole(file: String) = listOf(RemotePython.PROGRAMS, file)
    }
}
