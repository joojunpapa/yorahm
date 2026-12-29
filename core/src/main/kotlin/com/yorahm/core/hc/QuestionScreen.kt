package com.yorahm.core.hc

/**
 * Claude Code's question dialog (AskUserQuestion) as it stands on the terminal screen (`hc read`). The screen is the
 * only full source while it is open: the call is written to the transcript only once answered, and hc's message
 * carries the first question alone (measured 2026-12-01, Claude Code 2.1.333). Two layouts (D252): up to 2.1.337
 * 「 ☐ Color」 over the question and 「Chat about this」 under a rule of its own; by 2.1.352 「  Ask · Color」, everything
 * two columns in, no chat row. Shapes: test resources hc/screens and hc/dialogs.
 */
sealed interface QuestionScreen {
    /**
     * One question of the dialog; [tabs] is empty when it asks only one. A tap = that choice's [Choice.key].
     * D173: [other] = 「Type something」, the row for an answer in the person's own words; [chat] = 「Chat about this」
     * under the rule (no answer — Claude asks what to clarify), null where the screen lacks it.
     */
    data class Ask(
        val tabs: List<Tab>, val text: String, val choices: List<Choice>, val other: Choice, val chat: Choice? = null,
    ) : QuestionScreen

    /** The last step of a several-question dialog: the picked answers, then Submit / Cancel. */
    data class Review(val answers: List<Pair<String, String>>, val choices: List<Choice>) : QuestionScreen

    /** Several answers at once: the key pad only. */
    data object Unsupported : QuestionScreen

    data class Tab(val name: String, val answered: Boolean)

    /** [detail] = the description line(s) Claude Code draws under the choice; null when there are none or they repeat the label. */
    data class Choice(val key: String, val label: String, val detail: String? = null)

    companion object {
        /**
         * The hints under a menu, the same pattern as MENU_FOOTER in claude_box.py (a core test compares them). "Esc to
         * <anything>": /help closes with 「Esc to close」, others say exit or go back (2026-12-02, 2.1.334); 2.1.352
         * writes them in small letters. 「esc to interrupt」 is the working line, not a menu — any 「esc to i…」, because
         * a narrow terminal cuts it to 「esc to inter…」. Two are views that have the keys instead of the conversation:
         * the list of agents (「enter to return」, 「open」), and the transcript (ctrl+o, 「Showing detailed transcript」).
         */
        internal const val MENU_FOOTER = "[Ee]sc to (?!i)[a-z]|[Ee]nter to (select|confirm|save|submit|return|open)" +
            "|to use this session only|Showing detailed"
        private val FOOTER = Regex(MENU_FOOTER)

        private val CHECKBOX = Regex("""^\[[ x✔✓■]]\s""")

        /** A long question is drawn as a quote: each wrapped line starts with a bar (2026-12-03). */
        private val QUOTE_BAR = Regex("""^[│┃▎▌|]\s?""")

        /** 「  Ask · Color」 for one question, 「  Ask  Color ✔   Copies   Submit」 for several. */
        private val ASK = Regex("""^ {2}Ask( · | {2})\S""")

        /**
         * A Claude Code menu or dialog is waiting for keys (D104): its hints are among the last lines of the screen — read
         * as one, a narrow terminal wraps them (「… · Esc to」, 「cancel」), and never out of the input box, where a suggested
         * prompt can say 「esc to close」. A menu taller than the terminal has lost them (/config at 45 columns), but not the
         * 「▔▔▔」 rule it hangs from. Seen on question dialogs, several-answer questions and the /model·/effort pickers.
         */
        fun menuOnScreen(screen: String): Boolean {
            val lines = screen.split('\n').map { it.trimEnd() }
            val box = DrawnLine.inputBox(lines)
            val last = lines.indices.filter { lines[it].isNotBlank() }.takeLast(4).filterNot { box != null && it in box }
            return FOOTER.containsMatchIn(last.joinToString(" ") { lines[it].trim() }) || (box == null && lines.any(DrawnLine::menu))
        }

        /**
         * D127: the open menu's or dialog's own lines, to show above the key pad — what stands under the rule it hangs from;
         * without one the screen's last [TAIL] lines. Trailing spaces dropped.
         */
        fun menuText(screen: String): String {
            val part = DialogPart.of(screen)
            val lines = if (part.rule != null) part.lines else screen.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }.takeLast(TAIL)
            return lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n")
        }

        private const val TAIL = 25

        /** A menu that moves sideways (/help's tabs, the effort slider): the key pad then offers ← → too (D119 D). */
        fun arrowsOnScreen(screen: String): Boolean =
            screen.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(4).any { "←/→" in it || "← →" in it }

