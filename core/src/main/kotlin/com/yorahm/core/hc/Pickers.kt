package com.yorahm.core.hc

/**
 * Claude Code's /effort and /model pickers as they stand on the terminal screen (D103). The app moves the cursor with
 * arrow keys and confirms with `s` — 「use this session only」. Enter, or `/effort <level>`, also saves the value as
 * the default for every new session (measured 2026-12-01 on 2.1.333, after it changed the global settings once), so the
 * app never sends them. Shapes: fixtures effort-picker.txt, model-picker.txt and, of narrow terminals, pickers.txt.
 */
object Pickers {
    val EFFORTS = LaunchSpec.EFFORTS

    data class ModelOption(val label: String, val detail: String, val current: Boolean) {
        /**
         * 「Sonnet 5.5 · Efficient…」 → Sonnet 5.5, the words Claude Code prints when the model changes. The default's row reads like that too,
         * or 「Use the default model (currently Opus 5.6) · …」: that goes by the account.
         */
        val shownAs: String get() = named(detail.substringBefore(" ·").trim())
    }

    private val CURRENTLY = Regex("""\(currently ?(.+)\)$""")
    private fun named(detail: String) = CURRENTLY.find(detail)?.groupValues?.get(1) ?: detail

    /**
     * 2026-12-02: least to most capable, by Claude Code's own descriptions (Haiku 「Fastest for quick answers」 ·
     * Sonnet 「routine tasks」 · Opus 「everyday, complex tasks」 · Fable 「hardest and longest-running」) — the picker
     * itself lists Sonnet, Fable, Opus, Haiku. Names it does not know keep their place after these.
     */
    val CAPABILITY = LaunchSpec.MODELS

    fun byCapability(options: List<ModelOption>): List<ModelOption> =
        options.sortedBy { o -> CAPABILITY.indexOf(o.label.lowercase().substringBefore(' ')).let { if (it < 0) CAPABILITY.size else it } }
    /**
     * [effort]: the picker's own effort line (「◐ Medium effort (default)」) — the session's current effort. [ultracode]: whether that line goes on
     * with 「· Ultracode on (/effort)」; where it is off the line says nothing of it. Null: that line is not to be seen to its end.
     */
    data class ModelMenu(val options: List<ModelOption>, val cursor: Int, val effort: String? = null, val ultracode: Boolean? = null) {
        /** The ones to choose from. 「Default」 is one of the others once more, under a name that does not say which. */
        val offered: List<ModelOption> get() = byCapability(options.filterNot { it.label.startsWith("Default") })

        /** The model in use, as [ModelOption.shownAs] has it. With the default in use only 「Default」 is ticked. */
        val running: String? get() {
            val ticked = options.firstOrNull { it.current } ?: return null
            // Compared without blanks: a narrow terminal breaks that row anywhere, 「(cu」 and 「rrently Opus 5.6)」 at 30 columns.
            fun tight(text: String) = text.filterNot(Char::isWhitespace)
            val name = named(tight(ticked.detail.substringBefore(" ·")))
            return offered.firstOrNull { tight(it.shownAs) == name }?.shownAs ?: ticked.shownAs
        }
    }

    /**
     * Where the effort picker stands, as an index into [EFFORTS]: under its ▲. At 45 columns or less it shows that one alone, with an arrow
     * to each side that has another: 「low ›」 · 「‹ medium ›」 · 「‹ max」. Null when no effort picker is on screen.
     */
    fun effortCursor(screen: String): Int? {
        val lines = screen.lines()
        val caret = lines.indexOfLast { '▲' in it && it.trim().startsWith("─") }
        if (caret < 0) {
            val title = window(lines, "Effort") ?: return null
            val level = lines.drop(title).firstNotNullOfOrNull { ONE_EFFORT.matchEntire(it.trim()) } ?: return null
            return EFFORTS.indexOf(level.groupValues[1] + level.groupValues[2]).takeIf { it >= 0 }
        }
        val labels = lines.getOrNull(caret + 1) ?: return null
        val centers = EFFORTS.map { e -> Regex("(?<![a-z])$e(?![a-z])").find(labels)?.range?.let { (it.first + it.last) / 2 } ?: return null }
        val col = lines[caret].indexOf('▲')
        return centers.indices.minBy { kotlin.math.abs(centers[it] - col) }
    }

