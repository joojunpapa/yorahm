package com.yorahm.core.hc

import com.yorahm.core.hc.QuestionScreen.Choice

/**
 * An approval dialog answered by its own choices (D253): a plan, whose first choice is 「Yes, and use auto mode」 (2.1.337
 * to 2.1.355), and a permission whose first choice is no plain 「Yes」 (a workflow: 「Yes, run it」). [text] = what stands
 * over the choices, without the rules; [more] = the terminal shows only a part of a long plan, [cut] = only a part of
 * another request. [other] = 「Tell Claude what
 * to change」, answered in the person's own words like a question's row (D173).
 */
data class ApprovalScreen(val text: String, val choices: List<Choice>, val other: Choice? = null, val more: Boolean = false, val cut: Boolean = false) {
    /**
     * Whether it is the one that hc's line [what] is about, 「Bash: touch a.txt」, or can be. Claude Code reports a request before it draws it, so the one
     * before may still stand there. A file is named in full in that line and from the session's folder on the terminal.
     */
    fun isFor(what: String): Boolean {
        val (told, shown) = bare(what.substringAfter(": ")) to bare(text)
        return told in shown || told.startsWith("/") && told.substringAfterLast('/') in shown
    }

    /** It asks for a yes, and says no as well. */
    val asks get() = choices.first().label.startsWith("Yes") && choices.last().label.startsWith("No")

    companion object {
        /** Without blanks, since a terminal wraps lines wherever they end, and the edge that 2.1.358 draws beside a command. */
        private fun bare(text: String) = text.lowercase().filterNot { it.isWhitespace() || it == '│' }

        /** Under the choices, where the terminal has no room for all that stands over them (2.1.358). */
        private val CUT = Regex("^ *↑ \\d+ more lines? *$")

        private const val CHANGE = "Tell Claude what to change"

        /** At the right edge of a plan's first or last line, where it goes on beyond the terminal: its words end before that. */
        private val EDGE = Regex(" {2,}[↑↓]$")

        private val RULE = Regex("^ *─+$")

        /** Around a plan or a command. Under a plan it has the arrow while only a blank line is still beyond the terminal. */
        private val DOTS = Regex("^ *╌+( [↑↓])?$")

        /**
         * null = no such dialog, or none the app has buttons for: it waits behind unsent words (2.1.352 and later), has
         * choices without numbers (entering plan mode), a short terminal hides some of them, or someone's words stand in
         * the row for changes — [plan]: a plan always has that row, which tells it from a menu (/model) opened over it at the
         * terminal. A permission hangs from another rule than menus do.
         */
        fun parse(screen: String, plan: Boolean): ApprovalScreen? {
            val part = DialogPart.of(screen)
            if (!plan && part.rule == '▔') return null
            val rows = DialogRows.lowest(part.lines)
            if (rows.none { it.cursor } || rows.any { it.edge }) return null
            val own = rows.lastOrNull { it.label.startsWith(CHANGE) }
            if (plan != (own != null)) return null
            val head = part.lines.take(rows.first().line)
            // Over 「Would you like to proceed?」 stands a rule of its own: the plan is what is above it.
            val shown = head.take(maxOf(head.indexOfLast(RULE::matches), 0)).withIndex().filter { it.value.isNotBlank() }
            val cut = listOfNotNull(shown.firstOrNull(), shown.lastOrNull()).filter { EDGE.containsMatchIn(it.value) }.map { it.index }.takeIf { plan }.orEmpty()
            val words = head.mapIndexed { i, l -> if (i in cut) l.replace(EDGE, "") else l }.filterNot { RULE.matches(it) || DOTS.matches(it) }
            return ApprovalScreen(
                squeezed(words), (rows - setOfNotNull(own)).map { Choice(it.number.toString(), it.label, it.detail) },
                own?.let { Choice(it.number.toString(), it.label) }, cut.isNotEmpty(), part.lines.any(CUT::matches),
            )
        }

        /** Without the common indent and with one blank line at most between paragraphs. */
        private fun squeezed(lines: List<String>): String {
            val indent = lines.filter { it.isNotBlank() }.minOfOrNull { l -> l.indexOfFirst { !it.isWhitespace() } } ?: 0
            return lines.joinToString("\n") { it.drop(indent) }.replace(Regex("\n{3,}"), "\n\n").trim('\n')
        }
    }
}
