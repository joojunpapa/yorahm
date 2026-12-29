package com.yorahm.core.transcript

import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.RemotePython
import com.yorahm.core.hc.SystemScripts
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.SessionSystems

/**
 * Remote commands for the conversation view (D96·D97), run by transcript.py and claude.py (next to this class, see [RemotePython]).
 * Only values the app checked go into a command line: a terminal name, a session id, numbers.
 */
open class TranscriptCommands(private val systems: SessionSystems) {
    /** For all the session systems that the app knows. */
    companion object : TranscriptCommands(SessionSystems.KNOWN) {
        /** One page of raw transcript; the helper widens it to whole lines and drops what the app never draws. */
        const val PAGE_BYTES = 262_144

        private val SESSION_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        /** The conversation, or one of its subagents: `<sessionId>/<agentId>` (D22). */
        private val TARGET = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(/a[0-9a-f]{6,40})?")

        private const val SESSIONS = "/com/yorahm/core/hc/claude_home.py"
        /** Which conversation it is the session system is asked, and what stands in it only the record. */
        private val finder = SystemScripts(TranscriptCommands::class.java, Adapter::knows, SESSIONS, "pages.py", "claude.py")
        val helper = RemotePython(TranscriptCommands::class.java, SESSIONS, "transcript.py")

        /**
         * What transcript.py does, without the words about it. What the phone gets of a record is decided there and nowhere else, so what it keeps of
         * them goes by this: another comment throws nothing away.
         */
        val script: String by lazy { statements(RemotePython(TranscriptCommands::class.java, "transcript.py").source) }

        internal fun statements(source: String): String = RemotePython.program(source).lineSequence().filter { it.isNotBlank() }.joinToString("\n") { it.trimEnd() }
    }

    private fun python(vararg args: Any) = helper.command(*args)

    /** [terminal] is the address on its own machine (`t5`, not `server/t5`). */
    fun resolve(terminal: String): String = finder.command("resolve", systems.terminal(terminal))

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
        return RemoteCommand.untilStdinCloses(python("follow", pid, sessionId, from))
    }

    /** The opening line of the last answer in the terminal's conversation (D124): one line, {"sct":"last",…}. */
    fun last(terminal: String): String = finder.command("last", systems.terminal(terminal))

    /**
     * [command] run on another machine from the one the app is linked to (D124: in the background only the watching
     * machine is linked). [alias] is that machine's ssh name there — the same name the app uses (one machine reached the
     * others by their aliases; by address its key was not offered, measured 2026-12-02). Never asks for a password or a host key.
     */
    fun via(alias: String, command: String): String {
        require(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}").matches(alias)) { "not a host name: $alias" }
        return "ssh -o BatchMode=yes -o ConnectTimeout=5 -o StrictHostKeyChecking=yes $alias " + RemoteCommand.quoted(command)
    }

    /** The session's subagents (D22): one line, {"sct":"subagents","list":[…]}. */
    fun subagents(sessionId: String): String {
        require(SESSION_ID.matches(sessionId)) { "not a session id: $sessionId" }
        return python("subagents", sessionId)
    }
}
