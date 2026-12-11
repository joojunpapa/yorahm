package com.yorahm.core.transcript

/**
 * The small Markdown Claude Code answers in (D93 — the app showed the marks as typed): headings, paragraphs, lists,
 * quotes, code blocks, tables and rules, with **bold**, *italic*, `code` and [links](url) inside. No library: the
 * blocks and spans are plain data the screen styles. Anything it does not recognise stays as written.
 */
sealed interface Block {
    data class Heading(val level: Int, val text: Inline) : Block
    data class Paragraph(val text: Inline) : Block

    /** [marker] = "•" or "3." as written; [depth] from the indent (two spaces a step). */
    data class Item(val marker: String, val depth: Int, val text: Inline) : Block
    data class Quote(val text: Inline) : Block
    data class Code(val text: String, val language: String?) : Block
    data class Table(val rows: List<List<Inline>>) : Block
    data object Rule : Block
}

enum class Mark { BOLD, ITALIC, CODE, LINK }

data class Span(val start: Int, val end: Int, val mark: Mark, val url: String? = null)

/** Text with the marks taken out and recorded as spans over it. */
data class Inline(val text: String, val spans: List<Span> = emptyList())

object Markdown {
    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val WEB = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val NUMBERED = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$")
    private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val TABLE_SEPARATOR = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun parse(text: String): List<Block> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<Block>()
        val paragraph = mutableListOf<String>()
        fun flush() {
            if (paragraph.isNotEmpty()) out += Block.Paragraph(inline(paragraph.joinToString("\n")))
            paragraph.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fence = line.trimStart()
            when {
                fence.startsWith("```") -> {
                    flush()
                    val language = fence.removePrefix("```").trim().ifEmpty { null }
                    val body = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) body += lines[i++]
                    out += Block.Code(body.joinToString("\n"), language)
                }
                line.isBlank() -> flush()
                RULE.matches(line) && paragraph.isEmpty() -> { flush(); out += Block.Rule }
                HEADING.matches(line) -> { flush(); HEADING.find(line)!!.let { out += Block.Heading(it.groupValues[1].length, inline(it.groupValues[2].trim())) } }
                line.trimStart().startsWith("|") && i + 1 < lines.size && TABLE_SEPARATOR.matches(lines[i + 1]) -> {
                    flush()
                    val rows = mutableListOf(cells(line))
                    i += 2
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) rows += cells(lines[i++])
                    out += Block.Table(rows)
                    continue
                }
                BULLET.matches(line) -> { flush(); BULLET.find(line)!!.let { out += Block.Item("•", it.groupValues[1].length / 2, inline(it.groupValues[2])) } }
                NUMBERED.matches(line) -> { flush(); NUMBERED.find(line)!!.let { out += Block.Item(it.groupValues[2] + ".", it.groupValues[1].length / 2, inline(it.groupValues[3])) } }
                line.trimStart().startsWith(">") -> { flush(); out += Block.Quote(inline(line.trimStart().removePrefix(">").trimStart())) }
                else -> paragraph += line
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(line: String): List<Inline> =
        line.trim().removePrefix("|").removeSuffix("|").split('|').map { inline(it.trim()) }

    /** **bold**, *italic* / _italic_, `code`, [text](url). Unclosed marks stay as text. */
    fun inline(source: String): Inline {
        val out = StringBuilder()
        val spans = mutableListOf<Span>()
        var i = 0
        fun closing(token: String, from: Int) = source.indexOf(token, from).takeIf { it > from }
        while (i < source.length) {
            val c = source[i]
            when {
                c == '`' -> closing("`", i + 1)?.let { end ->
                    val start = out.length
                    out.append(source, i + 1, end)
                    spans += Span(start, out.length, Mark.CODE)
                    i = end + 1
                } ?: run { out.append(c); i++ }
                source.startsWith("**", i) -> closing("**", i + 2)?.let { end ->
                    val inner = inline(source.substring(i + 2, end))
                    val start = out.length
                    out.append(inner.text)
                    spans += inner.spans.map { it.copy(start = it.start + start, end = it.end + start) }
                    spans += Span(start, out.length, Mark.BOLD)
                    i = end + 2
                } ?: run { out.append("**"); i += 2 }
                (c == '*' || c == '_') && i + 1 < source.length && !source[i + 1].isWhitespace() && (i == 0 || !source[i - 1].isLetterOrDigit()) ->
                    closing(c.toString(), i + 1)?.takeIf { end -> !source[end - 1].isWhitespace() }?.let { end ->
                        val start = out.length
                        out.append(source, i + 1, end)
                        spans += Span(start, out.length, Mark.ITALIC)
                        i = end + 1
                    } ?: run { out.append(c); i++ }
                c == '[' -> {
                    val close = source.indexOf("](", i + 1)
                    val end = if (close > 0) source.indexOf(')', close + 2) else -1
                    if (close > 0 && end > close) {
                        val start = out.length
                        val url = source.substring(close + 2, end)
                        out.append(source, i + 1, close)
                        // Web links only: a session can print any text, and a tap opens whatever app a scheme names
                        // (tel:, market:, another app's deep link) — security review 2026-12-05. Others stay plain text.
                        if (WEB.containsMatchIn(url)) spans += Span(start, out.length, Mark.LINK, url)
                        i = end + 1
                    } else { out.append(c); i++ }
                }
                else -> { out.append(c); i++ }
            }
        }
        return Inline(out.toString(), spans)
    }
}