    /**
     * The line with the [title] of an open window, which stands right under the window's edge (2.1.336 to 2.1.357, in both of Claude Code's
     * ways to draw), or first of all where a low terminal has no more room. The words alone can as well be somebody's in the talk, with another
     * menu under them: the keys would go there. What stands at the foot does not tell it, 12 rows have no room for that.
     */
    private fun window(lines: List<String>, title: String): Int? =
        lines.indices.lastOrNull { lines[it].trim() == title && (it == 0 || EDGE.matches(lines[it - 1].trim())) }

    private val EDGE = Regex("▔+|─+")
    private val ONE_EFFORT = Regex("""‹ +(\w+)(?: +›)?|(\w+) +›""")
    private val EFFORT_LINE = Regex("""^\s*\S\s+(\w+) effort\b""")

    /** At 50 columns or less the tick stands apart, in a column of its own. */
    private val OPTION = Regex("""^\s*(❯)?\s*\d+\.\s+(.+?)(\s+✔)?(?:\s{2,}(\S.*))?$""")

    /** The model picker's list with the cursor; null when it is not on screen. */
    fun modelMenu(screen: String): ModelMenu? {
        val lines = screen.lines()
        val top = window(lines, "Select model") ?: return null
        val options = mutableListOf<ModelOption>()
        var cursor: Int? = null
        // Where the last row's label begins, and what is said of the model.
        var labelAt = 0
        var detailAt = 0
        for (line in lines.drop(top + 1)) {
            val row = OPTION.find(line)
            if (row != null) {
                val (at, label, tick, detail) = row.destructured
                if (at.isNotEmpty()) cursor = options.size
                labelAt = row.groups[2]!!.range.first
                detailAt = line.length - detail.length
                options += ModelOption(label.trim(), detail.trim(), tick.isNotEmpty())
            } else if (options.isNotEmpty()) {
                // The rest of a row that the terminal is too narrow for, each half in its own column. What begins further left is under the list.
                if (line.length - line.trimStart().length < labelAt || line.isBlank()) break
                options[options.lastIndex] = options.last().run { copy(label = "$label ${line.take(detailAt).trim()}".trim(), detail = "$detail ${line.drop(detailAt).trim()}".trim()) }
            }
        }
        val effort = lines.drop(top + 1).firstNotNullOfOrNull { EFFORT_LINE.find(it) }?.groupValues?.get(1)?.lowercase()?.takeIf { it in EFFORTS }
        // A narrow terminal breaks the line anywhere, down to the blank one under it.
        val rest = lines.drop(top + 1).dropWhile { !EFFORT_LINE.containsMatchIn(it) }
        val said = rest.takeWhile { it.isNotBlank() }.joinToString("") { it.filterNot(Char::isWhitespace) }
        return ModelMenu(options, cursor ?: return null, effort, when {
            said.endsWith("·Ultracodeon(/effort)") -> true
            said.endsWith("toadjust") && rest.any { it.isBlank() } -> false
            else -> null
        })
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

    /**
     * What Claude Code has printed of a change, on one screen: how often, and whether it is the last thing that stands there. Compared with the
     * screen before the change ([since]): an old line does not pass for a new one.
     */
    data class Told(val times: Int, val last: Boolean) {
        /** An old line can scroll away in the moment that the new one comes: then there are no more of them than before. */
        fun since(before: Told) = times > before.times || last && !before.last
    }

    /** [change] = the beginning of the line that says so. A narrow terminal wraps it. */
    private fun told(screen: String, change: Regex): Told {
        val printed = screen.split('⎿').map { it.replace(Regex("""\s+"""), " ").trim() }
        return Told(printed.sumOf { change.findAll(it).count() }, change.matchesAt(printed.last(), 0))
    }

    /** Of an effort: 「Set effort level to low (this session only): …」. */
    fun effortTold(screen: String, level: String) = told(screen, Regex("""Set effort level to ${Regex.escape(level)} \(this session only\)"""))

    /** Of a model, by the words Claude Code prints: 「Set model to Sonnet 5.5 for this session only」. */
    fun modelTold(screen: String, label: String) = told(screen, Regex("""Set model to ${Regex.escape(label)}(?:(?!Set model to).)* for this session only"""))
}
