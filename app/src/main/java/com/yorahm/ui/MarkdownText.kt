package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yorahm.core.transcript.Block
import com.yorahm.core.transcript.CodeKind
import com.yorahm.core.transcript.Highlight
import com.yorahm.core.transcript.Inline
import com.yorahm.core.transcript.Mark
import com.yorahm.core.transcript.Markdown

/** An answer drawn as Markdown (D93): the parsing is core's [Markdown]; this only styles the blocks and spans. */
@Composable
fun MarkdownText(text: String, t: Tokens, modifier: Modifier = Modifier) {
    val blocks = remember(text) { Markdown.parse(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Gap.s)) {
        blocks.forEach { b ->
            when (b) {
                is Block.Heading -> Selectable {
                    Text(
                        styled(b.text, t), color = t.text,
                        style = when (b.level) { 1 -> SctType.heading1; 2 -> SctType.heading2; else -> SctType.heading3 },
                    )
                }
                is Block.Paragraph -> Selectable { Text(styled(b.text, t), color = t.text, style = SctType.body) }
                is Block.Item -> Row(Modifier.padding(start = (b.depth * 16).dp)) {
                    Text(b.marker, Modifier.width(if (b.marker == "•") 14.dp else Gap.xl), color = t.muted, style = SctType.body)
                    Selectable { Text(styled(b.text, t), color = t.text, style = SctType.body) }
                }
                is Block.Quote -> Row {
                    Box(Modifier.width(3.dp).height(22.dp).background(t.raisedHigh, Corner.pill))
                    Selectable { Text(styled(b.text, t), Modifier.padding(start = Gap.s), color = t.muted, style = SctType.body) }
                }
                is Block.Code -> CodeBlock(b, t)
                is Block.Table -> Table(b, t)
                Block.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
            }
        }
    }
}

/**
 * One text per selection area. A single SelectionContainer over a whole answer's texts crashed the app on a mouse
 * press in DeX: Compose's MultiSelectionLayout read one past its list (IndexOutOfBounds in getCrossStatus,
 * 2026-12-09 and -10, issue #4). With one text inside, that multi-text path is never taken. The answer's copy
 * button still copies it whole.
 */
@Composable
private fun Selectable(content: @Composable () -> Unit) = SelectionContainer(content = content)

/** D140: a header with the fence's language and a copy button for just this block, over the code coloured by core's [Highlight]. */
@Composable
private fun CodeBlock(b: Block.Code, t: Tokens) {
    val code = remember(b, t) { coloured(b.text, b.language, t) }
    Column(Modifier.fillMaxWidth().background(t.raised, Corner.control)) {
        // Kept out of the answer's selection: selecting the whole answer should not pick up the language word.
        DisableSelection {
            Row(Modifier.fillMaxWidth().padding(start = Gap.m, top = Gap.xs, end = Gap.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(Highlight.languageWord(b.language).orEmpty(), Modifier.weight(1f), color = t.muted, style = SctType.tiny, maxLines = 1, overflow = TextOverflow.Ellipsis)
                CopyButton(b.text, t)
            }
        }
        SideScroll(t, Modifier.padding(start = Gap.m, end = Gap.m, bottom = Gap.s)) {
            Text(code, color = t.text, style = SctType.codeSmall, softWrap = false)
        }
    }
}

internal fun coloured(code: String, language: String?, t: Tokens): AnnotatedString = buildAnnotatedString {
    append(code)
    Highlight.spans(code, language).forEach { addStyle(SpanStyle(color = codeColour(it.kind, t)), it.start, it.end) }
}

/**
 * The theme's own colours, mixed a fifth toward the text: as they are, the light and cream ones fall under 4.5:1 on
 * the block's box (keyword 3.6 in light, string 3.8 in cream, measured on the old darker `line` box); mixed, all four
 * cleared it in every theme (lowest 4.6, cream comments). D151's `raised` box is lighter in light and cream and darker
 * in dark than `line` was, so the contrast only grew.
 */
private fun codeColour(kind: CodeKind, t: Tokens): Color = lerp(
    when (kind) {
        CodeKind.COMMENT -> t.muted
        CodeKind.KEYWORD -> t.working
        CodeKind.STRING, CodeKind.ADDED -> t.done
        CodeKind.NUMBER, CodeKind.REMOVED -> t.blocked
    },
    t.text, 0.2f,
)

/** Columns lined up by the widest cell, scrolling sideways ([SideScroll]). */
@Composable
private fun Table(b: Block.Table, t: Tokens) {
    val columns = b.rows.maxOf { it.size }
    val widths = (0 until columns).map { c -> b.rows.maxOf { it.getOrNull(c)?.text?.length ?: 0 }.coerceIn(2, 40) }
    SideScroll(t) {
        Column(Modifier.background(t.raised, Corner.control).padding(Gap.s)) {
            b.rows.forEachIndexed { r, row ->
                Row {
                    (0 until columns).forEach { c ->
                        Selectable {
                            Text(
                                row.getOrNull(c)?.let { styled(it, t) } ?: AnnotatedString(""),
                                Modifier.width((widths[c] * 9 + 16).dp).padding(horizontal = 4.dp, vertical = 2.dp),
                                color = t.text, style = SctType.sub, fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
                if (r == 0) Box(Modifier.width((widths.sum() * 9 + 16 * columns).dp).height(1.dp).background(t.line))
            }
        }
    }
}

private fun styled(inline: Inline, t: Tokens): AnnotatedString = buildAnnotatedString {
    append(inline.text)
    inline.spans.forEach { s ->
        when (s.mark) {
            Mark.BOLD -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), s.start, s.end)
            Mark.ITALIC -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), s.start, s.end)
            Mark.CODE -> addStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = t.raisedHigh), s.start, s.end)
            Mark.LINK -> s.url?.let { url ->
                addLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = t.working, textDecoration = TextDecoration.Underline))), s.start, s.end)
            }
        }
    }
}
