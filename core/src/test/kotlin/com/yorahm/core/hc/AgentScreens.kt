package com.yorahm.core.hc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Screens of Codex and Antigravity (test resources hc/codex and hc/agy, each screen under a 「=== name」 line; the first line of
 * a file says where they are from). Those in a file named after the version alone are from their source, the others are
 * [Moment]s of programs that ran.
 */
object AgentScreens {
    /** What hc said, the files of its own that the program held open (hc's record has 0 for its pid), what stood on its terminal. */
    class Moment(val hc: JsonObject, val records: List<String>, val screen: String)

    private fun moments(file: String): Map<String, Moment> = screens(file).mapValues { (_, t) ->
        val (above, screen) = t.split("\n--- screen\n", limit = 2)
        val parts = above.removePrefix("--- hc\n").split("\n--- record\n")
        Moment(Json.parseToJsonElement(parts.first()).jsonObject, parts.drop(1), screen)
    }

    /** Requests of Codex, one of each kind. */
    val REQUESTS by lazy { moments("codex/requests-0.179.0") }

    /** Whole terminals: a message sent there reached the talk where the name begins with 「takes-」, and only there. */
    val CODEX_RAN by lazy { moments("codex/screens-0.179.0") }
    val AGY_RAN by lazy { moments("agy/screens-1.6.2") }

    private fun screens(file: String): Map<String, String> = javaClass.getResource("/hc/$file.txt")!!.readText()
        .split(Regex("(?m)^=== ")).drop(1).associate { it.substringBefore('\n') to it.substringAfter('\n').trimEnd('\n') }

    private val codex = screens("codex/0.179.0")
    private val agy = screens("agy/1.6.2")

    /** A conversation that ends in what could pass for a dialog's first and last line. */
    const val TALK = "› please look at the login page\n\n• I looked at it.\n\n" +
        "  Would you like to run the tests next? Then press enter to confirm or esc to go back.\n\n"

    /** A whole terminal of Codex: most snapshots show a dialog alone. */
    fun codex(name: String): String = checkNotNull(codex[name]) { "no $name" }.let { if (name in WHOLE) it else TALK + it }
    fun agy(name: String): String = checkNotNull(agy[name]) { "no $name" }

    private val WHOLE = setOf("side-pane", "side-pane-new", "watched-agent", "close-side-chat", "agents-beside", "agents", "resume", "transcript", "pager")

    /** [name] with [words] in the input box in place of what stands there. */
    fun draft(words: List<String>, name: String = "idle"): String = codex(name).let { t ->
        val at = t.lastIndexOf("\n› ") + 1
        t.take(at) + "› " + words.joinToString("\n  ") + t.substring(t.indexOf('\n', at))
    }

    /** Codex takes what is typed as a message there: at rest, at work, reading back. */
    val CODEX_TALKS = listOf(
        "idle", "idle-warning", "working", "working-32", "working-scrolled", "working-queued", "scrolled-up", "scrolled-up-warning", "draft-between-rules", "esc-again", "esc-esc",
        "goal-paused", "typed-command", "selected-text", "stars", "side-pane", "shortcuts", "browsing",
        // Words that someone has begun: hc waits for them as for any others.
        "suggestions", "suggestions-skill",
        // Reads like a list of ticks in the box, for the moment in which it saves.
        "experimental-saving",
    )
    val AGY_TALKS = listOf("idle", "idle-45", "working", "working-queued", "draft", "leaving")

    /** Something else has the keys. */
    val CODEX_MENUS = codex.keys - CODEX_TALKS.toSet() - "shell-mode"
    val AGY_MENUS = agy.keys - AGY_TALKS.toSet() - "bash-mode"
}
