package com.yorahm.core.hc

/**
 * What the input box does with a line that starts with / (D103·D119). The app knows as little as it can about the
 * commands themselves (how to manage them is D125): everything goes through except a short block list.
 */
object SlashCommands {
    sealed interface Route {
        /** /model·/effort: the session-only buttons — Claude Code's own picker saves a global default on Enter. */
        data object Picker : Route

        /** Not sent from the phone; [name] says which. */
        data class Blocked(val name: String) : Route

        /** A bare command: typed as keys (no 5 s wait for a turn it may not start), only into an empty input box. */
        data object Keys : Route

        /** Words, or a command with arguments: hc send as typed. */
        data object Send : Route
    }

    /**
     * Account-level, not session-level: /logout signs that machine's Claude out for every session on it, /login needs
     * a browser the phone cannot finish the flow in.
     */
    val BLOCKED = setOf("logout", "login")

    /** A bare command the keys path may type — also checked again in actions.py and [ActionCommands.command]. */
    val BARE = Regex("/[a-z][a-z0-9-]{0,30}")

    fun route(text: String): Route {
        val line = text.trim()
        if (!line.startsWith("/")) return Route.Send
        val name = line.drop(1).substringBefore(' ').lowercase()
        return when {
            name == "model" || name == "effort" -> Route.Picker
            name in BLOCKED -> Route.Blocked(name)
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
