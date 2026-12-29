package com.yorahm.core.hc

/**
 * Whether Claude Code has ultracode on, as it shows right over its own input box: the same words can stand in the talk. The row there is Claude
 * Code's own, and empty when it has nothing to say. Measured 2026-12-29 on 2.1.358, 20 to 200 columns wide, idle and at work.
 */
object Ultracode {
    fun command(on: Boolean) = "/effort ultracode ${if (on) "on" else "off"}"

    /**
     * [on]: null = it is not to be seen. [refused]: what Claude Code says instead of turning it on, 「Ultracode needs dynamic workflows turned on
     * (see /config). …」. [asked]: how often the command to turn it on stands in the talk, to tell a new refusal from the one before.
     * [named]: the edge of the input box bears the word. It does while ultracode is on, but for a session of that name as well. Null: no input box.
     */
    data class Seen(val on: Boolean?, val refused: String?, val asked: Int, val named: Boolean?)

    /** 「◐ medium · ultracode · /effort」 or, off, 「◐ medium · /effort」. It is cut off where the terminal ends. */
    private val LABEL = Regex("""\S \w+ · (ultr|/eff).*""")
    private val NAMED = Regex("─ ultracode ─+$")
    private val ASKED = Regex("""❯\s+/effort ultracode (on|off)""")

    // Whole sentences of Claude Code's, or as much of them as the terminal has room for: an answer can begin with the same word.
    private const val ON = "Ultracode on (this session only)"
    private const val OFF = "Ultracode off. Effort stays"
    private val REFUSED = listOf("Ultracode needs dynamic workflows turned on", "Ultracode isn't available on")

    fun seen(screen: String): Seen {
        val lines = screen.lines().map { it.trimEnd() }
        val box = DrawnLine.inputBox(lines) ?: return Seen(null, null, 0, null)
        val row = lines.getOrNull(box.first - 1)?.trim().orEmpty()
        val talk = lines.take(maxOf(box.first - 1, 0)).filter { it.isNotEmpty() }
        val label = LABEL.matchEntire(row)?.let { it.groupValues[1] == "ultr" }
        // At work the answer is a notice in that row and nothing in the talk.
        val answer = row.takeIf { state(it) != null || refusal(it) } ?: answer(talk)
        return Seen(
            label ?: answer?.let(::state), answer?.takeIf(::refusal),
            talk.count { ASKED.matchEntire(it)?.groupValues?.get(1) == "on" }, NAMED.containsMatchIn(lines[box.first]),
        )
    }

    private fun state(words: String) = if (says(words, ON)) true else if (says(words, OFF)) false else null
    private fun refusal(words: String) = REFUSED.any { says(words, it) }
    private fun says(words: String, sentence: String) =
        words.startsWith(sentence) || words.endsWith("…") && words.length > "Ultracode on".length && sentence.startsWith(words.dropLast(1).trimEnd())

    /** What stands under the command, as long as nothing came after it. */
    private fun answer(talk: List<String>): String? {
        val under = talk.drop(talk.indexOfLast(ASKED::matches).takeIf { it >= 0 }?.plus(1) ?: return null)
        if (under.firstOrNull()?.trim()?.startsWith("⎿") != true || under.drop(1).any { !it.startsWith("    ") }) return null
        return under.joinToString(" ") { it.trim() }.removePrefix("⎿").trim()
    }
}
