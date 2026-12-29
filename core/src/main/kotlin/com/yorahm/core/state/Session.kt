package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.TerminalName
import com.yorahm.core.system.Can
import com.yorahm.core.system.SystemInfo

/**
 * What the screen shows for a session (D9 — same states as hc's OSC 7501, plus [NO_AGENT] for a plain shell).
 *
 * [BACKGROUND] is the app's own (D139): the answer is finished, but hc goes on reporting `working` for as long as
 * work the agent started in the background still runs — a session that answered after an hour showed as working
 * for five, waiting on a shell set for the morning. A whole record has the word for it.
 */
enum class DisplayState {
    WORKING, BLOCKED, DONE, BACKGROUND, IDLE, ERROR, UNKNOWN, NO_AGENT;

    /** The last answer is finished and there to read. */
    val answered: Boolean get() = this == DONE || this == BACKGROUND

    companion object {
        /** [whole] = out of a whole record: there the word alone counts. Whoever made it on the machine has looked at the rest of the report. */
        fun of(status: AgentStatus?, whole: Boolean = false): DisplayState = when (status?.state) {
            null -> NO_AGENT
            "working" -> if (!whole && status.msg?.let(STILL_RUNNING::matches) == true) BACKGROUND else WORKING
            "blocked" -> BLOCKED
            "done" -> DONE
            "background" -> if (whole) BACKGROUND else UNKNOWN // no word of hc's
            "idle" -> IDLE
            "error" -> ERROR
            else -> UNKNOWN // includes hc's own "unknown" and any state added later
        }

        /**
         * hc's message from the moment the answer ends with a background shell still running: 「1 shell still running」
         * (measured 2026-12-03, Claude Code 2.1.333). Other kinds of background work were not measured and are
         * assumed to read the same way, 「<n> <kind> still running」.
         */
        private val STILL_RUNNING = Regex("\\d+ .+ still running")
    }
}

/**
 * Every address in the app reads `<machine>/tN` (D19). A stream reports its own terminals bare (`t5`) and relayed
 * ones already prefixed (`desk/t11`), so only bare ones get the stream's machine name.
 */
fun canonicalAddress(streamHost: String, address: String): String =
    if ('/' in address) address else "$streamHost/$address"

fun ownerOf(canonical: String): String = canonical.substringBefore('/')

/**
 * A machine name and a terminal's on it ([TerminalName]). Commands take the terminal part as it is, so a stream's address
 * that is anything else is dropped where it comes in: one odd name from one machine stopped the whole app, alerts
 * for the other machines included (review 2026-12-05).
 */
fun usableAddress(canonical: String): Boolean = ADDRESS.matches(canonical)

private val ADDRESS = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}/${TerminalName.RULE}")

/** One piece of an agent's background work (a subagent or a background command), shown under its session. */
data class Subtask(val id: String, val state: String, val title: String)

/** How a session was cut off: with its machine, or somebody has ended its program from outside. */
enum class CutOff { RESTART, OUTSIDE }

/** A conversation by whose it is and its id there. */
data class SessionConversation(val agent: AgentKind, val id: String)

data class Session(
    val address: String,
    val name: String? = null,
    val cwd: String? = null,
    val title: String? = null,
    val status: AgentStatus? = null,
    /** What a piece of its work asks. Before its first word of its own Codex asks so whether to trust the folder (D264). */
    val asks: AgentStatus? = null,
    val turn: Long? = null,
    val parent: String? = null,
    /** Program in front (the foreground event, else argv[0]); names a session that has no agent status. */
    val foreground: String? = null,
    /** The persona it was started with (`--agent <name>` on the program in front), shown under its name. */
    val persona: String? = null,
    /** false once its program ended; hc keeps listing it until it is removed. */
    val alive: Boolean = true,
    /** By id, like hcl. */
    val subtasks: List<Subtask> = emptyList(),
    /**
     * When the display state last changed, for "newest first". From hc's `status_ms` in a snapshot (relayed sessions
     * may lack it), then the time the app received a state change — status events do not carry `status_ms`.
     */
    val changedAtMs: Long? = null,
    /** hc labels; `yorahm.place` (or the older `sct.place`) asks the desk to put it beside its parent (D144). */
    val labels: Map<String, String> = emptyMap(),
    /** When hc started it (the machine's clock). */
    val createdMs: Long? = null,
    /**
     * Done, and in the background until then: the answer is the same, only the work behind it has ended, by somebody's hand. (An agent that
     * goes on by itself says first that it works.) So it is where one stream has heard the one straight after the other. Where something may
     * lie between the two, as across a drop, it may be another answer (D264).
     */
    val sameStop: Boolean = false,
    /** The session system that tells of it in whole records ([HcMessage.Whole]). Null: hc. */
    val system: SystemInfo? = null,
    /** What it is called in the windows of that system, if anything. */
    val show: String? = null,
    /** Nobody knows what its program does ([com.yorahm.core.hc.TerminalInfo.untold]). */
    val untold: Boolean = false,
    /** What the phone can do with it. The screens offer no more, and no more is asked of its machine. */
    val can: Set<Can> = Can.HC,
    /** Set of one that has not ended by itself, and of no other. */
    val cutOff: CutOff? = null,
    /** The one that it was in last, where its system knows. */
    val conversation: SessionConversation? = null,
    val foregroundPid: Long? = null,
    val foregroundStart: String? = null,
) {
    val state: DisplayState get() = if (untold) DisplayState.UNKNOWN else DisplayState.of(status, whole = system != null)
    val agent: AgentKind get() = AgentKind.of(foreground, status ?: asks)

    /** Nobody knows which program has the keys there. hc's lines leave it out where that is the one that it began with. */
    val unseen: Boolean get() = system != null && foreground == null

    /** How a person knows it. Only to be read: it can change, and all that is kept or asked for goes by the [address]. */
    val shown: String get() = if (show == null) address else "${ownerOf(address)}/$show"
}

/** `--agent <name>` or `--agent=<name>` in a program's argv (Claude Code's persona flag, D101). */
fun personaOf(argv: List<String>): String? {
    argv.forEachIndexed { i, a ->
        if (a == "--agent") return argv.getOrNull(i + 1)?.takeIf { it.isNotBlank() && !it.startsWith("-") }
        if (a.startsWith("--agent=")) return a.removePrefix("--agent=").takeIf { it.isNotBlank() }
    }
    return null
}
