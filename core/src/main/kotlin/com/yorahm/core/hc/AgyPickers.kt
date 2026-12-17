package com.yorahm.core.hc

/**
 * Parses Antigravity CLI (agy) interactive `/model` and `/effort` picker screens (D240).
 * Measured from agy 1.5.32 TUI:
 *   Switch Model -> model list with `>` cursor and `(current)` marker, plus an Effort slider.
 *   Set Effort   -> Effort slider with level names underneath.
 * Slider stops: `◉` = the chosen level, `●` = a level below it (drawn filled), `○` = a level above it.
 */
object AgyPickers {
    data class ModelMenu(
        val options: List<Option>,
        val cursor: Int,
        val efforts: List<String>,
        val effortCursor: Int?,
    ) {
        data class Option(val label: String, val current: Boolean)
    }

    data class EffortMenu(val levels: List<String>, val cursor: Int)

    private val modelFooter = Regex("""Keyboard:.*enter Select.*esc Go Back""")
    private val stops = setOf('◉', '●', '○')
    private val effortWord = Regex("""^(none|low|medium|high|xhigh|max)$""")

    fun modelMenu(screen: String): ModelMenu? {
        val lines = screen.lines().map { it.trimEnd() }
        val head = lines.indexOfLast { it.trim() == "Switch Model" }
        if (head < 0) return null
        val tail = lines.drop(head + 1)
        if (tail.none { modelFooter.containsMatchIn(it) }) return null
        val options = mutableListOf<ModelMenu.Option>()
        var cursor = -1
        var sliderIdx = -1
        for ((idx, raw) in tail.withIndex()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("Search:") || trimmed.all { it == '─' }) continue
            if (trimmed.startsWith("Effort") && trimmed.any { it in stops }) {
                sliderIdx = idx
                break
            }
            if (trimmed.startsWith("Keyboard:")) break
            val isCursor = trimmed.startsWith(">") || trimmed.startsWith("›")
            val cleaned = trimmed.removePrefix(">").removePrefix("›").trim()
            val isCurrent = cleaned.endsWith("(current)")
            val label = cleaned.removeSuffix("(current)").trim()
            if (label.isNotEmpty()) {
                if (isCursor) cursor = options.size
                options += ModelMenu.Option(label, isCurrent)
            }
        }
        if (options.isEmpty() || cursor < 0) return null
        val effort = if (sliderIdx >= 0) parseSlider(tail.drop(sliderIdx)) else null
        return ModelMenu(options, cursor, effort?.levels.orEmpty(), effort?.cursor)
    }

    fun effortMenu(screen: String): EffortMenu? {
        val lines = screen.lines().map { it.trimEnd() }
        val head = lines.indexOfLast { it.trim() == "Set Effort" }
        if (head < 0) return null
        val tail = lines.drop(head + 1)
        if (tail.none { modelFooter.containsMatchIn(it) }) return null
        val sliderIdx = tail.indexOfFirst { line -> line.any { it in stops } }
        if (sliderIdx < 0) return null
        return parseSlider(tail.drop(sliderIdx))
    }

    private fun parseSlider(lines: List<String>): EffortMenu? {
        val dotsLine = lines.firstOrNull { line -> line.any { it in stops } } ?: return null
        // 2026-12-17: agy 1.5.32 draws the levels below the chosen one as `●`; counting only `◉`/`○` left one stop
        // short of the level names, and the effort row was dropped.
        val dots = dotsLine.filter { it in stops }
        val cursor = dots.indexOf('◉')
        if (cursor < 0) return null
        val wordsLine = lines.drop(1).firstOrNull { line ->
            val words = line.trim().split(Regex("\\s+"))
            words.size == dots.length && words.all { effortWord.matches(it) }
        } ?: return null
        val levels = wordsLine.trim().split(Regex("\\s+"))
        return EffortMenu(levels, cursor)
    }

    /**
     * What is typed in agy's input box: the line between its two rules (`────`), without the `>` prompt. Null when
     * the box is not where it should be (a picker in its place). Below the box may hang a command list (`> /model …`),
     * so the last `>` line is not the box.
     */
    fun inputLine(screen: String): String? {
        val lines = screen.lines().map { it.trimEnd() }
        val rules = lines.indices.filter { i -> lines[i].length >= 10 && lines[i].all { it == '─' } }
        if (rules.size < 2) return null
        val (top, bottom) = rules[rules.size - 2] to rules.last()
        if (bottom - top != 2) return null
        val box = lines[top + 1].trim()
        return if (box.startsWith(">")) box.removePrefix(">").trim() else null
    }

    /** Arrow keys to move from [from] to [to], followed by `enter` (agy applies globally, D240). */
    fun moves(from: Int, to: Int, back: String, forward: String): List<String> =
        List(kotlin.math.abs(to - from)) { if (to < from) back else forward } + "enter"
}
