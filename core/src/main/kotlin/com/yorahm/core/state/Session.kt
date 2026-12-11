package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus

/**
 * What the screen shows for a session (D9 — same states as hc's OSC 7501, plus [NO_AGENT] for a plain shell).
 *
 * [BACKGROUND] is the app's own (D139): the answer is finished, but hc goes on reporting `working` for as long as
 * work the agent started in the background still runs — a session that answered after an hour showed as working
 * for five, waiting on a shell set for the morning.
 */
enum class DisplayState {
    WORKING, BLOCKED, DONE, BACKGROUND, IDLE, ERROR, UNKNOWN, NO_AGENT;

    /** The last answer is finished and there to read. */
    val answered: Boolean get() = this == DONE || this == BACKGROUND

    companion object {
        fun of(status: AgentStatus?): DisplayState = when (status?.state) {
            null -> NO_AGENT
            "working" -> if (status.msg?.let(STILL_RUNNING::matches) == true) BACKGROUND else WORKING
            "blocked" -> BLOCKED
            "done" -> DONE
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
 * A machine name and an hc terminal (`t5`, `t1m`). Commands take the terminal part as it is, so a stream's address
 * that is anything else is dropped where it comes in: one odd name from one machine stopped the whole app, alerts
 * for the other machines included (review 2026-12-05).
 */
fun usableAddress(canonical: String): Boolean = ADDRESS.matches(canonical)

private val ADDRESS = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}/[a-z0-9][a-z0-9._-]{0,31}")

/** One piece of an agent's background work (a subagent or a background command), shown under its session. */
data class Subtask(val id: String, val state: String, val title: String)

data class Session(
    val address: String,
    val name: String? = null,
    val cwd: String? = null,
    val title: String? = null,
    val status: AgentStatus? = null,
    val turn: Int? = null,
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
    /** hc labels; `sct.place` asks the desk to put it beside its parent (D144). */
    val labels: Map<String, String> = emptyMap(),
    /** When hc started it (the machine's clock). */
    val createdMs: Long? = null,
) {
    val state: DisplayState get() = DisplayState.of(status)
}

/** `--agent <name>` or `--agent=<name>` in a program's argv (Claude Code's persona flag, D101). */
fun personaOf(argv: List<String>): String? {
    argv.forEachIndexed { i, a ->
        if (a == "--agent") return argv.getOrNull(i + 1)?.takeIf { it.isNotBlank() && !it.startsWith("-") }
        if (a.startsWith("--agent=")) return a.removePrefix("--agent=").takeIf { it.isNotBlank() }
    }
    return null
}
