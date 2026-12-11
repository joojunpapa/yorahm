package com.yorahm.core.hc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Real picker screens from a dummy session (Claude Code 2.1.333, 2026-12-01). */
class PickersTest {
    private fun screen(name: String) = javaClass.getResource("/hc/screens/$name.txt")!!.readText()

    @Test
    fun `effort picker - the caret stands on medium`() {
        assertEquals(Pickers.EFFORTS.indexOf("medium"), Pickers.effortCursor(screen("effort-picker")))
    }

    @Test
    fun `model picker - five choices, the cursor on the current one`() {
        val menu = Pickers.modelMenu(screen("model-picker"))!!
        assertEquals(listOf("Default (recommended)", "Sonnet", "Fable", "Opus", "Haiku"), menu.options.map { it.label })
        assertEquals(1, menu.cursor)
        assertEquals(listOf(false, true, false, false, false), menu.options.map { it.current })
        assertEquals("medium", menu.effort)
    }

    @Test
    fun `moves end with s, never Enter`() {
        assertEquals(listOf("right", "right", "s"), Pickers.moves(1, 3, "left", "right"))
        assertEquals(listOf("up", "up", "up", "s"), Pickers.moves(4, 1, "up", "down"))
        assertEquals(listOf("s"), Pickers.moves(2, 2, "up", "down"))
    }

    @Test
    fun `confirmations are counted, so an old line does not pass for a new one`() {
        val s = screen("effort-picker")
        assertEquals(1, Pickers.modelConfirmations(s, "Sonnet"))
        assertEquals(0, Pickers.effortConfirmations(s, "medium"))
        assertEquals(1, Pickers.effortConfirmations("  ⎿  Set effort level to medium (this session only): Balanced", "medium"))
        assertEquals(0, Pickers.effortConfirmations("  ⎿  Set effort level to high (saved as your default for new sessions)", "high"))
    }

    @Test
    fun `no picker on screen - nothing to press`() {
        assertNull(Pickers.effortCursor("❯ \n  Sonnet 5.5 (medium)"))
        assertNull(Pickers.modelMenu("❯ 1. 첫째\n  2. 둘째"))
    }

    @Test
    fun `models listed least to most capable, unknown ones after (2026-12-02)`() {
        fun o(label: String) = Pickers.ModelOption(label, "", false)
        assertEquals(listOf("Haiku", "Sonnet", "Opus", "Fable", "Mythos"),
            Pickers.byCapability(listOf(o("Sonnet"), o("Fable"), o("Opus"), o("Mythos"), o("Haiku"))).map { it.label })
    }

    @Test
    fun `switch model warning - seen with its words, not seen on the picker or a plain prompt (2026-12-03)`() {
        val screen = javaClass.getResource("/hc/screens/model-switch-confirm.txt")!!.readText()
        assertEquals(
            "Your next response will be slower and use more tokens This conversation is cached for the current model. Switching to Sonnet 5.5 means the full history gets re-read.",
            Pickers.switchConfirm(screen),
        )
        assertNull(Pickers.switchConfirm(javaClass.getResource("/hc/screens/model-picker.txt")!!.readText()))
        assertNull(Pickers.switchConfirm("● Switch model? 라고 물었어\n❯ "))
    }
}