        /**
         * null = no question dialog on screen, or one that is not understood: no row for own words, where someone at the
         * terminal has typed into it; previews beside the choices, where a number only moves the cursor (2.1.337); a
         * terminal so short that it hides some of the choices.
         */
        fun parse(screen: String): QuestionScreen? {
            val lines = DialogPart.of(screen).lines
            val top = header(lines) ?: return null
            val asks = ASK.containsMatchIn(lines[top])
            val bar = lines.drop(top).takeWhile { it.isNotBlank() } // several lines on a narrow terminal
            val body = lines.drop(top + bar.size)
            val rows = DialogRows.lowest(body)
            if (rows.any { CHECKBOX.containsMatchIn(it.label) }) return Unsupported
            if (rows.any { it.edge }) return null
            val choices = rows.map { r -> Choice(r.number.toString(), r.label, r.detail.takeIf { it != r.label }) }
            val tabs = if (asks) askTabs(bar) else boxTabs(bar)
            val own = choices.indexOfLast { it.label.startsWith(OTHER) }
            if (own < 0) {
                if (choices.firstOrNull()?.label != SUBMIT) return null
                return Review(answers(body.take(rows.first().line), if (asks) tabs else emptyList()), choices)
            }
            // Every line up to the first choice: the terminal wraps a long question (2026-12-03: only its first line
            // showed, cut mid-sentence). Wrapping breaks at spaces, so the lines join with one.
            val text = body.take(rows.first().line).map { it.trim().replace(QUOTE_BAR, "").trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            // Matched by its words, not its place: a key under the rule that meant something else would answer for the person.
            val chat = choices.drop(own + 1).firstOrNull { it.label.startsWith(CHAT) }
            return Ask(if (tabs.size > 1) tabs else emptyList(), text, choices.take(own), choices[own], chat).takeIf { text.isNotEmpty() && own > 0 }
        }

        private const val OTHER = "Type something"
        private const val CHAT = "Chat about this"
        private const val SUBMIT = "Submit answers"
        private const val PLANNING = "  Planning: "

        /** The dialog's tab line, the first in it. In plan mode the plan's path stands over it (2.1.352). */
        private fun header(lines: List<String>): Int? {
            fun wordsFrom(i: Int) = (i until lines.size).firstOrNull { lines[it].isNotBlank() }
            var at = wordsFrom(0) ?: return null
            if (lines[at].startsWith(PLANNING)) at = (at until lines.size).firstOrNull { lines[it].isBlank() }?.let(::wordsFrom) ?: return null
            return at.takeIf { isTabs(lines[it]) }
        }

        private fun isTabs(line: String) =
            line.startsWith("←") || line.trimStart().let { it.startsWith("☐ ") || it.startsWith("☒ ") } || ASK.containsMatchIn(line)

        /** 「←  ☒ Color  ☐ Copies  ✔ Submit  →」, by its marks: at 45 columns only one space parts some of them. */
        private fun boxTabs(bar: List<String>): List<Tab> =
            Regex("([☐☒])([^☐☒✔→]*)").findAll(bar.first()).map { Tab(it.groupValues[2].trim(), it.groupValues[1] == "☒") }.toList()

        /** 「  Ask  Color ✔   Copies   Submit」; one question 「  Ask · Color」 has no tabs. */
        private fun askTabs(bar: List<String>): List<Tab> {
            val words = bar.joinToString("   ") { it.trim() }.removePrefix("Ask")
            if (words.startsWith(" · ")) return emptyList()
            return words.trim().split(Regex(" {2,}")).dropLast(1).map { Tab(it.removeSuffix("✔").trim(), it.endsWith("✔")) }
        }

        /** 「● question」 and 「→ answer」 up to 2.1.337; since then 「Color:   Blue」, by the names in [tabs]. Both wrap. */
        private fun answers(lines: List<String>, tabs: List<Tab>): List<Pair<String, String>> {
            val out = mutableListOf<Pair<String, String>>()
            for (line in lines.map { it.trim() }.filter { it.isNotEmpty() }) {
                val tab = tabs.firstOrNull { line.startsWith("${it.name}:") }?.name
                if (line.startsWith("● ")) out += line.removePrefix("● ") to ""
                else if (tab != null) out += tab to line.removePrefix("$tab:").trim()
                else out.removeLastOrNull()?.let { (question, answer) ->
                    out += when {
                        line.startsWith("→ ") -> question to line.removePrefix("→ ")
                        answer.isEmpty() -> "$question $line" to ""
                        else -> question to "$answer $line"
                    }
                }
            }
            return out
        }
    }
}
