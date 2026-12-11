package com.yorahm.core.transcript

/** What a coloured stretch of code is (D140). A diff's lines are kinds of their own so the screen can paint them green and red. */
enum class CodeKind { COMMENT, STRING, NUMBER, KEYWORD, ADDED, REMOVED }

data class CodeSpan(val start: Int, val end: Int, val kind: CodeKind)

/**
 * Light syntax colouring for the code blocks in an answer (D140): comments, strings, numbers and keywords of the
 * languages answers use most, by a small scanner instead of a grammar library (tree-sitter is native code). It only
 * reads ahead to the end of the construct it is in, so it is linear, and an unclosed string or comment simply runs to
 * the end of its line or of the text. Spans come sorted and never overlap; an unknown language gets none.
 */
object Highlight {
    /** Past this a block is drawn plain: colouring a huge paste buys little and costs a frame on every recomposition. */
    const val MAX_LENGTH = 60_000

    /** The language word of a fence's info string: ```Kotlin title="Main.kt" = Kotlin. The header shows it; [spans] reads it. */
    fun languageWord(info: String?): String? = info?.trim()?.takeWhile { !it.isWhitespace() }?.takeIf { it.isNotEmpty() }

    /** [language] is the fence's info string; its [languageWord] picks the language. */
    fun spans(code: String, language: String?): List<CodeSpan> {
        val name = languageWord(language)?.lowercase()
        if (name == null || code.length > MAX_LENGTH) return emptyList()
        return when (name) {
            "diff", "patch" -> diff(code)
            "xml", "html" -> markup(code)
            else -> CodeLanguages.syntax(name)?.let { scan(code, it) } ?: emptyList()
        }
    }

    private fun scan(s: String, syntax: Syntax): List<CodeSpan> {
        val out = mutableListOf<CodeSpan>()
        var i = 0
        fun mark(end: Int, kind: CodeKind) { out += CodeSpan(i, end, kind); i = end }
        while (i < s.length) {
            val c = s[i]
            val quote = syntax.quoteAt(s, i)
            val block = syntax.blockComment
            when {
                syntax.lineCommentAt(s, i) -> mark(lineEnd(s, i), CodeKind.COMMENT)
                block != null && s.startsWith(block.first, i) -> mark(closedEnd(s, i + block.first.length, block.second), CodeKind.COMMENT)
                quote != null -> mark(stringEnd(s, i + quote.open.length, quote), CodeKind.STRING)
                c == '\'' && syntax.charLiterals -> { val end = charEnd(s, i); if (end != null) mark(end, CodeKind.STRING) else i++ }
                c in '0'..'9' -> mark(numberEnd(s, i), CodeKind.NUMBER)
                c.isLetter() || c == '_' -> {
                    val end = wordEnd(s, i, syntax.wordChars)
                    if (syntax.isKeyword(s, i, end)) mark(end, CodeKind.KEYWORD) else i = end
                }
                else -> i++
            }
        }
        return out
    }

    /** XML and HTML: comments, tag names and quoted attribute values. Text between tags stays plain — its apostrophes are prose. */
    private fun markup(s: String): List<CodeSpan> {
        val out = mutableListOf<CodeSpan>()
        var i = 0
        while (i < s.length) {
            i = when {
                s.startsWith("<!--", i) -> closedEnd(s, i + 4, "-->").also { out += CodeSpan(i, it, CodeKind.COMMENT) }
                s[i] == '<' && i + 1 < s.length && (s[i + 1].isLetter() || s[i + 1] in "/!?") -> tagEnd(s, i, out)
                else -> i + 1
            }
        }
        return out
    }

    /** Past the tag's `>`; a tag left open ends where the next one starts. Attributes may span lines, as in Android layouts. */
    private fun tagEnd(s: String, start: Int, out: MutableList<CodeSpan>): Int {
        val nameStart = if (s[start + 1] in "/!?") start + 2 else start + 1
        var j = wordEnd(s, nameStart, "-:.")
        if (j > nameStart) out += CodeSpan(nameStart, j, CodeKind.KEYWORD)
        while (j < s.length && s[j] != '>' && s[j] != '<') {
            val quote = ATTRIBUTE_QUOTES.firstOrNull { s.startsWith(it.open, j) }
            if (quote == null) { j++; continue }
            val end = stringEnd(s, j + 1, quote)
            out += CodeSpan(j, end, CodeKind.STRING)
            j = end
        }
        return if (j < s.length && s[j] == '>') j + 1 else j
    }

    private val ATTRIBUTE_QUOTES = listOf(Quote("\"", escapes = false), Quote("'", escapes = false))

