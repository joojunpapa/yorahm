package com.yorahm.core.hc

import com.yorahm.core.hc.QuestionScreen.Ask
import com.yorahm.core.hc.QuestionScreen.Choice
import com.yorahm.core.hc.QuestionScreen.Review
import com.yorahm.core.hc.QuestionScreen.Tab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Real screens: hc/screens from a dummy session (Claude Code 2.1.333, 2026-12-01, last 25 lines of `hc read`), [Dialogs]
 * for the versions the layout changed between.
 */
class QuestionScreenTest {
    private fun screen(name: String) = javaClass.getResource("/hc/screens/$name.txt")!!.readText()
    private fun typeSomething(key: String) = Choice(key, "Type something.")
    private fun chatAbout(key: String) = Choice(key, "Chat about this")

    /** The row for own words and the chat row under the choices, as the version of [screen] has them. */
    private fun ask(screen: String, tabs: List<Tab>, text: String, vararg choices: Choice): Ask {
        val own = "${choices.size + 1}"
        return if (Dialogs.OLD in screen) Ask(tabs, text, choices.toList(), typeSomething(own), chatAbout("${choices.size + 2}"))
        else Ask(tabs, text, choices.toList(), Choice(own, "Type something else"))
    }
    private val colors = arrayOf(Choice("1", "Red", "Choose red"), Choice("2", "Blue", "Choose blue"))
    private val copies = arrayOf(Choice("1", "One", "A single copy"), Choice("2", "Two", "Front and back"))

    @Test
    fun `one question - its choices, with Type something and Chat about this as their own keys (D173)`() {
        assertEquals(
            Ask(
                emptyList(), "Pick a season", listOf(Choice("1", "spring"), Choice("2", "summer"), Choice("3", "autumn")),
                other = typeSomething("4"), chat = chatAbout("5"),
            ),
            QuestionScreen.parse(screen("single")),
        )
    }

    @Test
    fun `one question in both layouts, wide and narrow (D252)`() {
        // In plan mode the plan's path stands over it; a named session has its name under it.
        for (name in listOf("single", "single-in-plan", "named-single")) for ((s, t) in Dialogs.each(name, listOf(Dialogs.OLD, "2.1.353") + Dialogs.NEW)) {
            assertEquals(ask(s, emptyList(), "Which color do you prefer?", *colors), QuestionScreen.parse(t), s)
        }
    }

    @Test
    fun `several questions - the one on screen, with the tab bar`() {
        assertEquals(
            Ask(listOf(Tab("Color", false), Tab("Number", false)), "Color?", listOf(Choice("1", "red"), Choice("2", "blue")), typeSomething("3"), chatAbout("4")),
            QuestionScreen.parse(screen("multi-q1")),
        )
        assertEquals(
            Ask(listOf(Tab("Color", true), Tab("Number", false)), "Number?", listOf(Choice("1", "one"), Choice("2", "two")), typeSomething("3"), chatAbout("4")),
            QuestionScreen.parse(screen("multi-q2")),
        )
    }

    @Test
    fun `several questions in both layouts - the answered ones ticked off (D252)`() {
        for ((s, t) in Dialogs.each("pair-1")) assertEquals(ask(s, listOf(Tab("Color", false), Tab("Copies", false)), "Which color do you prefer?", *colors), QuestionScreen.parse(t), s)
        for ((s, t) in Dialogs.each("pair-2")) assertEquals(ask(s, listOf(Tab("Color", true), Tab("Copies", false)), "How many copies?", *copies), QuestionScreen.parse(t), s)
        // Gone back to the first: its answer is ticked, and still a choice.
        for ((s, t) in Dialogs.each("pair-1-again")) {
            assertEquals(ask(s, listOf(Tab("Color", true), Tab("Copies", false)), "Which color do you prefer?", colors[0].copy(label = "Red ✔"), colors[1]), QuestionScreen.parse(t), s)
        }
    }

