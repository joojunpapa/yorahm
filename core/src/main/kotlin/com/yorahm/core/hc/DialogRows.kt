package com.yorahm.core.hc

/**
 * One numbered row of a Claude Code dialog as it stands on the screen: 「❯ 1. Red」. [detail] = the lines indented
 * under it, joined; [line] = where it stands, [cursor] = ❯ is on it — on no row while the dialog does not take keys;
 * [edge] = an arrow stands there instead (「↓ 2. Blue」): a terminal too short for the list hides the rows beyond.
 */
internal data class DialogRow(val line: Int, val number: Int, val label: String, val cursor: Boolean, val edge: Boolean, val detail: String?)

/**
 * The lines Claude Code draws from edge to edge. [box]: over and under its input box — over it a named session has its
 * name in it — and over a dialog. [menu]: 「▔▔▔」 over a menu or a plan; a passing note can stand in it (「▔▔▔ ctrl+y to
 * paste … ▔」).
 */
internal object DrawnLine {
    private val BOX = Regex("^─{3}.*─$")
    private val MENU = Regex("^▔{3}.*▔$")

    fun box(line: String) = BOX.matches(line)
    fun menu(line: String) = MENU.matches(line)

    /** Of a message with more lines than the input box has: how many stand above those that show. The ❯ does too, then. */
    private val MORE_ABOVE = Regex("─ ↑ [0-9]+ more ─")

    /**
     * Claude Code's input box, its upper to its lower rule: ❯, in shell mode !, right under a rule and another rule below.
     * Null where a dialog, a menu or another view has taken its place.
     */
    fun inputBox(lines: List<String>): IntRange? = (lines.lastIndex downTo 1).firstNotNullOfOrNull { i ->
        if (!box(lines[i - 1]) || lines[i].firstOrNull() !in MARKS && !MORE_ABOVE.containsMatchIn(lines[i - 1])) null
        else (i + 1..lines.lastIndex).firstOrNull { box(lines[it]) }?.let { i - 1..it }
    }

    private val MARKS = listOf<Char?>('❯', '!')
}

/**
 * The dialog or menu that has the keys: what stands under the lowest rule, without the input box that unsent words keep
 * under a dialog. Over that rule the person's own message can be a numbered list, drawn just like a dialog's rows.
 * [rule] = the character it hangs from; null where the terminal is too short to show the rule (then every line) or the
 * input box is all there is (then none). claude_screen.py cuts the same (dialog_part), a core test runs both over the same screens.
 */
internal class DialogPart private constructor(val rule: Char?, val lines: List<String>) {
    companion object {
        /** Up to 2.1.337 a rule parts the last row of a question from the others. Without a number beside previews. */
        private val PARTED_ROW = Regex("^[ \\u00a0❯]*([2-9]\\.[ \\u00a0]|Chat about this)")

        fun of(screen: String): DialogPart {
            val all = screen.split('\n').map { it.trimEnd() }
            val box = DrawnLine.inputBox(all)
            val lines = if (box == null) all else all.take(box.first)
            for (i in lines.indices.reversed()) {
                if (!DrawnLine.box(lines[i]) && !DrawnLine.menu(lines[i])) continue
                // Nothing under it: a named session's rule at the foot. (A plan scrolled down can begin with 「2. …」.)
                val under = lines.drop(i + 1).firstOrNull { it.isNotBlank() } ?: continue
                if (DrawnLine.menu(lines[i]) || !PARTED_ROW.containsMatchIn(under)) return DialogPart(lines[i][0], lines.drop(i + 1))
            }
            return DialogPart(null, if (box == null) lines else emptyList())
        }
    }
}

/**
 * Reads a dialog's numbered rows. claude_screen.py reads them again right before a key goes in (dialog_rows), so what counts as
 * a row has to be the same there.
 */
internal object DialogRows {
    private val ROW = Regex("""^([ \u00a0]*(?:[❯↑↓][ \u00a0]*)?)([0-9])\.[ \u00a0]+(.*)$""")

    /**
     * The list that stands lowest among [lines]: numbered from 1, each number under the one before in the same column.
     * 「1. …」 inside a plan, a question or a command stands higher or in another column, so it is never a choice.
     */
    fun lowest(lines: List<String>): List<DialogRow> {
        val lists = mutableListOf<Pair<Int, MutableList<DialogRow>>>()
        lines.forEachIndexed { i, line ->
            val (lead, digit, label) = ROW.find(line)?.destructured ?: return@forEachIndexed
            val row = DialogRow(i, digit.toInt(), label.trim(), '❯' in lead, '↑' in lead || '↓' in lead, detail(lines, i, lead.length))
            if (row.number == 1) lists += lead.length to mutableListOf(row)
            else lists.lastOrNull { (column, rows) -> column == lead.length && rows.last().number + 1 == row.number }?.second?.add(row)
        }
        return lists.map { it.second }.filter { it.size > 1 }.maxByOrNull { it.last().line }.orEmpty()
    }

    private fun detail(lines: List<String>, row: Int, column: Int): String? =
        lines.drop(row + 1).takeWhile { l -> l.indexOfFirst { !it.isWhitespace() } > column }
            .joinToString(" ") { it.trim() }.ifEmpty { null }
}
