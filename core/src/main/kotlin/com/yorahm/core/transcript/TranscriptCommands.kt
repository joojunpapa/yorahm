package com.yorahm.core.transcript

import com.yorahm.core.hc.HcCommands
import com.yorahm.core.hc.RemotePython

/**
 * Remote commands for the conversation view (D96·D97), run by transcript.py (next to this class, see [RemotePython]).
 * Only values the app checked go into a command line: a terminal name, a session id, numbers.
 */
object TranscriptCommands {
    /** One page of raw transcript; the helper widens it to whole lines and drops what the app never draws. */
    const val PAGE_BYTES = 262_144

    private val TERMINAL = Regex("[a-z0-9][a-z0-9._-]{0,31}")
    private val SESSION_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    /** The conversation, or one of its subagents: `<sessionId>/<agentId>` (D22). */
    private val TARGET = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(/a[0-9a-f]{6,40})?")

    val helper = RemotePython("transcript.py", TranscriptCommands::class.java)
    val script: String get() = helper.source

    private fun python(vararg args: Any) = helper.command(*args)

    /** [terminal] is the address on its own machine (`t5`, not `server/t5`). */
    fun resolve(terminal: String): String {
        require(TERMINAL.matches(terminal)) { "not a terminal: $terminal" }
        return python("resolve", terminal)
    }

    /** Records that start before [end] (-1 = the end of the file), about [maxBytes] of them. */
    fun page(sessionId: String, end: Long, maxBytes: Int = PAGE_BYTES): String {
        require(TARGET.matches(sessionId)) { "not a session id: $sessionId" }
        require(maxBytes > 0)
        return python("page", sessionId, end, maxBytes)
    }

    /** New records from [from] on, until the session changes (/clear) or Claude Code ends; stops with stdin. */
    fun follow(pid: Int, sessionId: String, from: Long): String {
        require(TARGET.matches(sessionId)) { "not a session id: $sessionId" }
        require(pid > 0 && from >= 0)
        return HcCommands.untilStdinCloses(python("follow", pid, sessionId, from))
    }

    /** The opening line of the last answer in the terminal's conversation (D124): one line, {"sct":"last",…}. */
    fun last(terminal: String): String {
        require(TERMINAL.matches(terminal)) { "not a terminal: $terminal" }
        return python("last", terminal)
    }

    /**
     * [command] run on another machine from the one the app is linked to (D124: in the background only the watching
     * machine is linked). [alias] is that machine's ssh name there — the same name the app uses (one machine reached the
     * others by their aliases; by address its key was not offered, measured 2026-12-02). Never asks for a password or a host key.
     */
    fun via(alias: String, command: String): String {
        require(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}").matches(alias)) { "not a host name: $alias" }
        return "ssh -o BatchMode=yes -o ConnectTimeout=5 -o StrictHostKeyChecking=yes $alias " + quote(command)
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** The session's subagents (D22): one line, {"sct":"subagents","list":[…]}. */
    fun subagents(sessionId: String): String {
        require(SESSION_ID.matches(sessionId)) { "not a session id: $sessionId" }
        return python("subagents", sessionId)
    }
}