    @Test
    fun `four questions - every tab counted, where 2_1_337 cuts them short and the new layout wraps them`() {
        for ((s, t) in Dialogs.each("four-2")) {
            val q = QuestionScreen.parse(t) as Ask
            assertEquals(listOf(true, false, false, false), q.tabs.map { it.answered }, s)
            assertEquals("How should errors be reported to the person?", q.text, s)
            assertEquals(listOf("Inline", "Toast", "Dialog"), q.choices.map { it.label }, s)
            assertEquals("4", q.other.key, s)
        }
        assertEquals(listOf("Database", "Error report", "Language set", "Release week"), (QuestionScreen.parse(Dialogs.screen("2.1.355-45", "four-2")) as Ask).tabs.map { it.name })
    }

    @Test
    fun `a long question - every wrapped line without the quote bar, and each choice's description`() {
        // Shape of a real dialog (2026-12-03, photo): only the first wrapped line showed, cut mid-sentence.
        assertEquals(
            Ask(
                listOf(Tab("크기", false), Tab("새로 고침", false)),
                "캐시 상한 ① 「10MB 넘는 파일은 버린다」를 12일치 기록에 돌려 봤어. 가운데 파일 크기가 평일 21~23MB, 월요일 33~46MB라, 10MB면 가운데 " +
                    "파일이 다 빠져서 캐시가 거의 매일 비어. 상한을 어떻게 할까? 30MB면 값이 남고, 빈 파일(84MB)은 그대로 빠져.",
                listOf(
                    Choice("1", "30MB로 (Recommended)", "평일 가운데 파일이 남는다. 월요일은 대개 빠진다."),
                    Choice("2", "10MB 그대로", "정한 그대로. 캐시는 거의 매일 빈다."),
                    Choice("3", "20MB로", "중앙값에 걸쳐 있어서 날마다 남았다 빠졌다 한다."),
                ),
                other = typeSomething("4"), chat = chatAbout("5"),
            ),
            QuestionScreen.parse(screen("long-question")),
        )
        for ((s, t) in Dialogs.each("long")) {
            val q = QuestionScreen.parse(t) as Ask
            assertEquals(
                "캐시 상한을 12일치 기록에 돌려 봤어요. 가운데 파일 크기가 평일 21~23MB, 월요일 33~46MB라 10MB면 가운데 파일이 다 빠져서 캐시가 거의 매일 비어요. 상한을 어떻게 할까요?", q.text, s,
            )
            assertEquals(Choice("3", "20MB로", "중앙값에 걸쳐 있어서 날마다 남았다 빠졌다 한다."), q.choices.last(), s)
        }
    }

    @Test
    fun `numbers inside the question and the descriptions are words, not choices`() {
        for ((s, t) in Dialogs.each("tricky")) {
            assertEquals(
                ask(s, emptyList(), "Which step first? 1. Yes 2. Type something else", Choice("1", "Yes", "2. on the list, the quickest"), Choice("2", "1. Start", "3. on the list"), Choice("3", "Cancel", "Do nothing")),
                QuestionScreen.parse(t), s,
            )
        }
    }

    @Test
    fun `a key under the rule is taken only by its words - another label there is not Chat about this (D173)`() {
        val other = screen("single").replace("Chat about this", "Skip all questions")
        assertEquals(null, (QuestionScreen.parse(other) as Ask).chat)
        assertEquals("4", (QuestionScreen.parse(other) as Ask).other.key)
    }

    @Test
    fun `review step - picked answers, then submit or cancel`() {
        val choices = listOf(Choice("1", "Submit answers"), Choice("2", "Cancel"))
        assertEquals(Review(listOf("Color?" to "blue", "Number?" to "one"), choices), QuestionScreen.parse(screen("multi-review")))
        for ((s, t) in Dialogs.each("pair-review")) {
            val names = if (Dialogs.OLD in s) listOf("Which color do you prefer?", "How many copies?") else listOf("Color", "Copies")
            assertEquals(Review(names.zip(listOf("Blue", "One")), choices), QuestionScreen.parse(t), s)
        }
    }

