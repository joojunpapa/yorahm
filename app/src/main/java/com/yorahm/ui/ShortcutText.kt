package com.yorahm.ui

import androidx.annotation.StringRes
import com.yorahm.R
import com.yorahm.core.layout.KeyGroup
import com.yorahm.core.layout.KeyLabel
import com.yorahm.core.layout.KeyLabel.What
import com.yorahm.core.layout.Side

/** D161: the words for a row of the shortcut list (D152); core says only what the row does. */
@StringRes
fun shortcutLabel(label: KeyLabel): Int = when (label.what) {
    What.NEW_TAB -> R.string.new_tab
    What.SPLIT -> sided(label, R.string.shortcut_split_left, R.string.shortcut_split_right, R.string.shortcut_split_up, R.string.shortcut_split_down)
    What.NEW_GROUP -> sided(label, R.string.shortcut_group_left, R.string.shortcut_group_right, R.string.shortcut_group_up, R.string.shortcut_group_down)
    What.FOCUS -> sided(label, R.string.shortcut_focus_left, R.string.shortcut_focus_right, R.string.shortcut_focus_up, R.string.shortcut_focus_down)
    What.CLOSE_PANE -> R.string.shortcut_close_pane
    What.ZOOM -> R.string.shortcut_zoom
    What.EVEN_SIZES -> R.string.shortcut_even_sizes
    What.NEXT_TAB -> R.string.shortcut_next_tab
    What.PREVIOUS_TAB -> R.string.shortcut_previous_tab
    What.TAB_AT -> R.string.shortcut_tab_at
    What.WORKSPACE -> R.string.shortcut_workspace
    What.SHOW_KEYS -> R.string.shortcut_show_keys
    What.SEND -> R.string.send
    What.NEW_LINE -> R.string.shortcut_new_line
    What.PLACE_AT_NUMBER -> R.string.shortcut_place_at_number
    What.PICK_CLOSE -> R.string.close
    What.PICK_CHOOSE -> R.string.shortcut_pick_choose
    What.PICK_PREVIOUS -> R.string.shortcut_pick_previous
    What.PICK_NEXT -> R.string.shortcut_pick_next
}

@StringRes
fun shortcutGroup(group: KeyGroup): Int = when (group) {
    KeyGroup.TABS -> R.string.shortcuts_tabs
    KeyGroup.PANES -> R.string.shortcuts_panes
    KeyGroup.MOVE_BETWEEN -> R.string.shortcuts_move_between
    KeyGroup.WORKSPACES -> R.string.shortcuts_workspaces
    KeyGroup.INPUT -> R.string.shortcuts_input
    KeyGroup.PLACING -> R.string.shortcuts_placing
    KeyGroup.THIS_LIST -> R.string.shortcuts_this_list
}

// Each side its own string: Korean joins a side with a different ending (오른쪽으로 · 위로), so a word slot won't do.
private fun sided(label: KeyLabel, left: Int, right: Int, up: Int, down: Int): Int = when (checkNotNull(label.side) { "${label.what} without a side" }) {
    Side.LEFT -> left
    Side.RIGHT -> right
    Side.UP -> up
    Side.DOWN -> down
}
