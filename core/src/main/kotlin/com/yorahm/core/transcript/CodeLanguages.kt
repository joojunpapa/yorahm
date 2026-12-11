package com.yorahm.core.transcript

/**
 * A string's delimiters: whether a backslash escapes the next character, and whether it may run over several lines.
 * [template] opens code inside the string (Kotlin and JS `${`, Swift `\(`), read to its matching bracket so a quote in
 * there does not close the string. [afterWord] = false: the quote never opens right after a letter or digit — a JS
 * `'` string does not, so the apostrophe in JSX text (`don't`) stays text.
 */
internal class Quote(
    val open: String,
    val close: String = open,
    val escapes: Boolean = true,
    val multiline: Boolean = false,
    val template: String? = null,
    val afterWord: Boolean = true,
)

/** How [Highlight] reads one language. */
internal class Syntax(
    keywords: String,
    val lineComments: List<String> = emptyList(),
    val blockComment: Pair<String, String>? = null,
    /** Longest opener first: `"""` before `"`. */
    val quotes: List<Quote> = emptyList(),
    /** `'` opens a one-character literal ('a', '\n') rather than a string, so a Rust lifetime ('a) stays plain. */
    val charLiterals: Boolean = false,
    /**
     * Shell, YAML and INI mix code with free text: `#` starts a comment only after a space or at a line start
     * (`${#x}`, `a#b`), and a quote opens a string only where a word starts (`it's`).
     */
    val looseText: Boolean = false,
    /** Keywords are then written in lower case. */
    val ignoreCase: Boolean = false,
    /** Characters inside a word besides letters, digits and `_`: in shell `git-done` and `done.txt` are names, not `done`. */
    val wordChars: String = "",
) {
    private val keywords = keywords.split(' ', '\n').filter { it.isNotEmpty() }.toSet()

    fun lineCommentAt(s: String, i: Int): Boolean =
        lineComments.any { s.startsWith(it, i) } && (!looseText || i == 0 || s[i - 1].isWhitespace())

    fun quoteAt(s: String, i: Int): Quote? =
        quotes.firstOrNull { s.startsWith(it.open, i) }
            ?.takeIf { (it.afterWord && !looseText) || i == 0 || !s[i - 1].isLetterOrDigit() }

    /** A member (`event.default`, `obj.in`) is a name even when it spells a keyword. */
    fun isKeyword(s: String, start: Int, end: Int): Boolean {
        if (start > 0 && s[start - 1] == '.') return false
        val word = s.substring(start, end)
        return (if (ignoreCase) word.lowercase() else word) in keywords
    }
}

/**
 * The languages [Highlight] colours, by the fence's language word and its common aliases. Keyword sets leave out
 * soft keywords that are everyday names (Kotlin `data`, `open`, `value`; TypeScript `type`) — a name painted as a
 * keyword reads worse than a keyword left plain.
 */
internal object CodeLanguages {
    private val DOUBLE = Quote("\"")
    private val SINGLE = Quote("'")
    private val SINGLE_RAW = Quote("'", escapes = false)
    private val JS_QUOTES = arrayOf(Quote("`", multiline = true, template = "\${"), DOUBLE, Quote("'", afterWord = false))