    @Test
    fun `review step - a long question or answer keeps its wrapped lines`() {
        for ((s, t) in Dialogs.each("four-review")) {
            val answers = (QuestionScreen.parse(t) as Review).answers
            assertEquals(listOf("Postgres (Recommended)", "Toast", "English", "The week after the review, once the two people who are away are back"), answers.map { it.second }, s)
            assertEquals(if (Dialogs.OLD in s) "How should errors be reported to the person?" else "Error report", answers[1].first, s)
        }
    }

    @Test
    fun `several answers at once - not answered by buttons`() {
        assertEquals(QuestionScreen.Unsupported, QuestionScreen.parse(screen("multiselect")))
        for ((s, t) in Dialogs.each("several")) assertEquals(QuestionScreen.Unsupported, QuestionScreen.parse(t), s)
    }

    @Test
    fun `a question held back by unsent words reads as it is - only pressing is refused (D253)`() {
        for ((s, t) in listOf("draft-single", "named-draft-single", "draft-tall-single").flatMap { Dialogs.each(it) }) assertEquals(ask(s, emptyList(), "Which color do you prefer?", *colors), QuestionScreen.parse(t), s)
        for ((s, t) in Dialogs.each("draft-several") + Dialogs.each("draft-tall-several")) assertEquals(QuestionScreen.Unsupported, QuestionScreen.parse(t), s)
    }

    @Test
    fun `unsent words that are a numbered list stand in the input box, not among the choices (D253)`() {
        for ((s, t) in Dialogs.each("draft-list-single", Dialogs.NEW)) {
            assertTrue("❯ 1. first of mine" in t.replace('\u00a0', ' ') && "  2. second of mine" in t, s)
            assertEquals(ask(s, emptyList(), "Which color do you prefer?", *colors), QuestionScreen.parse(t), s)
        }
    }

    @Test
    fun `not understood - no buttons that would do something else`() {
        // Words typed at the terminal into the row for them: it would pass for a choice, and a number is typed there.
        for ((s, t) in Dialogs.each("single-own-words")) assertNull(QuestionScreen.parse(t), s)
        // With previews a number only moves the cursor (2.1.337): a button would answer nothing.
        assertNull(QuestionScreen.parse(Dialogs.screen("2.1.337-120", "preview")))
        // A terminal too short for the list: an arrow stands before the last choice it shows.
        for ((s, t) in Dialogs.each("short-single")) assertNull(QuestionScreen.parse(t), s)
        assertNull(QuestionScreen.parse(Dialogs.screen("2.1.355-120", "tricky").replace("    3. Cancel", "  ↓ 3. Cancel")))
    }

    @Test
    fun `a menu waiting for keys is seen by its footer, a plain prompt is not (D104)`() {
        for (name in listOf("single", "multi-q1", "multiselect", "effort-picker", "model-picker")) assertEquals(true, QuestionScreen.menuOnScreen(screen(name)), name)
        assertEquals(false, QuestionScreen.menuOnScreen("● 끝났어요\n\n❯ \n" + "─".repeat(40) + "\n  Opus 5.5 (high)"))
        // /help says 「Esc to close」 (2.1.334); the working spinner's lower-case 「esc to interrupt」 is no menu
        assertEquals(true, QuestionScreen.menuOnScreen("  /keybindings to customize\n  For more help: https://code.claude.com/docs\n  ←/→ to switch · Esc to close"))
        assertEquals(false, QuestionScreen.menuOnScreen("✻ Crunching… (12s · esc to interrupt)\n\n❯ \n" + "─".repeat(40) + "\n  Opus 5.5 (high)"))
    }

    @Test
    fun `menus with the new hints, and one taller than the terminal that shows none (D252)`() {
        for (name in listOf("help", "config", "model", "effort", "single", "several", "permission-bash", "plan", "trust")) for ((s, t) in Dialogs.each(name)) {
            assertTrue(QuestionScreen.menuOnScreen(t), s)
        }
        assertTrue("esc" !in Dialogs.screen("2.1.355-45", "config").lines().takeLast(6).joinToString(), "the hints of /config are cut off at 45 columns")
        // At 28 columns no line has the hint whole: 「tab to amend · esc to」, 「cancel」.
        assertTrue(QuestionScreen.menuOnScreen(Dialogs.screen("2.1.355-28", "permission-bash")))
    }

