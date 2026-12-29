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
    fun `the pickers of later versions read the same (D252)`() {
        for ((s, t) in Dialogs.each("effort")) assertEquals(Pickers.EFFORTS.indexOf("medium"), Pickers.effortCursor(t), s)
        for ((s, t) in Dialogs.each("model")) {
            val menu = Pickers.modelMenu(t)!!
            assertEquals(listOf("Default (recommended)", "Opus", "Fable", "Sonnet", "Haiku"), menu.options.map { it.label }, s)
            assertEquals(Triple(0, true, "medium"), Triple(menu.cursor, menu.options[0].current, menu.effort), s)
        }
    }

    @Test
    fun `moves end with s, never Enter`() {
        assertEquals(listOf("right", "right", "s"), Pickers.moves(1, 3, "left", "right"))
        assertEquals(listOf("up", "up", "up", "s"), Pickers.moves(4, 1, "up", "down"))
        assertEquals(listOf("s"), Pickers.moves(2, 2, "up", "down"))
    }

    /** The pickers and what a change printed, of one old and one new version, in terminals of these widths (2026-12-24): 「=== <version>-<columns> <name>」. */
    private val narrow: Map<String, String> = screen("pickers").split(Regex("(?m)^=== ")).drop(1).associate { it.substringBefore('\n') to it.substringAfter('\n') }
    private val versions = mapOf("2.1.337" to listOf("Opus 5.5", "Sonnet 5.5"), "2.1.357" to listOf("Opus 5.6", "Sonnet 5.6"))

    @Test
    fun `the default in use - which model that is, by the name of the one among the others`() {
        for ((version, names) in versions) for (columns in listOf(120, 50, 45, 30)) {
            val menu = Pickers.modelMenu(narrow.getValue("$version-$columns model"))!!
            val at = "$version at $columns columns"
            assertEquals(listOf(true, false, false, false, false), menu.options.map { it.current }, "the tick of $at")
            assertEquals(names.first(), menu.running, at)
            assertEquals(listOf("Haiku" to "Haiku 5.5", "Sonnet" to names.last(), "Opus" to names.first(), "Fable" to "Fable 5.2"), menu.offered.map { it.label to it.shownAs }, at)
            assertEquals(0 to "medium", menu.cursor to menu.effort, at)
        }
        assertEquals("Sonnet 5.5", Pickers.modelMenu(screen("model-picker"))!!.running, "one that was picked")
        // Not offered: then by the default's own words. Without a tick nobody knows.
        val other = "  Select model\n\n  ❯ 1. Default ✔  Use the default model (currently Opus 5.4 (1M context)) · $4/$20 per Mtok\n    2. Opus     Opus 5.6 · For complex work"
        assertEquals("Opus 5.4 (1M context)", Pickers.modelMenu(other)!!.running)
        assertNull(Pickers.modelMenu(other.replace("✔", " "))!!.running)
    }

    @Test
    fun `a narrow terminal wraps the rows, and the model in use is found all the same`() {
        for ((version, names) in versions) for ((columns, picked) in listOf(45 to "Haiku 5.5", 30 to names.last())) {
            val menu = Pickers.modelMenu(narrow.getValue("$version-$columns model-picked"))!!
            assertEquals(picked to listOf(picked), menu.running to menu.options.filter { it.current }.map { it.shownAs }, "$version at $columns columns")
            assertEquals(menu.options.indexOfFirst { it.current }, menu.cursor)
        }
        // A low terminal shows some of the rows, and how many there are besides.
        val low = "  Select model\n\n    ↑ 2 more\n  ❯ 3. Fable                   Fable 5.2\n    ↓ 2 more\n\n  For your toughest challenges"
        assertEquals(listOf(Pickers.ModelOption("Fable", "Fable 5.2", false)), Pickers.modelMenu(low)!!.options)
    }

    @Test
    fun `at 45 columns the effort picker shows one level alone, with an arrow to where there are others`() {
        for (version in versions.keys) {
            for ((name, level) in listOf("effort" to "medium", "effort-low" to "low", "effort-max" to "max")) {
                assertEquals(level, Pickers.effortCursor(narrow.getValue("$version-45 $name"))?.let(Pickers.EFFORTS::get), "$version $name")
            }
            for (columns in listOf(50, 30)) assertEquals(1, Pickers.effortCursor(narrow.getValue("$version-$columns effort")), "$version at $columns columns")
        }
        assertNull(Pickers.effortCursor("  Effort\n\n     ‹ huge ›"), "a level that is not known")
        assertNull(Pickers.effortCursor("❯ medium ›\n  ‹ medium ›"), "no picker")
    }

    @Test
    fun `an old line about a change does not pass for a new one`() {
        val s = screen("effort-picker")
        assertEquals(Pickers.Told(1, true), Pickers.modelTold(s, "Sonnet"))
        assertEquals(0, Pickers.effortTold(s, "medium").times)
        assertEquals(1, Pickers.effortTold("  ⎿  Set effort level to medium (this session only): Balanced", "medium").times)
        assertEquals(0, Pickers.effortTold("  ⎿  Set effort level to high (saved as your default for new sessions)", "high").times)
        // Both in one terminal: one for this session is not one for all.
        val both = "  ⎿  Set model to Opus 5.6 and saved as your default for new sessions\n❯ /model\n  ⎿  Set model to Sonnet 5.6 for this session only"
        assertEquals(listOf(0, 1), listOf("Opus 5.6", "Sonnet 5.6").map { Pickers.modelTold(both, it).times })

        val old = Pickers.Told(1, true)
        assertEquals(listOf(false, true), listOf(Pickers.Told(1, true), Pickers.Told(2, true)).map { it.since(old) })
        // The old one has scrolled away as the new one came. Until 2026-12-24 that was 「No sign that it went through」.
        assertEquals(listOf(true, false), listOf(Pickers.Told(1, true), Pickers.Told(1, false)).map { it.since(Pickers.Told(1, false)) })
    }

    @Test
    fun `a line about a change is found where a narrow terminal wraps it`() {
        for (version in versions.keys) for (columns in listOf(45, 30)) {
            val screen = narrow.getValue("$version-$columns told")
            assertEquals(Pickers.Told(1, true), Pickers.effortTold(screen, "medium"), "$version at $columns columns")
            assertEquals(false, Pickers.effortTold(screen, "max").last)
        }
        assertEquals(Pickers.Told(1, true), Pickers.modelTold("❯ /model\n  ⎿  Set model to Haiku 5.5 for this session\n     only\n\n────\n❯ ", "Haiku 5.5"))
    }

    @Test
    fun `ultracode - on or off by the line under the models, wherever that is wrapped, and not known without the line (2026-12-29)`() {
        fun window(effort: String) = "▔▔▔▔\n  Select model\n\n  ❯ 1. Default  ✔  Use the default model (currently Opus 5.6)\n    2. Opus       Opus 5.6\n\n  $4/$20 per Mtok\n\n$effort\n\n  s to use this session only · enter to save"
        fun read(effort: String) = Pickers.modelMenu(window(effort))!!.ultracode
        for (on in listOf(
            "  ◐ Medium effort (default) ←/→ to adjust · Ultracode on (/effort)", "  ◐ Medium effort (default) ←/→ to adjust ·\n  Ultracode on (/effort)",
            "  ◐ Medium effort (default) ←/→ to adjust · Ultracode on\n  (/effort)", "  ◐ Medium effort\n  (default) ←/→ to adjust\n  · Ultracode\n  on (/effort)",
        )) assertEquals(true, read(on), on)
        assertEquals(false, read("  ◐ Medium effort (default) ←/→ to adjust"))
        for (cut in listOf("  s to use", "  ◐ Medium effort (default) ←/→ to adjust · Ultrac", "  ◐ Medium effort (default) ←/→ to adjust ·", "  ◐ Medium effort (def")) assertNull(read(cut), cut)
        // The last row of the screen: what stands in the next one is not to be seen.
        assertNull(Pickers.modelMenu(window("  ◐ Medium effort (default) ←/→ to adjust").substringBefore("\n\n  s to"))!!.ultracode)
        assertNull(Pickers.modelMenu("  Select model\n\n  ❯ 1. Default  ✔  Use the default model\n    2. Opus       Opus 5.6")!!.ultracode, "cut off by a low terminal")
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
    fun `the app offers each model once, by the name that Claude Code prints for it`() {
        val menu = Pickers.modelMenu(screen("model-picker"))!!
        assertEquals(listOf("Haiku" to "Haiku 5.5", "Sonnet" to "Sonnet 5.5", "Opus" to "Opus 5.5", "Fable" to "Fable 5.2"), menu.offered.map { it.label to it.shownAs })
        // The one in use can be the default, which is not one to choose.
        for ((s, t) in Dialogs.each("model")) {
            val later = Pickers.modelMenu(t)!!
            assertEquals(listOf("Haiku", "Sonnet", "Opus", "Fable"), later.offered.map { it.label }, s)
            assertEquals(emptyList(), later.offered.filter { it.current }, s)
        }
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

    @Test
    fun `a title in the talk with another menu under it is no picker - the keys would go there`() {
        val talk = "● I would open the window\n\n  Select model\n\n  and take the second.\n\n Which one?\n\n ❯ 1. Opus\n   2. Sonnet\n\n Enter to select · Esc to cancel"
        assertEquals(null, Pickers.modelMenu(talk))
        assertEquals(null, Pickers.effortCursor("● It says\n\n  Effort\n\n  ‹ medium ›\n\n ❯ 1. Yes\n   2. No\n\n Esc to cancel"))
    }

    @Test
    fun `a terminal of 12 rows has no room for the foot of the window, and it is found all the same`() {
        val (model, effort) = listOf("model", "effort").map { narrow.getValue("2.1.357-45x12 $it") }
        assertEquals(listOf(false, false), listOf(model, effort).map { "Esc" in it || "esc" in it })
        assertEquals("Default" to 0, Pickers.modelMenu(model)?.run { options.single().label.substringBefore(' ') to cursor })
        assertEquals("medium", Pickers.effortCursor(effort)?.let(Pickers.EFFORTS::get))
    }
}
