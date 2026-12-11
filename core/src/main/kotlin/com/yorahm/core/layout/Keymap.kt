package com.yorahm.core.layout

/** What a desk key does (D132 → D138). */
sealed interface Command {
    data object NewTab : Command
    data class SplitPane(val side: Side) : Command
    data class SplitGroup(val side: Side) : Command
    data class Focus(val side: Side) : Command
    data object ClosePane : Command
    data object Zoom : Command

    /** D155: every divider back to equal sizes. */
    data object EvenSizes : Command
    data class CycleTab(val delta: Int) : Command
    data class TabAt(val n: Int) : Command
    data class Workspace(val n: Int) : Command

    /** The shortcut list (D152) — the desk opens it; nothing in the layout changes. */
    data object ShowKeys : Command
}

/** What a key does while the place picker is up (D132): plain keys are its own then. */
enum class PickerKey { CANCEL, CHOOSE, PREVIOUS, NEXT }

/**
 * The desk's shortcuts as one table, so a key is changed in one line. A chord = the held modifiers in the order
 * Ctrl, Shift, Alt, then Android's key name without `KEYCODE_` (T, ENTER, TAB, RIGHT_BRACKET, 1 …).
 */
object Keymap {
    val chords: Map<String, Command> = buildMap {
        put("Ctrl+Shift+T", Command.NewTab)
        put("Ctrl+Shift+E", Command.SplitPane(Side.RIGHT))
        put("Ctrl+Shift+O", Command.SplitPane(Side.DOWN))
        put("Ctrl+Alt+E", Command.SplitGroup(Side.RIGHT))
        put("Ctrl+Alt+O", Command.SplitGroup(Side.DOWN))
        put("Alt+H", Command.Focus(Side.LEFT))
        put("Alt+J", Command.Focus(Side.DOWN))
        put("Alt+K", Command.Focus(Side.UP))
        put("Alt+L", Command.Focus(Side.RIGHT))
        put("Ctrl+Shift+W", Command.ClosePane)
        put("Ctrl+Shift+ENTER", Command.Zoom)
        put("Ctrl+Shift+EQUALS", Command.EvenSizes)
        // Ctrl+Shift+] / [ for when DeX takes Ctrl+Tab for itself (D132).
        put("Ctrl+TAB", Command.CycleTab(1))
        put("Ctrl+Shift+TAB", Command.CycleTab(-1))
        put("Ctrl+Shift+RIGHT_BRACKET", Command.CycleTab(1))
        put("Ctrl+Shift+LEFT_BRACKET", Command.CycleTab(-1))
        for (n in 1..Workspaces.MAX) {
            put("Alt+$n", Command.TabAt(n))
            put("Ctrl+$n", Command.Workspace(n))
        }
        put("Ctrl+SLASH", Command.ShowKeys)
    }

    /** The place picker's keys; besides these a plain digit 1~[PICKER_DIGITS] places at that choice. */
    val picker: Map<String, PickerKey> = mapOf(
        "ESCAPE" to PickerKey.CANCEL,
        "ENTER" to PickerKey.CHOOSE,
        "DPAD_LEFT" to PickerKey.PREVIOUS,
        "DPAD_UP" to PickerKey.PREVIOUS,
        "DPAD_RIGHT" to PickerKey.NEXT,
        "DPAD_DOWN" to PickerKey.NEXT,
    )
    const val PICKER_DIGITS = 9

    fun run(ws: Workspaces, command: Command): Workspaces = when (command) {
        Command.NewTab -> ws.update { Layouts.newTab(it) }
        is Command.SplitPane -> ws.update { Layouts.splitPane(it, command.side) }
        is Command.SplitGroup -> ws.update { Layouts.splitGroup(it, command.side) }
        is Command.Focus -> ws.update { Layouts.moveFocus(it, command.side) }
        Command.ClosePane -> ws.update { Layouts.closePane(it, it.focusedPane) }
        Command.Zoom -> ws.update { Layouts.zoom(it) }
        Command.EvenSizes -> ws.update { Layouts.evenSizes(it) }
        is Command.CycleTab -> ws.update { Layouts.cycleTab(it, command.delta) }
        is Command.TabAt -> ws.update { Layouts.selectTabAt(it, command.n) }
        is Command.Workspace -> ws.switchTo(command.n)
        Command.ShowKeys -> ws
    }
}