    @Test
    fun `the list of agents and the transcript have the keys like a menu`() {
        for (name in listOf("agents-list", "transcript", "transcript-permission")) for ((s, t) in Dialogs.each(name)) assertTrue(QuestionScreen.menuOnScreen(t), s)
    }

    @Test
    fun `what stands in the input box is no hint - a suggested prompt can say esc to close`() {
        for ((s, t) in Dialogs.each("suggestion")) {
            assertTrue("esc to close" in t, s)
            assertEquals(false, QuestionScreen.menuOnScreen(t), s)
        }
        for ((s, t) in Dialogs.each("shell-mode")) assertEquals(false, QuestionScreen.menuOnScreen(t), s)
        assertEquals(false, QuestionScreen.menuOnScreen(Dialogs.quoted))
    }

    @Test
    fun `working, idle and writing screens are no menus - also where a narrow terminal cuts esc to interrupt short`() {
        for (name in listOf("idle", "working", "working-draft")) for ((s, t) in Dialogs.each(name)) assertEquals(false, QuestionScreen.menuOnScreen(t), s)
        // Someone's words, more of them than the input box has room for.
        for (name in listOf("draft-tall", "draft-tall-top", "draft-tall-both", "named-draft-tall", "shell-mode-tall")) for ((s, t) in Dialogs.each(name)) {
            assertEquals(false, QuestionScreen.menuOnScreen(t.replace(Regex("line (20|15|29) of my draft\n(?=─)"), "press esc to close it\n").also { check(it != t) }), s)
        }
        assertTrue("esc to inter…" in Dialogs.screen("2.1.355-36", "working"))
    }

    @Test
    fun `the terminal's text over the key pad starts with the dialog, not the talk above it (D127)`() {
        assertEquals("  Ask · Colors", QuestionScreen.menuText(Dialogs.screen("2.1.355-120", "several")).lines().first())
        assertEquals("←  ☒ Colors  ✔ Submit  →", QuestionScreen.menuText(Dialogs.screen("2.1.337-45", "several")).lines().first())
        assertEquals("  Settings  Status   Config   Usage   Stats", QuestionScreen.menuText(Dialogs.screen("2.1.355-120", "config")).lines().first())
        assertEquals(" Enter plan mode?", QuestionScreen.menuText(Dialogs.screen("2.1.355-120", "list-enter-plan")).lines().first())
        // The last row of a question is still its row where a rule parts it from the others.
        assertEquals(" ☐ Color", QuestionScreen.menuText(Dialogs.screen("2.1.337-120", "single-chat-row")).lines().first())
        assertEquals(" ☐ Layout", QuestionScreen.menuText(Dialogs.screen("2.1.337-120", "preview")).lines().first())
        // A passing note stands in the rule over the plan.
        assertTrue("▔ ctrl+y to paste deleted text ▔" in Dialogs.screen("2.1.337-120", "plan-long"))
        assertTrue("plan-long" !in QuestionScreen.menuText(Dialogs.screen("2.1.337-120", "plan-long")) && "Let me check" !in QuestionScreen.menuText(Dialogs.screen("2.1.337-120", "plan-long")))
    }

    @Test
    fun `numbered lines in the conversation above are not choices, and no dialog is none`() {
        val talk = "● 할 일:\n  1. 첫째\n  2. 둘째\n\n❯ \n" + "─".repeat(40) + "\n  Haiku 5.5 (medium)\n"
        assertNull(QuestionScreen.parse(talk))
        for (name in listOf("idle", "working", "help", "config", "permission-bash", "plan")) for ((s, t) in Dialogs.each(name)) assertNull(QuestionScreen.parse(t), s)
    }
}
