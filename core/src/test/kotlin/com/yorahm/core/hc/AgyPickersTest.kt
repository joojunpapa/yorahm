package com.yorahm.core.hc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AgyPickersTest {
    private val modelScreen = """
Switch Model

  Search:
          ────────────────────

  Gemini 4 Neon
> Gemini 4 Carbon   (current)
  Gemini 4 Hydrogen
  Orchestrator
  Claude Opus 5.5
  Claude Sonnet 5.5

  Effort  ◂        ◉──────────────○──────────────○        ▸
                  low          medium          high
            Faster responses, lighter reasoning — great for simpler tasks

Keyboard: ↑/↓ Navigate  ←/→ Effort  enter Select  esc Go Back
    """.trimIndent()

    private val effortScreen = """
Set Effort

  ◂        ○──────────────◉──────────────○──────────────○        ▸
          low          medium          high          xhigh

Keyboard: ←/→ Effort  enter Select  esc Go Back
    """.trimIndent()

    @Test
    fun `parses Switch Model screen with cursor, current marker and effort slider (D240)`() {
        val menu = assertNotNull(AgyPickers.modelMenu(modelScreen))
        assertEquals(6, menu.options.size)
        assertEquals(1, menu.cursor)
        assertEquals("Gemini 4 Carbon", menu.options[1].label)
        assertEquals(true, menu.options[1].current)
        assertEquals(false, menu.options[0].current)
        assertEquals(listOf("low", "medium", "high"), menu.efforts)
        assertEquals(0, menu.effortCursor)
        assertEquals(listOf("up", "enter"), AgyPickers.moves(menu.cursor, 0, "up", "down"))
        assertEquals(listOf("down", "down", "enter"), AgyPickers.moves(menu.cursor, 3, "up", "down"))
    }

    @Test
    fun `parses Set Effort screen and computes horizontal moves (D240)`() {
        val menu = assertNotNull(AgyPickers.effortMenu(effortScreen))
        assertEquals(listOf("low", "medium", "high", "xhigh"), menu.levels)
        assertEquals(1, menu.cursor)
        assertEquals(listOf("right", "right", "enter"), AgyPickers.moves(menu.cursor, 3, "left", "right"))
        assertEquals(listOf("left", "enter"), AgyPickers.moves(menu.cursor, 0, "left", "right"))
    }

    // Measured 2026-12-17 from agy 1.5.32 (a throwaway session, opened and closed with esc): levels below the chosen
    // one are drawn `●`, the slider line is `━` up to the chosen level.
    private val measuredModelScreen = """
Switch Model

  Search:
          ────────────────────

> Gemini 4 Neon     (current)
  Gemini 4 Carbon
  Gemini 4 Hydrogen
  Orchestrator
  Claude Opus 5.5
  Claude Sonnet 5.5

  Effort  ◂      ●━━━━━━━━━━◉──────────○──────────○      ▸
                low      medium      high       xhigh
            Balanced speed and reasoning quality for most tasks

Keyboard: ↑/↓ Navigate  ←/→ Effort  enter Select  esc Go Back
    """.trimIndent()

    private val measuredEffortScreen = """
Set Effort

  ◂      ●━━━━━━━━━━◉──────────○──────────○      ▸
        low      medium      high       xhigh
    Balanced speed and reasoning quality for most tasks  (current)

Keyboard: ←/→ Effort  enter Select  esc Go Back
    """.trimIndent()

    @Test
    fun `measured screens - a filled stop below the chosen level still counts (D240)`() {
        val model = assertNotNull(AgyPickers.modelMenu(measuredModelScreen))
        assertEquals(listOf("low", "medium", "high", "xhigh"), model.efforts)
        assertEquals(1, model.effortCursor)
        assertEquals(0, model.cursor)
        assertEquals(true, model.options[0].current)
        val effort = assertNotNull(AgyPickers.effortMenu(measuredEffortScreen))
        assertEquals(listOf("low", "medium", "high", "xhigh"), effort.levels)
        assertEquals(1, effort.cursor)
        assertEquals(listOf("right", "enter"), AgyPickers.moves(effort.cursor, 2, "left", "right"))
    }

    @Test
    fun `the input box - empty, a half-typed command with its list below, or not there (D240)`() {
        val rule = "─".repeat(40)
        val idle = listOf("> /model", "  ⎿  Exited /model command", rule, ">", rule, "? for shortcuts").joinToString("\n")
        assertEquals("", AgyPickers.inputLine(idle))
        // As on the phone 2026-12-17: `/mode` left in the box, agy's command list under it.
        val half = listOf("  ⎿  Exited /model command", rule, "> /mode", rule,
            "> /model  Set a model, or run a single prompt on another model", "  ↑/↓ Navigate · enter Select · tab Complete", "esc to cancel").joinToString("\n")
        assertEquals("/mode", AgyPickers.inputLine(half))
        assertNull(AgyPickers.inputLine(measuredModelScreen))
    }

    @Test
    fun `returns null when expected footer or heading is missing`() {
        assertNull(AgyPickers.modelMenu("> Gemini 4 Neon"))
        assertNull(AgyPickers.effortMenu("Set Effort\nno footer"))
    }
}
