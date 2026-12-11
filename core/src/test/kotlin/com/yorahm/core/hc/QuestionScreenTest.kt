package com.yorahm.core.hc

import com.yorahm.core.hc.QuestionScreen.Choice
import com.yorahm.core.hc.QuestionScreen.Tab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Real screens from a dummy session (Claude Code 2.1.333, 2026-12-01), last 25 lines of `hc read`. */
class QuestionScreenTest {
    private fun screen(name: String) = javaClass.getResource("/hc/screens/$name.txt")!!.readText()

    @Test
    fun `one question - its choices, with Type something and Chat about this as their own keys (D173)`() {
        assertEquals(
            QuestionScreen.Ask(
                emptyList(), "Pick a season", listOf(Choice("1", "spring"), Choice("2", "summer"), Choice("3", "autumn")), other = "4", chat = "5",
            ),
            QuestionScreen.parse(screen("single")),
        )
    }

    @Test
    fun `several questions - the one on screen, with the tab bar`() {
        assertEquals(
            QuestionScreen.Ask(listOf(Tab("Color", false), Tab("Number", false)), "Color?", listOf(Choice("1", "red"), Choice("2", "blue")), "3", "4"),
            QuestionScreen.parse(screen("multi-q1")),
        )
        assertEquals(
            QuestionScreen.Ask(listOf(Tab("Color", true), Tab("Number", false)), "Number?", listOf(Choice("1", "one"), Choice("2", "two")), "3", "4"),
            QuestionScreen.parse(screen("multi-q2")),
        )
    }

    @Test
    fun `a long question - every wrapped line without the quote bar, and each choice's description`() {
        // Shape of a real dialog (2026-12-03, photo): only the first wrapped line showed, cut mid-sentence.
        assertEquals(
            QuestionScreen.Ask(
                listOf(Tab("크기", false), Tab("새로 고침", false)),
                "캐시 상한 ① 「10MB 넘는 파일은 버린다」를 12일치 기록에 돌려 봤어. 가운데 파일 크기가 평일 21~23MB, 월요일 33~46MB라, 10MB면 가운데 " +
                    "파일이 다 빠져서 캐시가 거의 매일 비어. 상한을 어떻게 할까? 30MB면 값이 남고, 빈 파일(84MB)은 그대로 빠져.",
                listOf(
                    Choice("1", "30MB로 (Recommended)", "평일 가운데 파일이 남는다. 월요일은 대개 빠진다."),
                    Choice("2", "10MB 그대로", "정한 그대로. 캐시는 거의 매일 빈다."),
                    Choice("3", "20MB로", "중앙값에 걸쳐 있어서 날마다 남았다 빠졌다 한다."),
                ),
                other = "4", chat = "5",
            ),
            QuestionScreen.parse(screen("long-question")),
        )
    }

    @Test
    fun `a key under the rule is taken only by its words - another label there is not Chat about this (D173)`() {
        val other = screen("single").replace("Chat about this", "Skip all questions")
        assertEquals(null, (QuestionScreen.parse(other) as QuestionScreen.Ask).chat)
        assertEquals("4", (QuestionScreen.parse(other) as QuestionScreen.Ask).other)
    }

    @Test
    fun `review step - picked answers, then submit or cancel`() {
        assertEquals(
            QuestionScreen.Review(listOf("Color?" to "blue", "Number?" to "one"), listOf(Choice("1", "Submit answers"), Choice("2", "Cancel"))),
            QuestionScreen.parse(screen("multi-review")),
        )
    }

    @Test
    fun `several answers at once - not answered by buttons`() {
        assertEquals(QuestionScreen.Unsupported, QuestionScreen.parse(screen("multiselect")))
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
    fun `numbered lines in the conversation above are not choices, and no dialog is none`() {
        val talk = "● 할 일:\n  1. 첫째\n  2. 둘째\n\n❯ \n" + "─".repeat(40) + "\n  Haiku 5.5 (medium)\n"
        assertNull(QuestionScreen.parse(talk))
    }
}
