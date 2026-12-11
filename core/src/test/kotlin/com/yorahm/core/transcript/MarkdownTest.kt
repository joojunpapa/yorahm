package com.yorahm.core.transcript

import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownTest {
    @Test
    fun `blocks - heading, list with depth, numbered, quote, code, rule, paragraph`() {
        val md = """
            ## 결과
            - 첫째
              - 안쪽
            1. 하나
            > 인용

            ```kotlin
            val x = 1
            ```
            ---
            그냥 문단
            이어지는 줄
        """.trimIndent()
        val b = Markdown.parse(md)
        assertEquals(Block.Heading(2, Inline("결과")), b[0])
        assertEquals(Block.Item("•", 0, Inline("첫째")), b[1])
        assertEquals(Block.Item("•", 1, Inline("안쪽")), b[2])
        assertEquals(Block.Item("1.", 0, Inline("하나")), b[3])
        assertEquals(Block.Quote(Inline("인용")), b[4])
        assertEquals(Block.Code("val x = 1", "kotlin"), b[5])
        assertEquals(Block.Rule, b[6])
        assertEquals(Block.Paragraph(Inline("그냥 문단\n이어지는 줄")), b[7])
    }

    @Test
    fun `inline - bold, italic, code, link, nested bold, unclosed marks stay`() {
        assertEquals(Inline("굵게 와 코드", listOf(Span(0, 2, Mark.BOLD), Span(5, 7, Mark.CODE))), Markdown.inline("**굵게** 와 `코드`"))
        assertEquals(Inline("이건 기울임", listOf(Span(3, 6, Mark.ITALIC))), Markdown.inline("이건 *기울임*"))
        assertEquals(Inline("문서", listOf(Span(0, 2, Mark.LINK, "https://a.b"))), Markdown.inline("[문서](https://a.b)"))
        // Only web links tap through: a session can print any text (security review 2026-12-05).
        assertEquals(Inline("docs", listOf(Span(0, 4, Mark.LINK, "HTTP://a.b"))), Markdown.inline("[docs](HTTP://a.b)"))
        for (url in listOf("tel:123", "market://details?id=x", "intent://x#Intent;end", "file:///sdcard/x", "javascript:alert")) {
            assertEquals(Inline("approve", emptyList()), Markdown.inline("[approve]($url)"), url)
        }
        assertEquals(Inline("a x b", listOf(Span(2, 3, Mark.CODE), Span(0, 5, Mark.BOLD))), Markdown.inline("**a `x` b**"))
        assertEquals(Inline("2 * 3 = 6, **열림"), Markdown.inline("2 * 3 = 6, **열림"))
        assertEquals(Inline("file_name_here"), Markdown.inline("file_name_here")) // underscores inside words are not marks
    }

    @Test
    fun `tables - header and rows as cells`() {
        val b = Markdown.parse("| 이름 | 값 |\n|---|---:|\n| **a** | 1 |\n| b | 2 |")
        assertEquals(1, b.size)
        val t = b[0] as Block.Table
        assertEquals(listOf("이름", "값"), t.rows[0].map { it.text })
        assertEquals(Inline("a", listOf(Span(0, 1, Mark.BOLD))), t.rows[1][0])
        assertEquals(3, t.rows.size)
    }
}
