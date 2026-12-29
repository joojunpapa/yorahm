package com.yorahm.core.hc

import com.yorahm.core.hc.SlashCommands.Route
import kotlin.test.Test
import kotlin.test.assertEquals

class SlashCommandsTest {
    @Test
    fun `routes - pickers to buttons, account commands blocked, bare ones as keys, the rest sent (D103·D119)`() {
        assertEquals(Route.Picker, SlashCommands.route("/model"))
        assertEquals(Route.Picker, SlashCommands.route(" /effort high"))
        // Ultracode saves nothing, so it goes as it was typed. The levels do, and keep to the buttons.
        for (line in listOf("/effort ultracode", "/effort ultracode on", " /effort ultracode off ")) assertEquals(Route.Send, SlashCommands.route(line), line)
        for (line in listOf("/effort", "/effort max", "/effort\tmax", "/effort\nmax", "/effort ultracode max", "/effort ultracodes on", "/model ultracode on")) assertEquals(Route.Picker, SlashCommands.route(line), line)
        assertEquals(Route.Blocked("logout"), SlashCommands.route("/logout"))
        assertEquals(Route.Blocked("login"), SlashCommands.route("/LOGIN now"))
        assertEquals(Route.Keys, SlashCommands.route("/clear"))
        assertEquals(Route.Keys, SlashCommands.route("/add-dir"))
        assertEquals(Route.Send, SlashCommands.route("/compact keep the plan"))
        assertEquals(Route.Send, SlashCommands.route("/caveman:caveman"))
        assertEquals(Route.Send, SlashCommands.route("hello /clear"))
    }

    @Test
    fun `the key pad offers sideways keys only when the menu moves sideways`() {
        assertEquals(true, QuestionScreen.arrowsOnScreen("  For more help: …\n  ←/→ to switch · Esc to close"))
        assertEquals(false, QuestionScreen.arrowsOnScreen("Enter to select · ↑/↓ to navigate · Esc to cancel"))
    }

    @Test
    fun `the open menu's lines - from its top rule down, else the screen's tail (D127)`() {
        val help = "  old answer\n❯ /model\n  ⎿  Kept model\n" + "▔".repeat(60) + "\n  Help  General   Commands\n\n  Shortcuts   \n  ←/→ to switch · Esc to close\n\n"
        assertEquals("  Help  General   Commands\n\n  Shortcuts\n  ←/→ to switch · Esc to close", QuestionScreen.menuText(help))
        val noRule = (1..40).joinToString("\n") { "line $it" }
        assertEquals((16..40).joinToString("\n") { "line $it" }, QuestionScreen.menuText(noRule))
    }
}
