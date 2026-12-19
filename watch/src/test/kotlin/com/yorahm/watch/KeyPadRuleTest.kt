package com.yorahm.watch

import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyPadRuleTest {
    private val question = Prompt.Question(4, "Pick a fruit")
    private val permission = Prompt.Permission(4, "Bash(ls)")

    // The bottom of a question dialog (Claude Code 2.1.337) — the same footer a /model picker has.
    private val questionScreen = "  3. Type something.\n────────────────────\n  4. Chat about this\n\nEnter to select · ↑/↓ to navigate · Esc to cancel"

    @Test
    fun `keys only for a menu with no buttons of its own (D104)`() {
        assertFalse(KeyPadRule.needed(DisplayState.BLOCKED, question, menuOpen = true))
        assertFalse(KeyPadRule.needed(DisplayState.BLOCKED, permission, menuOpen = true))
        assertTrue(KeyPadRule.needed(DisplayState.BLOCKED, Prompt.Other(4, "trust", null), menuOpen = false))
        assertTrue(KeyPadRule.needed(DisplayState.IDLE, null, menuOpen = true)) // a / command's picker
        assertFalse(KeyPadRule.needed(DisplayState.WORKING, null, menuOpen = false))
    }

    @Test
    fun `a question's own footer is not kept as a menu, so answering it shows no keys (D173 flash)`() {
        val read = Menu.of(questionScreen)
        assertTrue(read.open, "the footer does read as a menu — the cause of the flash")
        for ((before, after) in listOf(question to question, question to null, null to question, permission to null)) {
            assertFalse(KeyPadRule.kept(read, before, after).open, "read with $before → $after")
        }
        // Answered: the session works, nothing waits — and no menu was kept from the dialog.
        val menu = KeyPadRule.kept(read, question, question)
        assertFalse(KeyPadRule.needed(DisplayState.WORKING, null, menu.open))
    }

    @Test
    fun `a picker read with no dialog shown is kept`() {
        val read = Menu.of("  low  medium  high\n  ←/→ to adjust · s to use this session only · Enter to save · Esc to cancel")
        assertEquals(read, KeyPadRule.kept(read, null, null))
        assertTrue(KeyPadRule.kept(read, Prompt.Other(4, "trust", null), null).open)
    }

    @Test
    fun `an app-driven model picker is not kept as a terminal menu (D240)`() {
        val agySwitchModel = Menu(
            open = true,
            sideways = true,
            text = "Switch Model\n> Gemini 4 Carbon\nKeyboard: ↑/↓ Navigate · ←/→ Effort · enter Select · esc Go Back",
        )
        assertFalse(KeyPadRule.kept(agySwitchModel, null, null, appPickingBefore = true, appPickingAfter = false).open)
        assertFalse(KeyPadRule.kept(agySwitchModel, null, null, appPickingBefore = false, appPickingAfter = true).open)
        assertFalse(KeyPadRule.kept(agySwitchModel, null, null, appPickingBefore = true, appPickingAfter = true).open)
        assertTrue(KeyPadRule.kept(agySwitchModel, null, null, appPickingBefore = false, appPickingAfter = false).open)
    }
}
