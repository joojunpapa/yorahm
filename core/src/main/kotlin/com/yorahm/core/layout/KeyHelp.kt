package com.yorahm.core.layout

import com.yorahm.core.input.SendKey

/**
 * What a row of the list does, without words: the app words it in the person's language (D161). Rows with an equal
 * label share a line — every tab number is one 「tab 1~9」 row, both next-tab keys one 「next tab」 row.
 */
data class KeyLabel(val what: What, val side: Side? = null) {
    enum class What {
        NEW_TAB, SPLIT, NEW_GROUP, FOCUS, CLOSE_PANE, ZOOM, EVEN_SIZES, NEXT_TAB, PREVIOUS_TAB, TAB_AT, WORKSPACE, SHOW_KEYS,
        SEND, NEW_LINE, PLACE_AT_NUMBER, PICK_CLOSE, PICK_CHOOSE, PICK_PREVIOUS, PICK_NEXT,
    }
}

/** The list's sections, in the order it shows them. */
enum class KeyGroup { TABS, PANES, MOVE_BETWEEN, WORKSPACES, INPUT, PLACING, THIS_LIST }

data class KeyRow(val label: KeyLabel, val keys: String)

data class KeySection(val group: KeyGroup, val rows: List<KeyRow>)

/**
 * D152: the shortcuts as the person reads them — the list the desk shows and the keys beside its menu items — made
 * from [Keymap], [Keymap.picker] and [SendKey], so a key changed there is changed here; nothing is written twice.
 */
object KeyHelp {
    fun label(c: Command): KeyLabel = when (c) {
        Command.NewTab -> KeyLabel(KeyLabel.What.NEW_TAB)
        is Command.SplitPane -> KeyLabel(KeyLabel.What.SPLIT, c.side)
        is Command.SplitGroup -> KeyLabel(KeyLabel.What.NEW_GROUP, c.side)
        is Command.Focus -> KeyLabel(KeyLabel.What.FOCUS, c.side)
        Command.ClosePane -> KeyLabel(KeyLabel.What.CLOSE_PANE)
        Command.Zoom -> KeyLabel(KeyLabel.What.ZOOM)
        Command.EvenSizes -> KeyLabel(KeyLabel.What.EVEN_SIZES)
        is Command.CycleTab -> KeyLabel(if (c.delta > 0) KeyLabel.What.NEXT_TAB else KeyLabel.What.PREVIOUS_TAB)
        is Command.TabAt -> KeyLabel(KeyLabel.What.TAB_AT)
        is Command.Workspace -> KeyLabel(KeyLabel.What.WORKSPACE)
        Command.ShowKeys -> KeyLabel(KeyLabel.What.SHOW_KEYS)
    }

    /** The keys for [c] as its row in the list reads them — for a menu item or a hint that does the same. */
    fun keysOf(c: Command): String? = Keymap.chords.filterValues { label(it) == label(c) }.keys.toList().takeIf { it.isNotEmpty() }?.let(::keys)

    fun sections(): List<KeySection> {
        val desk = Keymap.chords.entries.groupBy({ groupOf(it.value) }, { it })
        val fromTable = desk.map { (group, entries) ->
            KeySection(group, entries.groupBy({ label(it.value) }, { it.key }).map { (label, chords) -> KeyRow(label, keys(chords)) })
        }
        val send = SendKey.HARDWARE.groupBy({ (_, sends) -> KeyLabel(if (sends) KeyLabel.What.SEND else KeyLabel.What.NEW_LINE) }, { it.first })
        val input = KeySection(KeyGroup.INPUT, send.map { (label, chords) -> KeyRow(label, keys(chords)) })
        val picker = Keymap.picker.entries.groupBy({ pickerLabel(it.value) }, { it.key }).map { (label, chords) -> KeyRow(label, keys(chords)) }
        val placing = KeySection(KeyGroup.PLACING, listOf(KeyRow(KeyLabel(KeyLabel.What.PLACE_AT_NUMBER), "1~${Keymap.PICKER_DIGITS}")) + picker)
        return (fromTable + input + placing).sortedBy { it.group.ordinal }
    }

    /** `Ctrl+Shift+RIGHT_BRACKET` → `Ctrl+Shift+]`. */
    fun shown(chord: String): String = chord.split('+').joinToString("+") { NAMES[it] ?: it }

    /** Several keys for one thing, joined; a run of digits from 1 under one modifier reads as `Alt+1~9`. */
    private fun keys(chords: List<String>): String {
        val (digits, rest) = chords.partition { it.substringAfterLast('+').toIntOrNull() != null && '+' in it }
        val runs = digits.groupBy { it.substringBeforeLast('+') }.map { (mods, run) ->
            val ns = run.map { it.substringAfterLast('+').toInt() }.sorted()
            if (ns == (1..ns.size).toList() && ns.size > 2) "${shown(mods)}+1~${ns.size}" else run.joinToString(" · ", transform = ::shown)
        }
        return (rest.map(::shown) + runs).joinToString(" · ")
    }

    private fun groupOf(c: Command): KeyGroup = when (c) {
        Command.NewTab, is Command.CycleTab, is Command.TabAt -> KeyGroup.TABS
        is Command.SplitPane, is Command.SplitGroup, Command.Zoom, Command.EvenSizes, Command.ClosePane -> KeyGroup.PANES
        is Command.Focus -> KeyGroup.MOVE_BETWEEN
        is Command.Workspace -> KeyGroup.WORKSPACES
        Command.ShowKeys -> KeyGroup.THIS_LIST
    }

    private fun pickerLabel(k: PickerKey) = KeyLabel(
        when (k) {
            PickerKey.CANCEL -> KeyLabel.What.PICK_CLOSE
            PickerKey.CHOOSE -> KeyLabel.What.PICK_CHOOSE
            PickerKey.PREVIOUS -> KeyLabel.What.PICK_PREVIOUS
            PickerKey.NEXT -> KeyLabel.What.PICK_NEXT
        },
    )

    private val NAMES = mapOf(
        "TAB" to "Tab", "ENTER" to "Enter", "ESCAPE" to "Esc", "SLASH" to "/", "EQUALS" to "=",
        "RIGHT_BRACKET" to "]", "LEFT_BRACKET" to "[",
        "DPAD_LEFT" to "←", "DPAD_RIGHT" to "→", "DPAD_UP" to "↑", "DPAD_DOWN" to "↓",
    )
}
