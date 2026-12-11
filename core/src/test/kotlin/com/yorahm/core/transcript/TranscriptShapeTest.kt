package com.yorahm.core.transcript

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** D157 B: Copy shape hands over a line's shape, never its words, in the form a test sample takes. */
class TranscriptShapeTest {
    // The report's frame; the app gives its own words from strings (D161).
    private val words = object : TranscriptShape.ReportWords {
        override fun why(why: TranscriptShape.OddWhy) = why.toString()
        override fun header(lines: Int) = "header $lines"
        override val textLeftOut = "text left out"
        override fun lines(n: Int) = "$n lines"
        override val notJson = "(not JSON)"
    }

    private val secrets = listOf("비밀번호1234", "sk-live-abc", "/home/someone/private", "내 계좌 번호", "main-secret-branch", "도구 결과 내용")

    // A record of each sort the helper lets through, words replaced by the secrets above.
    private val lines = listOf(
        """{"type":"user","cwd":"/home/someone/private","gitBranch":"main-secret-branch","version":"2.1.334","uuid":"u1","message":{"role":"user","content":"비밀번호1234"}}""",
        """{"type":"user","message":{"role":"user","content":"<channel source=\"plugin:telegram:telegram\" chat_id=\"77\" user=\"me\">내 계좌 번호</channel>"},"isMeta":true}""",
        """{"type":"user","message":{"role":"user","content":"<command-name>/model</command-name>\n<command-message>sk-live-abc</command-message>"}}""",
        """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"도구 결과 내용","is_error":false}]}}""",
        """{"type":"assistant","version":"2.1.334","message":{"id":"m1","model":"claude-opus-5-5","content":[{"type":"text","text":"내 계좌 번호"},""" +
            """{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"cat /home/someone/private","description":"sk-live-abc"}}],"usage":{"input_tokens":3}}}""",
        """{"type":"attachment","version":"2.1.334","attachment":{"type":"queued_command","prompt":[{"type":"text","text":"비밀번호1234"},{"type":"image","source":{"type":"base64","media_type":"image/jpeg"}}]}}""",
        """{"type":"attachment","attachment":{"type":"queued_command","prompt":"<task-notification>\n<summary>sk-live-abc</summary>\n</task-notification>"}}""",
        // a new kind whose keys are data: a path and a sentence as keys
        """{"type":"brand-new","files":{"/home/someone/private/a.txt":{"size":3},"내 계좌 번호 메모":"x"}}""",
    )

    @Test
    fun `no word of the conversation survives, neither in a shape nor in the report`() {
        val shapes = lines.map { TranscriptShape.of(it)!! }
        val report = TranscriptShape.report(lines.map { it to HelperLine.Unreadable(0, "x") }, words)
        for (s in secrets) {
            assertTrue(shapes.none { s in it }, "$s in a shape")
            assertFalse(s in report, "$s in the report")
        }
        assertTrue("\"version\":\"2.1.334\"" in shapes[0] && "\"name\":\"Bash\"" in shapes[4]) // what is kept
        assertEquals("""{"type":"brand-new","files":{"k1":{"size":3},"k2":"x"}}""", shapes.last())
    }

    @Test
    fun `the app's shape is the shape tools-transcript-shapes makes - a pasted shape goes into a sample as it is`() {
        if (!FakeHome.available) return
        val tool = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/transcript-shapes.py") }.first { it.exists() }
        val script = "import importlib.util,json,sys\n" +
            "s=importlib.util.spec_from_file_location('shapes',sys.argv[1]);m=importlib.util.module_from_spec(s);s.loader.exec_module(m)\n" +
            "for l in sys.stdin: print(m.one(json.loads(l)))"
        val p = ProcessBuilder("python3", "-I", "-c", script, tool.path).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        p.outputStream.bufferedWriter().use { w -> lines.forEach { w.write(it); w.write("\n") } }
        val python = p.inputStream.bufferedReader().readLines()
        assertTrue(p.waitFor(30, TimeUnit.SECONDS))
        assertEquals(python, lines.map { TranscriptShape.of(it) })
    }

    @Test
    fun `a shape reads back as the same kind of line - what the parser makes of it does not change`() {
        fun kinds(line: String) = when (val l = TranscriptParser.parse(line.replaceFirst("{", """{"sctOffset":1,"""))) {
            is HelperLine.Record -> l.entries.map { e -> if (e is Entry.UserText) "user:${e.via}" else e::class.simpleName } to l.salvaged
            else -> listOf(l::class.simpleName) to false
        }
        for (line in lines) assertEquals(kinds(line), kinds(TranscriptShape.of(line)!!), line)
        // The helper's sctOffset is not part of the shape: the sample gets its own.
        assertFalse("sctOffset" in TranscriptShape.of("""{"sctOffset":12,"type":"user","message":{"content":"x"}}""")!!)
    }

    @Test
    fun `kinds of odd line - a queued message with pictures, one group per kind, the version said once`() {
        val alpha = """{"type":"attachment","version":"2.1.334","attachment":{"type":"queued_command","prompt":[{"type":"text","text":"사진"},{"type":"image"},{"type":"image"}]}}"""
        assertEquals("attachment/queued_command/[text,image]", TranscriptShape.signature(alpha))
        assertEquals("user/{text,type}", TranscriptShape.signature("""{"type":"user","message":{"content":{"type":"text","text":"x"}}}"""))
        assertEquals("bad-json", TranscriptShape.signature("""{"sct":"bad","sctOffset":4}"""))
        val odd = listOf(
            alpha to HelperLine.Unreadable(0, "attachment"),
            alpha.replace("사진", "다른 말") to HelperLine.Unreadable(100, "attachment"),
            """{"type":"user","version":"2.1.335","message":{"content":[{"type":"text","text":"x"},{"type":"poll"}]}}""" to HelperLine.Record(200, emptyList(), skipped = 1),
            """{"type":"user","message":{"content":"x"}}""" to HelperLine.Record(300, emptyList()), // read fine: not reported
        )
        assertEquals(
            listOf(TranscriptShape.OddWhy.Unreadable to 2, TranscriptShape.OddWhy.Skipped(1) to 1),
            TranscriptShape.groups(odd).map { it.why to it.count },
        )
        val report = TranscriptShape.report(odd, words)
        assertTrue(report.startsWith("header 3 (Claude Code 2.1.334, 2.1.335)\ntext left out\n"), report)
        assertTrue("1. Unreadable · attachment/queued_command/[text,image] · 2 lines\n" in report, report)
    }
}
