package com.yorahm.watch

import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.transcript.Prompt
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Over the real screens the core tests keep (core test resources hc/dialogs). */
class DialogReadsTest {
    private val question = Prompt.Question(4, "Which color do you prefer? (Red · Blue)")
    private val permission = Prompt.Permission(4, "Workflow")
    private fun screen(set: String, name: String): TerminalScreen {
        val all = File("../core/src/test/resources/hc/dialogs/$set.txt").readText()
        check("=== $name\n" in all) { "$set has no $name" }
        return TerminalScreen(all.substringAfter("=== $name\n").substringBefore("\n=== "), "id of $name")
    }
    private fun TerminalScreen.with(old: String, new: String) = copy(text = text.replace(old, new).also { check(it != text) })

    /** A layout of some later version: the app finds no dialog in it, a person does. */
    private val unknown = screen("2.1.355-120", "single").with("  Ask · Color", "  Asking about Color")

    @Test
    fun `a question - buttons from the first screen that shows it, and the row for own words`() {
        for (set in listOf("2.1.337-120", "2.1.337-45", "2.1.352-45", "2.1.355-120")) {
            val reads = DialogReads(question)
            assertTrue(reads.more)
            val view = assertIs<DialogView.Ask>(reads.read(screen(set, "single")), set)
            assertEquals(listOf("Red", "Blue"), view.screen.choices.map { it.label }, set)
            assertEquals("3" to "id of single", view.words to view.dialog, set) // both go with the answer
            assertFalse(reads.more, set)
        }
        assertNull(assertIs<DialogView.Review>(DialogReads(question).read(screen("2.1.355-120", "pair-review"))).words)
    }

    @Test
    fun `a question the app cannot read ends as the terminal's text and the key pad, never as waiting alone (D252)`() {
        val reads = DialogReads(question)
        repeat(DialogReads.MISSES - 1) {
            assertEquals(DialogView.Reading, reads.read(unknown)) // it may still be drawing
            assertTrue(reads.more)
        }
        val keys = assertIs<DialogView.Keys>(reads.read(unknown))
        assertFalse(keys.several || reads.more)
        assertTrue(keys.menu.open && "Which color do you prefer?" in keys.menu.text!! && "❯ 1. Red" in keys.menu.text)
        assertEquals("id of single", keys.dialog)

        // Each key shows the next screen at once; a read that fails leaves the last one standing.
        reads.again()
        val next = assertIs<DialogView.Keys>(reads.read(unknown.with("❯ 1. Red", "  1. Red").with("  2. Blue", "❯ 2. Blue")))
        assertTrue("❯ 2. Blue" in next.menu.text!!)
        reads.again()
        assertEquals(next, reads.read(null))
        assertFalse(reads.current, "it is still the text from before the key")
        assertTrue(reads.more)
        reads.read(unknown)
        assertTrue(reads.current && !reads.more)
    }

    @Test
    fun `a machine out of reach - read on until it is there, never keys without the dialog over them`() {
        // OK on such a pad approved a plan nobody had seen, with auto mode (measured).
        val late = DialogReads(Prompt.Plan(4))
        repeat(50) { assertEquals(DialogView.Reading, late.read(null)) }
        assertTrue(late.more)
        assertNull(late.view.dialog)
        assertIs<DialogView.Approval>(late.read(screen("2.1.355-120", "plan")))
        assertFalse(late.more)
    }

    @Test
    fun `several answers at once - the key pad from the first screen, with what it moves over it`() {
        for ((set, bar) in listOf("2.1.337-120" to "←  ☒ Colors  ✔ Submit  →", "2.1.355-45" to "  Ask · Colors")) {
            val reads = DialogReads(question)
            val keys = assertIs<DialogView.Keys>(reads.read(screen(set, "several")), set)
            assertTrue(keys.several && !reads.more, set)
            assertEquals(bar, keys.menu.text!!.lines().first(), set)
            assertTrue("❯ 1. [✔] Red" in keys.menu.text, set)
        }
    }

