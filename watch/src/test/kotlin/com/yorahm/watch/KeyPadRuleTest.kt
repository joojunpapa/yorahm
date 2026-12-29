package com.yorahm.watch

import com.yorahm.core.hc.AgentScreen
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
    private val plan = Prompt.Plan(4)

    // The bottom of a question dialog (Claude Code 2.1.337) — the same footer a /model picker has.
    private val questionScreen = "  3. Type something.\n────────────────────\n  4. Chat about this\n\nEnter to select · ↑/↓ to navigate · Esc to cancel"

    @Test
    fun `keys only for a menu with no buttons of its own (D104)`() {
        assertFalse(KeyPadRule.needed(DisplayState.BLOCKED, question, menuOpen = true))
        assertFalse(KeyPadRule.needed(DisplayState.BLOCKED, permission, menuOpen = true))
        assertFalse(KeyPadRule.needed(DisplayState.BLOCKED, plan, menuOpen = true)) // its card has them where it needs them
        assertTrue(KeyPadRule.needed(DisplayState.BLOCKED, Prompt.Other(4, "trust", null), menuOpen = false))
        assertTrue(KeyPadRule.needed(DisplayState.IDLE, null, menuOpen = true)) // a / command's picker
        assertFalse(KeyPadRule.needed(DisplayState.WORKING, null, menuOpen = false))
    }

    @Test
    fun `no keys where none can go to the session (D264)`() {
        for (state in listOf(DisplayState.BLOCKED, DisplayState.IDLE, null)) for (open in listOf(true, false)) for (prompt in listOf(null, question, Prompt.Other(4, "trust", null)))
            assertFalse(KeyPadRule.needed(state, prompt, menuOpen = open, can = false), "$state $prompt $open")
    }

    @Test
    fun `what works can be stopped where keys go in, and nothing else can (D264)`() {
        for (state in DisplayState.entries + null) {
            assertEquals(state == DisplayState.WORKING, KeyPadRule.stops(state, can = true), "$state")
            assertFalse(KeyPadRule.stops(state, can = false), "$state")
        }
    }

    @Test
    fun `a question's own footer is not kept as a menu, so answering it shows no keys (D173 flash)`() {
        val read = Menu.of(questionScreen)
        assertTrue(read.open, "the footer does read as a menu — the cause of the flash")
        for ((before, after) in listOf(question to question, question to null, null to question, permission to null, plan to null)) {
            assertFalse(KeyPadRule.kept(read, before, after).open, "read with $before → $after")
        }
        // Answered: the session works, nothing waits — and no menu was kept from the dialog.
        val menu = KeyPadRule.kept(read, question, question)
        assertFalse(KeyPadRule.needed(DisplayState.WORKING, null, menu.open))
    }

    @Test
    fun `what Codex or Antigravity shows is taken as their machine reads it (D257)`() {
        val text = "─".repeat(40) + "\nSwitch Model\n" + "─".repeat(40) + "\n> Gemini 4 Neon\nKeyboard: ↑/↓ Navigate  enter Select  esc Go Back"
        val open = Menu.of(AgentScreen(text, ID, menu = true))
        assertEquals(Menu(open = true, sideways = true, text, ID), open, "their rules cut nothing off, their hints decide nothing here")
        // The conversation has the keys: no pad, and no key for a dialog that is not there.
        assertEquals(Menu(open = false, sideways = true), Menu.of(AgentScreen("", ID, menu = false)))
        // A request takes its card, not the pad; one of which a part may be missing the pad, and a note.
        val request = Prompt.Request(4, ID, Prompt.Request.Act.RUN, "touch a.txt", "/home/user/demo", "May I?")
        val card = Menu.of(AgentScreen(text, ID, menu = false, request = request))
        assertEquals(false to request, card.open to card.request)
        val hidden = Menu.of(AgentScreen(text, ID, menu = true, hidden = true))
        assertEquals(listOf(true, null, true), listOf(hidden.open, hidden.request, hidden.hidden))
        assertTrue(KeyPadRule.needed(DisplayState.BLOCKED, hidden.request, hidden.open))
        assertFalse(KeyPadRule.needed(DisplayState.BLOCKED, card.request, card.open))
        // Behind the app's own model window none of it is kept.
        assertEquals(Menu(open = false, sideways = true), KeyPadRule.kept(hidden, null, null, appPickingAfter = true))
    }

    @Test
    fun `waiting with neither a request nor a menu to be seen is not drawn yet (D257)`() {
        val none = Menu(open = false, sideways = true)
        assertTrue(KeyPadRule.undrawn(DisplayState.BLOCKED, none))
        assertFalse(KeyPadRule.undrawn(DisplayState.WORKING, none))
        assertFalse(KeyPadRule.undrawn(DisplayState.BLOCKED, none.copy(open = true)))
        assertFalse(KeyPadRule.undrawn(DisplayState.BLOCKED, none.copy(request = Prompt.Request(4, ID, Prompt.Request.Act.RUN, "ls"))))
    }

    @Test
    fun `a picker read with no dialog shown is kept`() {
        val read = Menu.of("  low  medium  high\n  ←/→ to adjust · s to use this session only · Enter to save · Esc to cancel")
        assertTrue(read.open && Menu.of("  Settings\n  ↓ to navigate · ↑ to switch tabs · esc to go back").open) // small letters since 2.1.352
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

    private companion object {
        const val ID = "0123456789abcdef.fedcba9876543210"
    }
}
