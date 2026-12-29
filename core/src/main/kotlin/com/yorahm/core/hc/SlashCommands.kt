package com.yorahm.core.hc

/**
 * What the input box does with a line that starts with / (D103·D119). The app knows as little as it can about the
 * commands themselves (how to manage them is D125): everything goes through except a short block list.
 */
object SlashCommands {
    sealed interface Route {
        /** /model·/effort: the session-only buttons — Claude Code's own picker saves a global default on Enter. Not [ULTRACODE]. */
        data object Picker : Route

        /** Not sent from the phone; [name] says which. */
        data class Blocked(val name: String) : Route

        /** A bare command: typed as keys (no 5 s wait for a turn it may not start), only into an empty input box. */
        data object Keys : Route

        /** Words, or a command with arguments: hc send as typed. */
        data object Send : Route
    }

    /**
     * Account-level, not session-level: /logout signs that machine's agent out for every session on it (Codex ends as well), /login
     * needs a browser the phone cannot finish the flow in.
     */
    val BLOCKED = setOf("logout", "login")

    /** The command of [BLOCKED] that this line is, null: none. Only what stands first: `/mcp login` is another one. */
    fun blocked(text: String): String? = text.trim().takeIf { it.startsWith("/") }?.drop(1)?.let(::name)?.takeIf { it in BLOCKED }

    /** Up to any blank: a line break or a tab parts them as well. */
    private fun name(command: String) = command.takeWhile { !it.isWhitespace() }.lowercase()

    /** A bare command the keys path may type — also checked again in talk.py and [ActionCommands.command]. */
    val BARE = Regex("/[a-z][a-z0-9-]{0,30}")

    /** What of /effort holds for this session alone, whatever way it is given, and saves nothing (measured 2026-12-29 on 2.1.358). */
    private val ULTRACODE = Regex("/effort +ultracode(?: +(?:on|off))?")

    fun route(text: String): Route {
        val line = text.trim()
        if (!line.startsWith("/") || ULTRACODE.matches(line)) return Route.Send
        val name = name(line.drop(1))
        return when {
            name == "model" || name == "effort" -> Route.Picker
            blocked(line) != null -> Route.Blocked(name)
            BARE.matches(line) -> Route.Keys
            else -> Route.Send
        }
    }

    /**
     * Offered under the input box while a / command is being typed, before the session's own skills and commands.
     * Not /help: what it shows lives on the terminal screen only — in the app it is a menu to close (2026-12-02).
     */
    val SUGGESTED = listOf("clear", "compact", "context", "init", "review")
}