    @Test
    fun `once answered no keys flash up while the session goes on (D173)`() {
        val reads = DialogReads(question)
        reads.read(screen("2.1.355-120", "single"))
        reads.again()
        assertEquals(DialogView.Reading, reads.read(screen("2.1.355-120", "working")))
    }

    @Test
    fun `a plan - its own choices, and words for the change (D253)`() {
        for (set in listOf("2.1.337-120", "2.1.352-45", "2.1.355-120")) {
            val view = assertIs<DialogView.Approval>(DialogReads(Prompt.Plan(4)).read(screen(set, "plan")), set)
            assertEquals(listOf("Yes, and use auto mode", "Yes, manually approve edits"), view.screen.choices.map { it.label }, set)
            assertEquals("Tell Claude what to change", view.screen.other?.label, set)
            assertEquals("3" to "id of plan", view.words to view.dialog, set)
        }
    }

    @Test
    fun `a plan behind unsent words - what the terminal says, and the plan once they are gone (D253)`() {
        val reads = DialogReads(Prompt.Plan(4))
        repeat(DialogReads.MISSES - 1) { reads.read(screen("2.1.355-120", "draft-plan")) }
        val keys = assertIs<DialogView.Keys>(reads.read(screen("2.1.355-120", "draft-plan")))
        assertTrue("It shows once you send or clear what you're typing." in keys.menu.text!!)
        reads.again()
        assertIs<DialogView.Approval>(reads.read(screen("2.1.355-120", "plan")))
    }

    @Test
    fun `a permission - the terminal's own choices, and Allow and Deny until they are read or where they cannot be (D279)`() {
        val bash = Prompt.Permission(4, "Bash: touch probe-file.txt")
        for ((set, second) in listOf("2.1.355-45" to "Yes, and always allow access to /home/user/demo from this project", "2.1.352-120" to "Yes, and always allow access to /home/user/demo from this project")) {
            val reads = DialogReads(bash)
            assertEquals(DialogView.Reading to true, reads.view to reads.more)
            val view = assertIs<DialogView.Approval>(reads.read(screen(set, "permission-bash")))
            assertEquals(listOf("Yes", second, "Yes, and switch to auto mode · auto mode handles these prompts for you", "No"), view.screen.choices.map { listOfNotNull(it.label, it.detail).joinToString(" ") }, set)
            assertEquals(listOf("1", "2", "3", "4") to false, view.screen.choices.map { it.key } to reads.more)
            assertTrue("Create a probe file" in view.screen.text, "what else stands there goes along")
        }
        // The one before still stands there: its choices are not for this one. A file goes by its name there, by its whole path in hc's line.
        assertEquals(DialogView.Reading, DialogReads(Prompt.Permission(4, "Bash: rm -rf build")).read(screen("2.1.355-45", "permission-bash")))
        assertIs<DialogView.Approval>(DialogReads(Prompt.Permission(4, "Write: /home/user/demo/new.txt")).read(screen("2.1.355-45", "permission-write")))
        assertIs<DialogView.Approval>(DialogReads(Prompt.Permission(4, "Fetch: https://example.com/notes")).read(screen("2.1.355-45", "permission-fetch")))
        // The terminal has no room for all of it: nobody says yes from here to what is missing, but by the two buttons over hc's own line (D181).
        val tall = screen("2.1.355-120", "permission-tall")
        val untold = DialogReads(Prompt.Untold(4))
        repeat(DialogReads.MISSES - 1) { assertEquals(DialogView.Reading, untold.read(tall)) }
        assertIs<DialogView.Keys>(untold.read(tall), "with the terminal's text, as for a menu")
        // A long command that Claude Code says nothing of, and that is all there.
        assertEquals(4, assertIs<DialogView.Approval>(DialogReads(Prompt.Untold(4)).read(screen("2.1.355-45", "permission-bash"))).screen.choices.size)
        assertEquals(DialogView.Reading, DialogReads(Prompt.Untold(4)).read(screen("2.1.355-120", "single")), "a question is none")
        // A layout of some later version: the two buttons stay, and nobody reads on for ever.
        val strange = screen("2.1.355-45", "permission-bash").let { it.copy(text = it.text.replace(". Yes", ") Yes").replace(". No", ") No")) }
        val other = DialogReads(bash)
        repeat(DialogReads.MISSES) { assertTrue(other.more); assertEquals(DialogView.Reading, other.read(strange)) }
        assertFalse(other.more)
        assertIs<DialogView.Keys>(other.refused(strange))
        // Out of reach is no screen: it is read on until there is one.
        val away = DialogReads(bash)
        repeat(9) { away.read(null) }
        assertTrue(away.more)
    }