    /** Unified diff by whole lines: + added, - removed, @@ hunk heads, and the --- / +++ file pair and `diff --git` as headers. */
    private fun diff(s: String): List<CodeSpan> {
        val out = mutableListOf<CodeSpan>()
        var i = 0
        var afterOldFile = false
        while (i < s.length) {
            val end = lineEnd(s, i)
            // "--- x" is a header only when "+++ y" follows: inside a hunk it is a removed line that began with "-- ".
            val oldFile = s.startsWith("--- ", i) && s.startsWith("+++ ", end + 1)
            val kind = when {
                oldFile || afterOldFile && s.startsWith("+++ ", i) || s.startsWith("diff --git ", i) -> CodeKind.COMMENT
                s.startsWith("@@", i) -> CodeKind.KEYWORD
                s[i] == '+' -> CodeKind.ADDED
                s[i] == '-' -> CodeKind.REMOVED
                else -> null
            }
            if (kind != null) out += CodeSpan(i, end, kind)
            afterOldFile = oldFile
            i = end + 1
        }
        return out
    }

    private fun lineEnd(s: String, from: Int): Int = s.indexOf('\n', from).let { if (it < 0) s.length else it }

    /** Past [close], or the end of the text when it never comes. */
    private fun closedEnd(s: String, from: Int, close: String): Int =
        s.indexOf(close, from).let { if (it < 0) s.length else it + close.length }

    /** Past the closing quote; an unclosed string stops at the line end, or at the text end when it may span lines. */
    private fun stringEnd(s: String, from: Int, quote: Quote): Int {
        var j = from
        while (j < s.length) {
            val c = s[j]
            when {
                c == '\n' && !quote.multiline -> return j
                quote.template != null && s.startsWith(quote.template, j) -> j = templateEnd(s, j + quote.template.length, quote)
                quote.escapes && c == '\\' && j + 1 < s.length && s[j + 1] != '\n' -> j += 2
                s.startsWith(quote.close, j) -> return j + quote.close.length
                else -> j++
            }
        }
        return s.length
    }

    /** Past the bracket closing a template's code (nested brackets counted); a single-line string's template stops at the line end. */
    private fun templateEnd(s: String, from: Int, quote: Quote): Int {
        val open = quote.template!!.last()
        val close = if (open == '{') '}' else ')'
        var depth = 1
        var j = from
        while (j < s.length) {
            when (s[j]) {
                '\n' -> if (!quote.multiline) return j
                open -> depth++
                close -> if (--depth == 0) return j + 1
            }
            j++
        }
        return j
    }

    /** 'a', '\n', 'A', '😀' — one character or one escape. Anything else ('a as a Rust lifetime, a stray apostrophe) is no literal. */
    private fun charEnd(s: String, i: Int): Int? {
        val j = i + 1
        if (j >= s.length) return null
        if (s[j] == '\\') {
            for (k in j + 2 until minOf(s.length, j + 12)) {
                if (s[k] == '\n') return null
                if (s[k] == '\'') return k + 1
            }
            return null
        }
        val close = j + if (s[j].isHighSurrogate() && j + 1 < s.length && s[j + 1].isLowSurrogate()) 2 else 1
        return if (s[j] != '\'' && s[j] != '\n' && close < s.length && s[close] == '\'') close + 1 else null
    }

    /**
     * 42, 1_000L, 0xFF, 2.5e-3f, 10u8: digits with letters and `_`, one fraction, and a sign after a decimal exponent —
     * an `e` before any other letter: in `1usize-1` the `-` is the operator.
     */
    private fun numberEnd(s: String, i: Int): Int {
        val hex = s.startsWith("0x", i) || s.startsWith("0X", i)
        var j = if (hex) i + 2 else i + 1
        var fraction = false
        var letters = false
        while (j < s.length) {
            val c = s[j]
            when {
                c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' -> {
                    j++
                    val exponent = !hex && !letters && (c == 'e' || c == 'E')
                    if (exponent && j < s.length && (s[j] == '+' || s[j] == '-')) j++
                    if (c.isLetter() && !exponent) letters = true
                }
                // a fraction needs a digit after the dot: 1..10 and 1.toString() stop at the 1
                c == '.' && !hex && !fraction && j + 1 < s.length && s[j + 1] in '0'..'9' -> { fraction = true; j++ }
                else -> return j
            }
        }
        return j
    }

    private fun wordEnd(s: String, from: Int, chars: String): Int {
        var j = from
        while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '_' || s[j] in chars)) j++
        return j
    }
}
