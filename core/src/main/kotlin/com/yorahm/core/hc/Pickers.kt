package com.yorahm.core.hc

/**
 * Claude Code's /effort and /model pickers as they stand on the terminal screen (D103). The app moves the cursor with
 * arrow keys and confirms with `s` — 「use this session only」. Enter, or `/effort <level>`, also saves the value as
 * the default for every new session (measured 2026-12-01 on 2.1.333, after it changed the global settings once), so the
 * app never sends them. Shapes: fixtures effort-picker.txt and model-picker.txt.
 */
object Pickers {
    val EFFORTS = LaunchSpec.EFFORTS

    data class ModelOption(val label: String, val detail: String, val current: Boolean)

    /**
     * 2026-12-02: least to most capable, by Claude Code's own descriptions (Haiku 「Fastest for quick answers」 ·
     * Sonnet 「routine tasks」 · Opus 「everyday, complex tasks」 · Fable 「hardest and longest-running」) — the picker
     * itself lists Sonnet, Fable, Opus, Haiku. Names it does not know keep their place after these.
     */
    val CAPABILITY = LaunchSpec.MODELS

    fun byCapability(options: List<ModelOption>): List<ModelOption> =
        options.sortedBy { o -> CAPABILITY.indexOf(o.label.lowercase().substringBefore(' ')).let { if (it < 0) CAPABILITY.size else it } }
    /** [effort]: the picker's own effort line (「◐ Medium effort (default)」) — the session's current effort. */
    data class ModelMenu(val options: List<ModelOption>, val cursor: Int, val effort: String? = null)

    /** Where the effort picker's ▲ stands, as an index into [EFFORTS]; null when no effort picker is on screen. */
    fun effortCursor(screen: String): Int? {
        val lines = screen.lines()
        val caret = lines.indexOfLast { '▲' in it && it.trim().startsWith("─") }.takeIf { it >= 0 } ?: return null
        val labels = lines.getOrNull(caret + 1) ?: return null
        val centers = EFFORTS.map { e -> Regex("(?<![a-z])$e(?![a-z])").find(labels)?.range?.let { (it.first + it.last) / 2 } ?: return null }
        val col = lines[caret].indexOf('▲')
        return centers.indices.minBy { kotlin.math.abs(centers[it] - col) }
    }

    private val EFFORT_LINE = Regex("""^\s*\S\s+(\w+) effort\b""")
    private val OPTION = Regex("""^\s*(❯)?\s*(\d)\.\s+(.+?)\s{2,}(\S.*)$""")

    /** The model picker's list with the cursor; null when it is not on screen. */
    fun modelMenu(screen: String): ModelMenu? {
        val lines = screen.lines()
        val top = lines.indexOfLast { it.trim() == "Select model" }.takeIf { it >= 0 } ?: return null
        val rows = lines.drop(top + 1).mapNotNull { OPTION.find(it) }
        if (rows.isEmpty()) return null
        val options = rows.map { m ->
            val label = m.groupValues[3].trim()
            ModelOption(label.removeSuffix("✔").trim(), m.groupValues[4].trim(), label.endsWith("✔"))
        }
        val cursor = rows.indexOfFirst { it.groupValues[1].isNotEmpty() }.takeIf { it >= 0 } ?: return null
        val effort = lines.drop(top + 1).firstNotNullOfOrNull { EFFORT_LINE.find(it) }?.groupValues?.get(1)?.lowercase()?.takeIf { it in EFFORTS }
        return ModelMenu(options, cursor, effort)
    }

    /** Arrow presses from [from] to [to] along a row (back/forward keys), then `s` = this session only. */
    fun moves(from: Int, to: Int, back: String, forward: String): List<String> =
        List(kotlin.math.abs(to - from)) { if (to < from) back else forward } + "s"

    /**
     * 「Switch model?」 — after `s`, Claude Code asks once more when the conversation is cached for the current model
     * (the whole history is read again: slower, more tokens). The warning's words, or null when it is not on screen.
     * Its footer: 「Enter to confirm · Esc to cancel」; Esc goes back to the picker (measured 2026-12-03, 2.1.333).
     */
    fun switchConfirm(screen: String): String? {
        val lines = screen.lines().map { it.trim() }
        val at = lines.indexOfLast { it == "Switch model?" }
        if (at < 0) return null
        val tail = lines.drop(at + 1)
        val choice = Regex("""^(❯\s*)?\d\.\s""")
        if (tail.none { choice.containsMatchIn(it) && "Yes" in it }) return null
        return tail.takeWhile { !choice.containsMatchIn(it) }.filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** How many times the screen says the effort was set to [level] for this session — compared before and after. */
    fun effortConfirmations(screen: String, level: String) = screen.split("Set effort level to $level (this session only)").size - 1

    /** Likewise for a model, by the words Claude Code prints: 「Set model to Sonnet 5.5 for this session only」. */
    fun modelConfirmations(screen: String, label: String) =
        Regex("""Set model to ${Regex.escape(label)}[^\n]* for this session only""").findAll(screen).count()
}
