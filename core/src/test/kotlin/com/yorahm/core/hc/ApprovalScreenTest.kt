package com.yorahm.core.hc

import com.yorahm.core.hc.QuestionScreen.Choice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApprovalScreenTest {
    private fun plan(screen: String) = ApprovalScreen.parse(screen, plan = true)
    private fun permission(screen: String) = ApprovalScreen.parse(screen, plan = false)

    @Test
    fun `a plan - its real choices, and the row for changes takes words (D253)`() {
        for ((s, t) in Dialogs.each("plan") + Dialogs.each("plan-own-row") + Dialogs.each("plan-no-editor")) {
            assertEquals(
                ApprovalScreen(
                    "Ready to code?\nHere is Claude's plan:\n\nMove the cache\n\n1. Add a size limit to the cache\n2. Drop the oldest file first\n" +
                        "3. Show the limit in Settings\n\nTests: the limit, the order.\n\nWould you like to proceed?",
                    listOf(Choice("1", "Yes, and use auto mode"), Choice("2", "Yes, manually approve edits")), Choice("3", "Tell Claude what to change"),
                ),
                plan(t), s,
            )
        }
    }

    @Test
    fun `a plan longer than the terminal says that it goes on, wherever it has been scrolled to`() {
        for ((name, first, last) in listOf(
            Triple("plan-long", "Ready to code?", "Would you like to proceed?"),
            Triple("plan-middle", null, "Would you like to proceed?"),
            Triple("plan-near-end", null, "25. Test it\nWould you like to proceed?"), // read there at the terminal, but for a blank line
            Triple("plan-end", null, "25. Test it\n\nWould you like to proceed?"),
        )) for ((s, t) in Dialogs.each(name)) {
            val plan = plan(t)!!
            assertTrue(plan.more, s)
            assertTrue(plan.text.none { it in "↑↓╌" } && plan.text.endsWith(last), "$s: ${plan.text}")
            if (first != null) assertTrue(plan.text.startsWith(first), s)
            assertEquals(listOf("1", "2") to "3", plan.choices.map { it.key } to plan.other?.key, s)
        }
        // An arrow in the plan's own words is not at the edge, also where it just fits and its last line is the last one.
        for ((s, t) in Dialogs.each("plan-20-rows") + Dialogs.each("plan")) {
            val plan = plan(t.replace("Tests: the limit, the order.", "Sort by size ↓"))!!
            assertFalse(plan.more, s)
            assertTrue("Sort by size ↓" in plan.text, "$s: ${plan.text}")
        }
    }

    @Test
    fun `a permission whose first choice is no plain Yes - the terminal's own choices`() {
        for ((s, t) in Dialogs.each("workflow")) {
            val asked = permission(t)!!
            assertEquals(listOf(Choice("1", "Yes, run it"), Choice("2", "View raw script"), Choice("3", "No")), asked.choices, s)
            assertNull(asked.other, s)
            assertTrue("1. Scan — look" in asked.text, "$s: the numbered phases are not its choices")
        }
    }

    @Test
    fun `a wrapped choice keeps the rest of its line`() {
        assertEquals(
            Choice("2", "Yes, and always allow access to", "/home/user/demo from this project"),
            permission(Dialogs.screen("2.1.355-45", "permission-bash"))!!.choices[1],
        )
    }

    @Test
    fun `a terminal too short for the choices hides some - no buttons for the rest of them`() {
        for ((s, t) in Dialogs.each("short-plan")) {
            assertTrue("↓ 2. Yes, manually approve edits" in t, s)
            assertNull(plan(t), s)
        }
        for ((s, t) in Dialogs.each("short-permission")) {
            assertTrue("↓ 2. Yes, and always allow" in t && "3. No" !in t, s)
            assertNull(permission(t), s)
        }
    }

    @Test
    fun `nothing to choose from - no numbers, someone's words in the row, or held back by unsent words`() {
        for (name in listOf("enter-plan", "plan-own-words")) for ((s, t) in Dialogs.each(name)) assertNull(plan(t) ?: permission(t), s)
        for (name in listOf("draft-plan", "draft-permission", "draft-files-permission", "draft-tall-plan", "draft-tall-permission")) for ((s, t) in Dialogs.each(name, Dialogs.NEW)) assertNull(plan(t) ?: permission(t), s)
        for (name in listOf("idle", "working", "help")) for ((s, t) in Dialogs.each(name)) assertNull(plan(t) ?: permission(t), s)
    }

    @Test
    fun `the person's own numbered message above a dialog is not its choices`() {
        // 「❯ 1. Fix the cache limit」 is drawn just like a row with the cursor on it; the dialog itself has no numbers.
        for ((s, t) in Dialogs.each("list-enter-plan")) {
            assertTrue("❯ 1. Fix the cache limit" in t.replace('\u00a0', ' '), s)
            assertNull(permission(t) ?: plan(t), s)
        }
        // A plan held back by unsent words: no dialog on the screen at all.
        val held = Dialogs.screen("2.1.355-120", "draft-plan").replace("❯ Take your time: Plan the cache change", "❯ 1. Take your time\n  2. Plan the cache change")
        assertTrue("  2. Plan the cache change" in held)
        assertNull(plan(held))
    }

    @Test
    fun `a menu opened over the dialog is not taken for it - its rows would change a setting`() {
        for ((s, t) in Dialogs.each("model")) assertNull(plan(t) ?: permission(t), s)
        assertNull(plan(Dialogs.screen("2.1.355-120", "permission-bash")), "a permission is no plan")
        assertNull(permission(Dialogs.screen("2.1.355-120", "plan")), "nor a plan a permission")
    }
}
