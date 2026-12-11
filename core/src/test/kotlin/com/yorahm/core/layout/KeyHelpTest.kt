package com.yorahm.core.layout

import com.yorahm.core.input.SendKey
import com.yorahm.core.layout.KeyLabel.What
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** D152: the shortcut list and the menu's keys come from the key tables, so they cannot drift from what the keys do. */
class KeyHelpTest {
    private val rows = KeyHelp.sections().flatMap { it.rows }

    private fun keysOf(what: What, side: Side? = null) = rows.single { it.label == KeyLabel(what, side) }.keys

    @Test
    fun `every key in the desk table is in the list, ranges read as 1~9`() {
        Keymap.chords.forEach { (chord, command) ->
            val row = rows.single { it.label == KeyHelp.label(command) }
            val shown = KeyHelp.shown(chord)
            val range = shown.substringBeforeLast('+') + "+1~9"
            assertTrue(shown in row.keys.split(" · ") || range in row.keys.split(" · "), "$chord → ${row.keys}")
        }
    }

    @Test
    fun `the list as read`() {
        assertEquals(KeyGroup.entries, KeyHelp.sections().map { it.group })
        assertEquals("Ctrl+Tab · Ctrl+Shift+]", keysOf(What.NEXT_TAB))
        assertEquals("Alt+1~9", keysOf(What.TAB_AT))
        assertEquals("Ctrl+Shift+E", keysOf(What.SPLIT, Side.RIGHT))
        assertEquals("Alt+H", keysOf(What.FOCUS, Side.LEFT))
        assertEquals("→ · ↓", keysOf(What.PICK_NEXT))
        assertEquals("Ctrl+/", keysOf(What.SHOW_KEYS))
        assertEquals("Ctrl+Shift+=", keysOf(What.EVEN_SIZES))
        assertEquals("1~9", keysOf(What.PLACE_AT_NUMBER))
    }

    @Test
    fun `the input box rows say what the Enter rule does`() {
        SendKey.HARDWARE.forEach { (chord, sends) ->
            assertEquals(sends, SendKey.sends(false, "Shift+" in chord, "Ctrl+" in chord, false, false), chord)
        }
        assertEquals("Enter · Ctrl+Enter", keysOf(What.SEND))
        assertEquals("Shift+Enter", keysOf(What.NEW_LINE))
    }

    @Test
    fun `a menu item or hint shows its command's keys as the list does`() {
        assertEquals("Ctrl+Shift+E", KeyHelp.keysOf(Command.SplitPane(Side.RIGHT)))
        assertEquals("Ctrl+Shift+Enter", KeyHelp.keysOf(Command.Zoom))
        assertEquals("Ctrl+1~9", KeyHelp.keysOf(Command.Workspace(2)))
        assertEquals(null, KeyHelp.keysOf(Command.SplitPane(Side.LEFT)))
    }
}
