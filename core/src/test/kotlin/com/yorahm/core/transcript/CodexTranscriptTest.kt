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
}
