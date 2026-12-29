package com.yorahm.core.transcript

import com.yorahm.core.hc.LaunchSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CodexTranscriptTest {
    @Test
    fun `Codex launch choices round trip with their own flags`() {
        val launch = LaunchSpec("codex", "gpt-6.2-sol", "ultra", "approveForMe", extra = "--no-alt-screen")
        assertEquals("codex --no-daemon --model gpt-6.2-sol -c model_reasoning_effort=ultra --approve-for-me --no-alt-screen", launch.line())
        assertEquals(launch, LaunchSpec.parse(launch.line()))
        assertEquals("claude --model opus --effort high", LaunchSpec(model = "opus", effort = "high").line())
    }

    @Test
    fun `each active usage window retains its own reset time`() {
        val batch = assertNotNull(CodexTranscript.parseAccountUsage("""
            {"defaultProfile":"default","profiles":{},"terminals":{},"recent":{"t1":{"limits":[
                {"used_percent":18,"window_minutes":10080,"resets_at":6000},
                {"used_percent":99,"window_minutes":300,"resets_at":1000},
                {"used_percent":32,"window_minutes":300,"resets_at":2000}
            ]}}}
        """.trimIndent()))
        val report = batch.recent.getValue("t1")

        assertEquals(CodexTranscript.ActiveLimit(18, 6000), report.activeWindow(10080, 1_000_000))
        assertEquals(CodexTranscript.ActiveLimit(32, 2000), report.activeWindow(300, 1_000_000))
        assertNull(report.activeWindow(300, 2_000_000))
    }

    @Test
    fun `what has ended a turn without an answer is a note of its own before the time that the turn took`() {
        fun row(offset: Long, kind: String, text: String? = null, ms: Long? = null) = CodexTranscript.Row(offset, kind, text = text, ms = ms, at = "2026-12-23T05:39:00Z")
        val limit = "You’ve hit your usage limit. Try again at 11:33 AM."
        val items = fold(listOf(row(5, "user", "Compute"), row(7, "took", limit, ms = 900), row(9, "interrupted", "budget reached"), row(11, "failed", limit), row(13, "took", ms = 100), row(15, "took", " ")).map { it.record() })
        assertEquals(
            listOf(
                ChatItem.User("5.0", "Compute", null),
                ChatItem.Note("7.0", limit, NoteKind.FAILED), ChatItem.Took("7.1", 900, 1798004340000),
                ChatItem.Note("9.0", "", NoteKind.INTERRUPTED), ChatItem.Note("9.1", "budget reached", NoteKind.FAILED),
                ChatItem.Note("11.0", limit, NoteKind.FAILED), ChatItem.Took("13.0", 100, 1798004340000),
            ),
            items,
        )
    }

    @Test
    fun `only available summaries enter the expanded tool group and the window stays separate from limits`() {
        val page = assertNotNull(CodexTranscript.parse("""
            {"state":"ready","id":"01234567-89ab-cdef-0123-456789abcdef","rows":[
                {"offset":5,"kind":"user","text":"Compute"},
                {"offset":7,"kind":"thinking","text":"Compare the two numbers."},
                {"offset":9,"kind":"thinking"},
                {"offset":11,"kind":"tool","id":"cmd","name":"Bash","text":"echo 1","result":"1"},
                {"offset":20,"kind":"assistant","text":"1"},
                {"offset":22,"kind":"usage","tokens":120,"window":1000,"limits":[
                    {"used_percent":31.5,"window_minutes":300,"resets_at":1796710000}
                ]}
            ]}
        """.trimIndent()))
        val items = fold(page.rows.map(CodexTranscript.Row::record))
        assertIs<ChatItem.User>(items[0])
        val thoughts = assertIs<ChatItem.Tools>(items[1])
        assertEquals(2, thoughts.thinking)
        assertEquals(listOf("Compare the two numbers."), thoughts.summaries)
        assertEquals("1", thoughts.steps.single().result)
        assertIs<ChatItem.Assistant>(items[2])
        assertEquals(1000L, page.rows.last().window)
        assertEquals(31.5, page.rows.last().limits.single().used)
    }

    @Test
    fun `a person's pictures - Codex's image parts become the message's pictures, its words stay (D233)`() {
        val script = CodexTranscript::class.java.getResource("codex.py")!!.readText()
        val check = """
import json, sys
ns = {'__name__': 'codex_test'}
exec(compile(sys.stdin.read(), 'codex.py', 'exec'), ns)
# The shape of a real line (Codex 0.178, 2026-12-18): each picture in its own parts, then the words.
row = ns['record']({'type': 'response_item', 'payload': {'type': 'message', 'role': 'user', 'id': 'u1', 'content': [
    {'type': 'input_text', 'text': '<image name=[Image #1] path="/tmp/codex-clipboard-A.jpg">'},
    {'type': 'input_image', 'image_url': 'data:image/jpeg;base64,xx'},
    {'type': 'input_text', 'text': '</image>'},
    {'type': 'input_text', 'text': '<image name=[Image #2] path="/tmp/codex-clipboard-B.png">'},
    {'type': 'input_image', 'image_url': 'data:image/png;base64,xx'},
    {'type': 'input_text', 'text': '</image>'},
    {'type': 'input_text', 'text': '[Image #1] [Image #2] 두 장'}]}}, False)
assert row == {'kind': 'user', 'id': 'u1', 'text': '[Image #1] [Image #2] 두 장', 'pictures': ['/tmp/codex-clipboard-A.jpg', '/tmp/codex-clipboard-B.png']}, row
plain = ns['record']({'type': 'response_item', 'payload': {'type': 'message', 'role': 'user', 'content': [{'type': 'input_text', 'text': 'hi'}]}}, False)
assert plain == {'kind': 'user', 'id': None, 'text': 'hi'}, plain
print('ok')
"""
        val p = ProcessBuilder("python3", "-c", check).redirectErrorStream(true).start()
        p.outputStream.use { it.write(script.toByteArray()) }
        val out = p.inputStream.bufferedReader().readText()
        kotlin.test.assertEquals("ok", out.trim(), out)
        val row = CodexTranscript.Row(offset = 0, kind = "user", text = "[Image #1] 두 장", pictures = listOf("/tmp/codex-clipboard-A.jpg"))
        val items = fold(listOf(row.record()))
        kotlin.test.assertEquals(listOf("/tmp/codex-clipboard-A.jpg"), (items.single() as ChatItem.User).pictures)
    }

    @Test
    fun `a conversation is linked by typing status into an empty input box alone, at effort Ultra and under stars too (D201)`() {
        if (!FakeHome.available) return
        fun typed(screen: String): Pair<Boolean, String?> {
            val home = FakeHome()
            home.recordingHc(mapOf(
                "get" to """{"state":"live","foreground":{"name":"codex","pid":${ProcessHandle.current().pid()}},"status":{"state":"idle"}}""",
                "read" to "{\"text\":" + kotlinx.serialization.json.JsonPrimitive(screen) + "}",
            ))
            val why = Regex("\"why\":\"([a-z-]+)\"").find(home.run(CodexTranscript.link("t5")).joinToString())?.groupValues?.get(1)
            return home.hcCalls.any { it.startsWith("[\"keys\",\"t5\",\"/\",\"s\"") } to why
        }
        val foot = "\n\n  gpt-6.3-astra ultra · ~/demo\n  ? for shortcuts"
        // The fake terminal never opens the page, which is waited for: all at once.
        listOf("› Ask Codex to do anything", "» Ask Codex to do anything", "»", "›⠁Ask Codex to do anything         ⠈      ⠁").parallelStream().forEach { box ->
            assertEquals(true to "codex-link-failed", typed("• Done.\n\n$box$foot"), box)
        }
        val asking = "• Done.          Enable full access?\n\n               › 1. Yes, continue anyway\n                 2. Cancel\n\n› Ask Codex to do anything$foot"
        for (other in listOf("• Done.\n\n» fix the login page$foot", "• Done.\n\n! ls$foot", "  Experimental features\n\n› [x] Server network_proxy\n\n  space toggle · enter save · esc cancel", asking)) {
            assertEquals(false to "codex-link-busy", typed(other), other)
        }
    }

    @Test
    fun `the conversation of a Codex that hides what it has open is found by the lock it holds on it`() {
        if (!FakeHome.available) return
        val id = "01a2a168-1c41-7872-b9bc-128f8829b345"
        val record = """{"type":"session_meta","payload":{"id":"$id","cwd":"/home/user/demo","source":"cli","thread_source":"user"}}
            |{"type":"response_item","payload":{"type":"message","role":"user","content":[{"type":"input_text","text":"hello there"}]}}
            |""".trimMargin()
        for (own in listOf(".codex", "work/codex")) for (hidden in listOf(true, false)) for (launcher in listOf(false, hidden).distinct()) {
            val home = FakeHome()
            val file = home.file("$own/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$id.jsonl", record)
            fun read(pid: Long): CodexTranscript.Page? {
                // hc cannot see one that hides itself either, and names no program for its terminal (0.1.23).
                val program = if (hidden) "" else ""","foreground":{"name":"codex","pid":$pid,"argv":["codex","--no-daemon"]}"""
                home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid$program,"status":{"app":"codex","state":"idle"}}"""))
                return CodexTranscript.parse(home.run(CodexTranscript.page("t5", null, -1)).joinToString("\n"))
            }
            val page = if (hidden) home.hiding(listOf(file), home.dir.resolve(own), launcher, block = ::read) else home.holding(listOf(file), block = ::read)
            assertEquals(if (hidden || own == ".codex") id to true else null to false, page?.id to page?.rows.orEmpty().any { "hello there" in it.toString() }, "$own hidden=$hidden launcher=$launcher $page")
            // Another talk has begun and has no record yet: it can be the one in front, the old one is not shown in its place.
            if (hidden) assertEquals("empty", home.hiding(listOf(file), home.dir.resolve(own), launcher, begun = true, block = ::read)?.state, own)
        }
        // A shell's settings have named the home: nothing around Codex has the name. It is looked for two folders deep.
        for ((own, found) in listOf("codex" to true, "work/codex" to true, "far/work/codex" to false)) {
            val home = FakeHome()
            val file = home.file("$own/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$id.jsonl", record)
            val page = home.hiding(listOf(file), home.dir.resolve(own), around = home.dir.resolve("elsewhere")) { pid ->
                home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
                CodexTranscript.parse(home.run(CodexTranscript.page("t5", null, -1)).joinToString("\n"))
            }
            assertEquals(if (found) id else null, page?.id, "$own $page")
        }
    }
}
