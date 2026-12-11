package com.yorahm.core.transcript

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HighlightTest {
    /** Each span as KIND:text, in order — exact with the sorted, non-overlapping guarantee checked below. */
    private fun marks(code: String, language: String?): List<String> =
        Highlight.spans(code, language).map { "${it.kind}:${code.substring(it.start, it.end)}" }

    @Test
    fun `kotlin - exact spans of keywords, an escaped string, a comment and numbers`() {
        val code = "val s = \"a\\\"b\" // note\nfun f() = 0x1F + 2.5e-3f"
        assertEquals(
            listOf(
                CodeSpan(0, 3, CodeKind.KEYWORD), CodeSpan(8, 14, CodeKind.STRING), CodeSpan(15, 22, CodeKind.COMMENT),
                CodeSpan(23, 26, CodeKind.KEYWORD), CodeSpan(33, 37, CodeKind.NUMBER), CodeSpan(40, 47, CodeKind.NUMBER),
            ),
            Highlight.spans(code, "kotlin"),
        )
    }

    @Test
    fun `keywords inside names, strings, comments and after a dot stay plain`() {
        assertEquals(emptyList(), marks("valid = interval + returns", "kotlin"))
        assertEquals(listOf("STRING:\"if else\"", "COMMENT:// return when"), marks("x = \"if else\" // return when", "kotlin"))
        assertEquals(listOf("KEYWORD:default"), marks("obj.default; default", "js"))
        assertEquals(listOf("KEYWORD:let", "KEYWORD:string"), marks("let s: string", "ts"))
        assertEquals(listOf("NUMBER:1", "NUMBER:10", "NUMBER:1"), marks("1..10 + 1.toString()", "kotlin"))
    }

    @Test
    fun `escapes - a backslash keeps the quote inside, raw strings take it literally`() {
        assertEquals(listOf("STRING:\"a\\\\\"", "STRING:\"b\""), marks("\"a\\\\\" + \"b\"", "java"))
        assertEquals(listOf("STRING:\"\"\"C:\\\"\"\""), marks("\"\"\"C:\\\"\"\"", "kotlin"))
        assertEquals(listOf("STRING:`C:\\`"), marks("x := `C:\\`", "go"))
        assertEquals(listOf("KEYWORD:const", "STRING:`a\n\${b}`"), marks("const s = `a\n\${b}`;", "js"))
    }

    @Test
    fun `review cases - JSX apostrophe, templates, C# verbatim, number suffix, language word`() {
        // an apostrophe in JSX text is no string; a real '…' string still is
        assertEquals(listOf("KEYWORD:return"), marks("return <p>You don't have access</p>", "jsx"))
        assertEquals(listOf("STRING:'a'"), marks("f('a')", "js"))
        // a quote inside a template's code does not close the string
        assertEquals(listOf("STRING:\"\${list.joinToString(\", \")}\""), marks("\"\${list.joinToString(\", \")}\"", "kotlin"))
        assertEquals(listOf("KEYWORD:val", "STRING:\"a\${\"b\"}c\""), marks("val x = \"a\${\"b\"}c\"", "kotlin"))
        assertEquals(listOf("STRING:`\${a(`x`)}`"), marks("`\${a(`x`)}`", "ts"))
        assertEquals(listOf("STRING:\"\\(f(\"x\"))\""), marks("\"\\(f(\"x\"))\"", "swift"))
        // a single-line template left open stops at the line end with its string
        assertEquals(listOf("STRING:\"\${a", "KEYWORD:val"), marks("\"\${a\nval", "kotlin"))
        // C# verbatim string: the backslash is a character
        assertEquals(listOf("KEYWORD:var", "STRING:@\"C:\\\"", "KEYWORD:int", "NUMBER:1"), marks("var p = @\"C:\\\"; int x = 1;", "csharp"))
        // a sign only after an exponent e: in 1usize-1 the - is the operator
        assertEquals(listOf("NUMBER:1usize", "NUMBER:1"), marks("1usize-1", "rust"))
        assertEquals(listOf("NUMBER:2.5e-3f", "NUMBER:1e+9"), marks("2.5e-3f + 1e+9", "kotlin"))
        // the header and the colouring read the same word
        assertEquals("kotlin", Highlight.languageWord("kotlin title=\"Main.kt\""))
        assertEquals(null, Highlight.languageWord("  "))
        assertEquals(listOf("KEYWORD:val"), marks("val", "Kotlin title=\"Main.kt\""))
    }

    @Test
    fun `char literals - one character or one escape, never a Rust lifetime`() {
        assertEquals(listOf("STRING:'a'", "STRING:'\\n'", "STRING:'\\''", "STRING:'😀'"), marks("'a' '\\n' '\\'' '😀'", "kotlin"))
        assertEquals(
            listOf("KEYWORD:fn", "STRING:'x'"),
            marks("fn f<'a>(x: &'a str) -> &'a str { 'x' }", "rust"),
        )
    }

    @Test
    fun `python - triple quotes over lines, prefixes, hash comments`() {
        val code = "def f(x):\n    \"\"\"Doc \"q\" if\n    more\"\"\"\n    return f\"{x}\" or None # if not"
        assertEquals(
            listOf(
                "KEYWORD:def", "STRING:\"\"\"Doc \"q\" if\n    more\"\"\"", "KEYWORD:return", "STRING:\"{x}\"", "KEYWORD:or",
                "KEYWORD:None", "COMMENT:# if not",
            ),
            marks(code, "py"),
        )
    }

    @Test
    fun `shell - comments and quotes only at a word start, dashed and dotted names are not keywords`() {
        val code = "for f in *.txt; do echo \"\$f's\" 'a\\' # list\ndone \${#x} it's git-done ./done.sh"
        assertEquals(
            listOf("KEYWORD:for", "KEYWORD:in", "KEYWORD:do", "STRING:\"\$f's\"", "STRING:'a\\'", "COMMENT:# list", "KEYWORD:done"),
            marks(code, "bash"),
        )
    }

    @Test
    fun `json, yaml and toml`() {
        assertEquals(
            listOf("STRING:\"a\"", "NUMBER:1", "NUMBER:2.5e3", "KEYWORD:true", "KEYWORD:null", "STRING:\"x\\\"y\""),
            marks("{\"a\": [1, -2.5e3, true, null], \"x\\\"y\"}", "json"),
        )
        assertEquals(
            listOf("COMMENT:# note", "KEYWORD:yes", "STRING:\"no\"", "KEYWORD:True"),
            marks("name: it's ok # note\nlist: [yes, \"no\"]\nurl: a#b\nflag: True", "yml"),
        )
        assertEquals(
            listOf("NUMBER:8080", "COMMENT:; c", "STRING:\"a\"", "COMMENT:# c", "STRING:'C:\\'"),
            marks("[server]\nport = 8080 ; c\nname = \"a\" # c\npath = 'C:\\'", "toml"),
        )
    }

    @Test
    fun `sql - keywords in any case, doubled quotes, both comments`() {
        assertEquals(
            listOf(
                "KEYWORD:SELECT", "KEYWORD:FROM", "KEYWORD:where", "STRING:'it'", "STRING:'s'", "KEYWORD:AND", "NUMBER:10",
                "COMMENT:-- done", "COMMENT:/* x */",
            ),
            marks("SELECT name FROM t where note = 'it''s' AND n > 10 -- done\n/* x */", "SQL"),
        )
    }

    @Test
    fun `markup - tag names, attribute values and comments, text left plain`() {
        assertEquals(
            listOf("KEYWORD:a", "STRING:\"x\"", "STRING:'it'", "KEYWORD:a", "COMMENT:<!-- c -->", "KEYWORD:br"),
            marks("<a href=\"x\" title='it'>it's 3</a><!-- c -->\n<br/>", "html"),
        )
        assertEquals(listOf("KEYWORD:TextView", "STRING:\"@+id/x\""), marks("<TextView\n    android:id=\"@+id/x\" />", "xml"))
    }

    @Test
    fun `diff - added and removed lines, hunk heads, file headers only as a pair`() {
        val code = "diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1 +1 @@\n-old\n+new\n--- not a header\n same"
        assertEquals(
            listOf(
                "COMMENT:diff --git a/x b/x", "COMMENT:--- a/x", "COMMENT:+++ b/x", "KEYWORD:@@ -1 +1 @@", "REMOVED:-old",
                "ADDED:+new", "REMOVED:--- not a header",
            ),
            marks(code, "diff"),
        )
    }

    @Test
    fun `unterminated strings and comments run to the end of the line or the text`() {
        assertEquals(listOf("STRING:\"abc", "KEYWORD:val"), marks("\"abc\nval x", "kotlin"))
        assertEquals(listOf("COMMENT:/* abc\nval x"), marks("/* abc\nval x", "kotlin"))
        assertEquals(listOf("STRING:'''abc\nif"), marks("'''abc\nif", "python"))
        assertEquals(listOf("STRING:\"a\\"), marks("\"a\\", "c"))
        assertEquals(emptyList(), marks("'\\", "kotlin"))
    }

    @Test
    fun `the language word - aliases, case, extra words, unknown or none`() {
        val kotlin = Highlight.spans("val x = 1", "kotlin")
        assertEquals(kotlin, Highlight.spans("val x = 1", "KT"))
        assertEquals(kotlin, Highlight.spans("val x = 1", " Kotlin title=Main.kt"))
        assertEquals(emptyList(), Highlight.spans("val x = 1", null))
        assertEquals(emptyList(), Highlight.spans("val x = 1", "brainfuck"))
        assertEquals(emptyList(), Highlight.spans("val x = 1", ""))
    }

    @Test
    fun `code past the cap is left plain`() {
        val atCap = "val ".repeat(Highlight.MAX_LENGTH / 4)
        assertEquals(Highlight.MAX_LENGTH, atCap.length)
        assertEquals(Highlight.MAX_LENGTH / 4, Highlight.spans(atCap, "kotlin").size)
        assertEquals(emptyList(), Highlight.spans(atCap + "x", "kotlin"))
    }

    @Test
    fun `awkward input in every language - spans sorted, apart, non-empty and inside the text`() {
        val languages = listOf(
            "kotlin", "java", "js", "ts", "c", "cpp", "cs", "go", "rust", "swift", "python", "bash", "json", "yaml", "toml",
            "sql", "xml", "html", "diff",
        )
        val alphabet = "\"'`\\/*#;-+<>!?@{}()[]$.:=_ \n\tax0eE9xé😀"
        val random = Random(140)
        val inputs = List(400) { String(CharArray(random.nextInt(0, 120)) { alphabet[random.nextInt(alphabet.length)] }) } +
            listOf("'a", "/*", "\"\\", "<a '", "0x", "1e-", "\"\"\"", "--- ", "@@").map { it.repeat(Highlight.MAX_LENGTH / it.length) }
        for (language in languages) for (code in inputs) {
            val spans = Highlight.spans(code, language)
            spans.forEachIndexed { n, s ->
                assertTrue(s.start in 0 until s.end && s.end <= code.length, "$language: $s outside 0..${code.length}")
                if (n > 0) assertTrue(spans[n - 1].end <= s.start, "$language: ${spans[n - 1]} overlaps $s")
            }
        }
    }
}