    private const val C = """
        auto break case char const continue default do double else enum extern float for goto if inline int long
        register restrict return short signed sizeof static struct switch typedef union unsigned void volatile while
        bool true false NULL"""
    private const val CPP = """
        alignas alignof and asm catch class concept constexpr consteval constinit const_cast co_await co_return
        co_yield decltype delete dynamic_cast explicit export final friend mutable namespace new noexcept not nullptr
        operator or override private protected public reinterpret_cast requires static_assert static_cast template
        this thread_local throw try typeid typename using virtual"""
    private const val CSHARP = """
        abstract as async await base bool break byte case catch char checked class const continue decimal default
        delegate do double else enum event explicit extern false finally fixed float for foreach goto if implicit in
        int interface internal is lock long namespace new null object operator out override params private protected
        public readonly ref return sbyte sealed short sizeof stackalloc static string struct switch this throw true try
        typeof uint ulong unchecked unsafe ushort using var virtual void volatile while"""
    private const val GO = """
        break case chan const continue default defer else fallthrough for func go goto if import interface map package
        range return select struct switch type var true false nil iota"""
    private const val JAVA = """
        abstract assert boolean break byte case catch char class const continue default do double else enum extends
        final finally float for goto if implements import instanceof int interface long native new package private
        protected public return short static strictfp super switch synchronized this throw throws transient try var
        void volatile while true false null"""
    private const val JS = """
        async await break case catch class const continue debugger default delete do else export extends finally for
        function if import in instanceof let new of return static super switch this throw try typeof var void while
        with yield true false null undefined"""
    private const val TS = """
        abstract any as boolean declare enum implements interface is keyof namespace never number private protected
        public readonly satisfies string unknown"""
    private const val KOTLIN = """
        as break class continue do else false for fun if in interface is null object package return super this throw
        true try typealias typeof val var when while abstract catch companion const constructor crossinline enum final
        finally import infix init inline internal lateinit noinline operator override private protected public reified
        sealed suspend tailrec vararg"""
    private const val RUST = """
        as async await break const continue crate dyn else enum extern false fn for if impl in let loop match mod move
        mut pub ref return self Self static struct super trait true type unsafe use where while"""
    private const val SWIFT = """
        associatedtype as async await break case catch class continue default defer deinit do else enum extension
        fallthrough false fileprivate for func guard if import in init inout internal is let nil operator private
        protocol public repeat rethrows return self Self static struct subscript super switch throw throws true try
        typealias var where while"""
    private const val PYTHON = """
        and as assert async await break class continue def del elif else except finally for from global if import in
        is lambda nonlocal not or pass raise return try while with yield True False None"""
    private const val SHELL = "if then else elif fi for while until do done case esac in function select return local export readonly declare unset"
    private const val SQL = """
        add all alter and as asc begin between by cascade case check column commit constraint create cross default
        delete desc distinct drop else end exists false foreign from full group having if in index inner insert into is
        join key left like limit not null offset on or order outer primary references replace returning right rollback
        select set table then true union unique update values view when where with"""

    private fun cLike(keywords: String, vararg quotes: Quote, charLiterals: Boolean = true) =
        Syntax(keywords, listOf("//"), "/*" to "*/", quotes.toList(), charLiterals)

    private val BY_NAME: Map<String, Syntax> = listOf(
        "kotlin kt kts" to cLike(KOTLIN, Quote("\"\"\"", escapes = false, multiline = true, template = "\${"), Quote("\"", template = "\${")),
        "java" to cLike(JAVA, Quote("\"\"\"", multiline = true), DOUBLE),
        "javascript js jsx mjs" to cLike(JS, *JS_QUOTES, charLiterals = false),
        "typescript ts tsx" to cLike("$JS $TS", *JS_QUOTES, charLiterals = false),
        "c h" to cLike(C, DOUBLE),
        "cpp c++ cc cxx hpp" to cLike("$C $CPP", DOUBLE),
        // @"C:\" is a verbatim string: the backslash is a character, "" the only escape (read as two strings — same colour)
        "csharp cs c#" to cLike(CSHARP, Quote("@\"", "\"", escapes = false), DOUBLE),
        "go golang" to cLike(GO, Quote("`", escapes = false, multiline = true), DOUBLE),
        "rust rs" to cLike(RUST, DOUBLE),
        "swift" to cLike(SWIFT, Quote("\"\"\"", multiline = true, template = "\\("), Quote("\"", template = "\\("), charLiterals = false),
        "python py python3" to Syntax(
            PYTHON, listOf("#"), quotes = listOf(Quote("\"\"\"", multiline = true), Quote("'''", multiline = true), DOUBLE, SINGLE),
        ),
        "bash sh zsh shell console" to Syntax(
            SHELL, listOf("#"), quotes = listOf(DOUBLE, SINGLE_RAW), looseText = true, wordChars = "-./",
        ),
        "json" to Syntax("true false null", quotes = listOf(DOUBLE)),
        "yaml yml" to Syntax("true false null yes no", listOf("#"), quotes = listOf(DOUBLE, SINGLE_RAW), looseText = true, ignoreCase = true),
        "toml ini" to Syntax(
            "true false", listOf("#", ";"),
            quotes = listOf(Quote("\"\"\"", multiline = true), Quote("'''", escapes = false, multiline = true), DOUBLE, SINGLE_RAW),
            looseText = true, ignoreCase = true,
        ),
        "sql" to Syntax(SQL, listOf("--"), "/*" to "*/", listOf(SINGLE_RAW), ignoreCase = true),
    ).flatMap { (names, syntax) -> names.split(' ').map { it to syntax } }.toMap()

    /** [name] in lower case. */
    fun syntax(name: String): Syntax? = BY_NAME[name]
}