    @Test
    fun `Allow refused - the choices that stand there, or the keys where they have no numbers (D253)`() {
        val run = assertIs<DialogView.Approval>(DialogReads(permission).refused(screen("2.1.355-120", "workflow")))
        assertEquals(listOf("Yes, run it", "View raw script", "No"), run.screen.choices.map { it.label })
        assertNull(run.words)
        val enter = DialogReads(permission)
        assertTrue("❯ Yes, and switch to plan mode" in assertIs<DialogView.Keys>(enter.refused(screen("2.1.337-120", "enter-plan"))).menu.text!!)
        assertFalse(enter.more)
    }

    @Test
    fun `Allow or Deny refused over an open menu - the menu and the keys to close it, never its rows as choices`() {
        for (set in listOf("2.1.337-120", "2.1.355-120")) {
            val reads = DialogReads(permission)
            val keys = assertIs<DialogView.Keys>(reads.refused(screen(set, "model")), set)
            assertTrue("Select model" in keys.menu.text!!, set)
            assertEquals("id of model", keys.dialog)
            // Closed with the pad: the request under it shows its own choices.
            reads.again()
            val request = assertIs<DialogView.Approval>(reads.read(screen(set, "permission-bash")), set)
            assertEquals(listOf("Yes", "No"), listOf(request.screen.choices.first(), request.screen.choices.last()).map { it.label }, set)
        }
        val plan = DialogReads(Prompt.Plan(4))
        repeat(DialogReads.MISSES) { plan.read(screen("2.1.355-120", "model")) }
        assertIs<DialogView.Keys>(plan.view)
    }

    @Test
    fun `the person's own numbered message is no list of buttons`() {
        assertIs<DialogView.Keys>(DialogReads(permission).refused(screen("2.1.355-120", "list-enter-plan")))
    }

    @Test
    fun `from a key until the next screen the card shows the step before - a second tap on it is not for the next one`() {
        val reads = DialogReads(question)
        reads.read(screen("2.1.355-120", "same-1"))
        assertTrue(reads.current)
        reads.again()
        assertFalse(reads.current)
        assertEquals("id of same-1", reads.view.dialog) // it stands there still
        val next = assertIs<DialogView.Ask>(reads.read(screen("2.1.355-120", "same-2")))
        assertTrue(reads.current)
        assertEquals("Drop the production database as well?" to "id of same-2", next.screen.text to next.dialog)
        // Out of reach right after a key: back to waiting, and it reads on.
        reads.again()
        assertEquals(DialogView.Reading, reads.read(null))
        assertTrue(reads.more)
    }

    @Test
    fun `one screen the app cannot read after a dialog it could is the next step still drawing`() {
        val reads = DialogReads(question)
        repeat(DialogReads.MISSES - 1) { reads.read(unknown) }
        assertIs<DialogView.Ask>(reads.read(screen("2.1.355-120", "same-1")))
        reads.again()
        assertEquals(DialogView.Reading, reads.read(unknown), "the misses before are forgotten")
        assertTrue(reads.more)
    }

    @Test
    fun `words typed at the terminal into the row for them - no button takes them for a choice`() {
        val reads = DialogReads(question)
        repeat(DialogReads.MISSES) { reads.read(screen("2.1.355-120", "single-own-words")) }
        assertTrue("❯ 3. green, please" in assertIs<DialogView.Keys>(reads.view).menu.text!!)
        assertNull(QuestionScreen.parse(screen("2.1.355-120", "single-own-words").text))
    }
}
