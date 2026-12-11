package com.yorahm.core.hc

/**
 * Claude Code's question dialog (AskUserQuestion) as it stands on the terminal screen (`hc read`). The screen is the
 * only full source while it is open: the call is written to the transcript only once answered, and hc's message
 * carries the first question alone (measured 2026-12-01, Claude Code 2.1.333). Shapes: fixtures in core test
 * resources hc/screens — one question, several (with a tab bar and a final review step), several answers at once.
 */
sealed interface QuestionScreen {
    /**
     * One question of the dialog; [tabs] is empty when it asks only one. A tap = that choice's [Choice.key].
     * D173: [other] = the key of 「Type something」 (an answer in the person's own words), [chat] = the key of
     * 「Chat about this」 under the rule (no answer — Claude asks what to clarify); null when the screen lacks them.
     */
    data class Ask(
        val tabs: List<Tab>, val text: String, val choices: List<Choice>, val other: String? = null, val chat: String? = null,
    ) : QuestionScreen

    /** The last step of a several-question dialog: the picked answers, then Submit / Cancel. */
    data class Review(val answers: List<Pair<String, String>>, val choices: List<Choice>) : QuestionScreen

    /** Several answers at once, or a shape this parser does not know: the key pad only. */
    data object Unsupported : QuestionScreen

    data class Tab(val name: String, val answered: Boolean)

    /** [detail] = the description line(s) Claude Code draws under the choice; null when there are none or they repeat the label. */
    data class Choice(val key: String, val label: String, val detail: String? = null)

    companion object {
        private val OPTION = Regex("""^\s*(?:❯\s*)?(\d)\.\s+(.*?)\s*$""")
        private val CHECKBOX = Regex("""^\[[ x✔✓■]]\s""")

        /** A long question is drawn as a quote: each wrapped line starts with a bar (2026-12-03). */
        private val QUOTE_BAR = Regex("""^[│┃▎▌|]\s?""")

        // "Esc to <anything>": /help closes with 「Esc to close」, others say exit or go back (2026-12-02, 2.1.334).
        // Capital E only — the spinner's 「esc to interrupt」 while working is not a menu.
        private val MENU_FOOTER = Regex("Esc to [a-z]|Enter to (select|confirm|save|submit)|to use this session only")

        /**
         * A Claude Code menu or dialog is waiting for keys (D104): its footer line is among the last lines of the
         * screen. Seen on question dialogs, several-answer questions and the /model·/effort pickers (fixtures).
         */
        fun menuOnScreen(screen: String): Boolean =
            screen.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(4).any { MENU_FOOTER.containsMatchIn(it) }

        /**
         * D127: the open menu's own lines, to show above the key pad — Claude Code draws a menu under a 「▔▔▔」 rule
         * (/help, /model, /effort, /resume…); without one, the screen's last [TAIL] lines. Trailing spaces dropped.
         */
        fun menuText(screen: String): String {
            val lines = screen.lines().map { it.trimEnd() }
            val top = lines.indexOfLast { l -> l.length >= 20 && l.all { it == '▔' } }
            val part = if (top >= 0) lines.drop(top + 1) else lines.filter { it.isNotEmpty() }.takeLast(TAIL)
            return part.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n")
        }

        private const val TAIL = 25

        /** A menu that moves sideways (/help's tabs, the effort slider): the key pad then offers ← → too (D119 D). */
        fun arrowsOnScreen(screen: String): Boolean =
            screen.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(4).any { "←/→" in it || "← →" in it }

        /** null = no question dialog on screen. */
        fun parse(screen: String): QuestionScreen? {
            val lines = screen.lines().map { it.trimEnd() }
            // The dialog starts after the last rule that is followed by its tab line (「←  ☐ A  ✔ Submit  →」 or 「 ☐ A」).
            val top = lines.indices.lastOrNull { i -> isRule(lines[i]) && lines.drop(i + 1).firstOrNull { it.isNotBlank() }?.let(::isTabs) == true }
                ?: return null
            val body = lines.drop(top + 1)
            val tabs = tabs(body.first { it.isNotBlank() })
            if (body.any { it.trim() == "Review your answers" }) {
                val answers = body.zipWithNext().filter { (q, a) -> q.trimStart().startsWith("● ") && a.trimStart().startsWith("→ ") }
                    .map { (q, a) -> q.trimStart().removePrefix("● ") to a.trimStart().removePrefix("→ ") }
                return Review(answers, choices(body)).takeIf { it.choices.isNotEmpty() } ?: Unsupported
            }
            val afterTabs = body.dropWhile { it.isBlank() }.drop(1)
            // Every line up to the first choice: the terminal wraps a long question (2026-12-03: only its first line
            // showed, cut mid-sentence). Wrapping breaks at spaces, so the lines join with one.
            val question = afterTabs.takeWhile { !isRule(it) && OPTION.find(it) == null }
                .map { it.trim().replace(QUOTE_BAR, "").trim() }.filter { it.isNotEmpty() }
            if (question.isEmpty()) return Unsupported
            val text = question.joinToString(" ")
            val choices = choices(afterTabs.takeWhile { !isRule(it) })
            if (choices.isEmpty() || choices.any { CHECKBOX.containsMatchIn(it.label) }) return Unsupported
            val (other, picks) = choices.partition { it.label.startsWith(OTHER) }
            // Matched by its words, not its place: a key under the rule that meant something else would answer for the person.
            val chat = choices(afterTabs.dropWhile { !isRule(it) }).firstOrNull { it.label.startsWith(CHAT) }?.key
            return Ask(if (tabs.size > 1) tabs else emptyList(), text, picks, other.firstOrNull()?.key, chat)
        }

        private const val OTHER = "Type something"
        private const val CHAT = "Chat about this"

        private fun isRule(line: String) = line.length >= 20 && line.all { it == '─' }

        private fun isTabs(line: String) = line.startsWith("←") || line.trimStart().let { it.startsWith("☐ ") || it.startsWith("☒ ") }

        private fun tabs(line: String): List<Tab> =
            line.removePrefix("←").removeSuffix("→").split(Regex("\\s{2,}")).map { it.trim() }
                .filter { it.startsWith("☐ ") || it.startsWith("☒ ") }
                .map { Tab(it.drop(2), it.startsWith("☒")) }

        /** Each numbered line, with the indented lines under it as its detail (up to the next number). */
        private fun choices(lines: List<String>): List<Choice> {
            val out = mutableListOf<Choice>()
            val detail = mutableListOf<String>()
            fun close() {
                val last = out.removeLastOrNull() ?: return
                val words = detail.joinToString(" ").takeIf { it.isNotEmpty() && it != last.label }
                out += last.copy(detail = words)
                detail.clear()
            }
            for (line in lines) {
                val m = OPTION.find(line)
                if (m != null) { close(); out += Choice(m.groupValues[1], m.groupValues[2]) }
                // indented under the number; the footer and the review's answers are not
                else if (out.isNotEmpty() && line.isNotBlank() && line.startsWith("   ")) detail += line.trim()
            }
            close()
            return out
        }
    }
}
