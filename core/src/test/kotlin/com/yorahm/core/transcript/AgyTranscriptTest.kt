package com.yorahm.core.transcript

import com.yorahm.core.hc.LaunchSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgyTranscriptTest {
    @Test
    fun `AGY launch choices round trip with their own flags without affecting Claude or Codex`() {
        val modes = listOf("auto", "accept-edits", "plan", "sandbox", "dangerously-skip-permissions")
        for (mode in modes) {
            val launch = LaunchSpec("agy", "gemini-4-neon-medium", "medium", mode, extra = "--add-dir /tmp")
            val parsed = LaunchSpec.parse(launch.line())
            assertEquals(launch, parsed, launch.line())
        }
        assertEquals(
            "agy --model gemini-4-carbon-low --effort low --mode accept-edits",
            LaunchSpec("agy", "gemini-4-carbon-low", "low", "accept-edits").line(),
        )
        assertEquals(
            "agy --dangerously-skip-permissions",
            LaunchSpec("agy", permissionMode = "dangerously-skip-permissions").line(),
        )
        assertEquals("claude --model opus --effort high", LaunchSpec(model = "opus", effort = "high").line())
        assertEquals(
            "codex --no-daemon --model gpt-6.2-sol -c model_reasoning_effort=high --approve-for-me",
            LaunchSpec("codex", "gpt-6.2-sol", "high", "approveForMe").line(),
        )
    }

    @Test
    fun `AGY multi-group usage preserves active windows and null reset when 100 percent remaining`() {
        val batch = assertNotNull(
            AgyTranscript.parseAccountUsage(
                """
                {"defaultProfile":"p1","profiles":{"p1":{"status":"ready","groups":[
                    {"name":"Gemini Models","buckets":[
                        {"id":"gemini-weekly","name":"Weekly Limit Remaining","window":"weekly","used_percent":2.5,"resets_at":6000},
                        {"id":"gemini-5h","name":"Five Hour Limit Remaining","window":"5h","used_percent":4.0,"resets_at":2000}
                    ]},
                    {"name":"Claude and GPT models","buckets":[
                        {"id":"3p-weekly","name":"Weekly Limit Remaining","window":"weekly","used_percent":0.0},
                        {"id":"3p-5h","name":"Five Hour Limit Remaining","window":"5h","used_percent":0.0}
                    ]}
                ]}},"terminals":{"t1":"p1"}}
                """.trimIndent(),
            ),
        )
        val groups = batch.profiles.getValue("p1").groups
        assertEquals(2, groups.size)
        val gemini = groups[0]
        assertEquals(AgyTranscript.ActiveBucket("gemini-weekly", "Weekly Limit Remaining", "weekly", 2, 6000), gemini.activeBucket("weekly", 1_000_000))
        assertEquals(AgyTranscript.ActiveBucket("gemini-5h", "Five Hour Limit Remaining", "5h", 4, 2000), gemini.activeBucket("5h", 1_000_000))
        assertNull(gemini.activeBucket("5h", 2_000_000))

        val thirdParty = groups[1]
        assertEquals(AgyTranscript.ActiveBucket("3p-weekly", "Weekly Limit Remaining", "weekly", 0, null), thirdParty.activeBucket("weekly", 1_000_000))
        assertEquals(AgyTranscript.ActiveBucket("3p-5h", "Five Hour Limit Remaining", "5h", 0, null), thirdParty.activeBucket("5h", 1_000_000))
    }

    @Test
    fun `AGY transcript rows fold into user, thinking summary, tools and assistant messages`() {
        val page = assertNotNull(
            AgyTranscript.parse(
                """
                {"state":"ready","id":"01234567-89ab-cdef-0123-456789abcdef","from":0,"to":200,"rows":[
                    {"offset":0,"part":0,"kind":"user","id":"0","text":"Check status"},
                    {"offset":50,"part":0,"kind":"thinking","id":"1","text":"Inspecting git status first.","model":"gemini-4-neon-medium","effort":"medium"},
                    {"offset":50,"part":1,"kind":"tool","id":"1:0","name":"run_command","text":"git status","model":"gemini-4-neon-medium","effort":"medium"},
                    {"offset":120,"part":0,"kind":"result","id":"2","text":"nothing to commit","error":false},
                    {"offset":160,"part":0,"kind":"assistant","id":"3","text":"Working tree is clean.","model":"gemini-4-neon-medium","effort":"medium"}
                ]}
                """.trimIndent(),
            ),
        )
        val items = fold(AgyTranscript.foldRecords(page.rows))
        val user = assertIs<ChatItem.User>(items[0])
        assertEquals("Check status", user.text)
        val tools = assertIs<ChatItem.Tools>(items[1])
        assertEquals(1, tools.thinking)
        assertEquals(listOf("Inspecting git status first."), tools.summaries)
        assertEquals("run_command", tools.steps.single().name)
        val assistant = assertIs<ChatItem.Assistant>(items[2])
        assertEquals("Working tree is clean.", assistant.text)
        assertEquals(items.size, items.map { it.key }.distinct().size)
        assertEquals("Gemini 4 Neon", AgyTranscript.displayModel("gemini-4-neon-medium"))
        assertEquals("Orchestrator (Neon)", AgyTranscript.displayModel("gemini-pro-orchestrator-neon"))
    }

    @Test
    fun `under each answer that ends a turn stands how long that took and when it came (D21)`() {
        fun row(offset: Int, kind: String, second: Int, part: Int = 0) = AgyTranscript.Row(offset.toLong(), part, kind, "$offset:$part", "run", "words", at = "2026-12-25T01:00:%02dZ".format(second))
        val start = java.time.Instant.parse("2026-12-25T01:00:00Z").toEpochMilli()
        fun times(vararg rows: AgyTranscript.Row) = fold(AgyTranscript.foldRecords(rows.toList())).filterIsInstance<ChatItem.Took>().map { it.ms to it.atMs?.let { at -> (at - start) / 1000 } }
        val turn = arrayOf(row(10, "user", 5), row(20, "assistant", 9), row(20, "tool", 9, part = 1), row(30, "result", 12), row(40, "assistant", 17))
        assertEquals(listOf<Pair<Long?, Long?>>(12_000L to 17), times(*turn), "what it says before a tool is no end")
        assertEquals(emptyList(), times(*turn.dropLast(1).toTypedArray()), "it still works")
        assertEquals(listOf<Pair<Long?, Long?>>(null to 17), times(*turn.drop(1).toTypedArray()), "it began on an earlier page: only when it came")
        assertEquals(listOf<Pair<Long?, Long?>>(12_000L to 17, 5_000L to 55), times(*turn, row(50, "thinking", 50), row(60, "assistant", 55)), "it was woken again without a person")
        assertEquals(emptyList(), times(row(10, "user", 5), AgyTranscript.Row(20, 0, "assistant", "a", null, "words")), "a record without times")
    }

    @Test
    fun `same-offset thinking, tool calls and assistant reply produce unique LazyColumn keys (D236)`() {
        val page = assertNotNull(
            AgyTranscript.parse(
                """
                {"state":"ready","id":"01234567-89ab-cdef-0123-456789abcdef","from":0,"to":400,"rows":[
                    {"offset":0,"part":0,"kind":"user","id":"0","text":"Report and run"},
                    {"offset":100,"part":0,"kind":"thinking","id":"1","text":"Plan next steps","model":"gemini-4-neon-medium","effort":"medium"},
                    {"offset":100,"part":1,"kind":"tool","id":"1:0","name":"run_command","text":"echo 1","model":"gemini-4-neon-medium","effort":"medium"},
                    {"offset":100,"part":2,"kind":"assistant","id":"1","text":"First report before running tools.","model":"gemini-4-neon-medium","effort":"medium"},
                    {"offset":250,"part":0,"kind":"thinking","id":"2","text":"Done","model":"gemini-4-neon-medium","effort":"medium"},
                    {"offset":250,"part":1,"kind":"assistant","id":"2","text":"Final answer.","model":"gemini-4-neon-medium","effort":"medium"}
                ]}
                """.trimIndent(),
            ),
        )
        val items = fold(AgyTranscript.foldRecords(page.rows))
        assertEquals(5, items.size, "no times on record, so none is shown")
        assertEquals(items.size, items.map { it.key }.distinct().size, "duplicate keys: ${items.map { it.key }}")
        assertIs<ChatItem.Tools>(items[1])
        assertIs<ChatItem.Assistant>(items[2])
        assertIs<ChatItem.Tools>(items[3])
        assertIs<ChatItem.Assistant>(items[4])
    }

    @Test
    fun `agy python helper parses transcript entries, models and usage json safely`() {
        val script = AgyTranscript::class.java.getResource("agy.py")!!.readText()
        val quota = java.io.File(AgyTranscript::class.java.getResource("agy_quota.py")!!.toURI())
        val testCode = """
import json, sys, types
ns = {}
exec(compile(${'"'}${'"'}${'"'}${script.replace("\\", "\\\\").replace("\"\"\"", "\\\"\\\"\\\"")}${'"'}${'"'}${'"'}, 'agy.py', 'exec'), ns)

# 1. User request unwrapping
user = ns['records']({'type': 'USER_INPUT', 'step_index': 0, 'content': '<USER_REQUEST>\nHello AGY\n</USER_REQUEST>\n<ADDITIONAL_METADATA>time</ADDITIONAL_METADATA>'})
assert len(user) == 1 and user[0]['kind'] == 'user' and user[0]['text'] == 'Hello AGY', user
assert 'pictures' not in user[0], user

# 1b. D233: pictures sent with a message, as agy 1.6.0 keeps them (media uris of its uploaded copies)
sent = ns['records']({'type': 'USER_INPUT', 'step_index': 9, 'content': '<USER_REQUEST>\n두 장\n</USER_REQUEST>\n<ADDITIONAL_METADATA>\nThe user has uploaded 2 image(s)\n</ADDITIONAL_METADATA>',
    'media': [{'mime_type': 'image/jpeg', 'uri': '/h/brain/c/.user_uploaded/uploaded_media_0_1.jpg'},
              {'mime_type': 'image/png', 'uri': '/h/brain/c/.user_uploaded/uploaded_media_1_1.png'},
              {'mime_type': 'application/pdf', 'uri': '/h/x.pdf'}]})
assert sent[0]['text'] == '두 장' and sent[0]['pictures'] == ['/h/brain/c/.user_uploaded/uploaded_media_0_1.jpg', '/h/brain/c/.user_uploaded/uploaded_media_1_1.png'], sent

# 2. Planner response with thinking + tool_calls + assistant content
planner = ns['records']({
    'type': 'PLANNER_RESPONSE', 'step_index': 1, 'model': 'gemini-4-carbon-low',
    'input_tokens': 100, 'cache_read_tokens': 50, 'output_tokens': 25,
    'thinking': 'Check file', 'tool_calls': [{'name': 'read_file', 'args': {'Path': '/tmp/a.txt'}}],
    'content': 'Done.'
})
assert [r['kind'] for r in planner] == ['thinking', 'tool', 'assistant'], planner
assert planner[0]['effort'] == 'low' and planner[0]['tokens'] == 175
assert planner[1]['name'] == 'read_file' and planner[1]['text'] == '/tmp/a.txt'

# 3. Generic tool result with non-zero exit code
res = ns['records']({'type': 'GENERIC', 'step_index': 2, 'exit_code': 1, 'content': 'boom'})
assert len(res) == 1 and res[0]['kind'] == 'result' and res[0]['error'] is True

ns['COMMANDS'] = {}
exec(compile(open('$quota').read(), 'agy_quota.py', 'exec'), ns)
# 4. Models parser strips spinner/ANSI lines and handles both piped tab and TTY spaces
models = ns['parse_models_text']('\r⠋ Fetching available models...\rgemini-4-neon-medium\tGemini 4 Neon (Medium)\nclaude-opus-5-5-high   Claude Opus 5.5 (High)\n')
assert len(models) == 2 and models[0]['id'] == 'gemini-4-neon-medium' and models[1]['label'] == 'Claude Opus 5.5 (High)', models

# 5. Usage JSON parser handles remaining_fraction, missing reset_time and leading stdout noise
usage = ns['parse_usage_json']('\r⠋ Fetching usage...\nI1217 log line\n' + json.dumps({
    'status': 'SUCCESS',
    'command': {'name': 'usage', 'data': {'groups': [
        {'name': 'Gemini Models', 'buckets': [
            {'id': 'gemini-weekly', 'name': 'Weekly Limit Remaining', 'window': 'weekly', 'remaining_fraction': 0.96, 'reset_time': '2026-12-21T22:02:49Z'},
            {'id': 'gemini-5h', 'name': 'Five Hour Limit Remaining', 'window': '5h', 'remaining_fraction': 1.0}
        ]}
    ]}}
}))
assert usage['status'] == 'ready'
b0, b1 = usage['groups'][0]['buckets']
assert b0['used_percent'] == 4.0 and isinstance(b0['resets_at'], int)
assert b1['used_percent'] == 0.0 and 'resets_at' not in b1

# 6. clean_env strips SSH session variables while preserving HOME and PATH
cleaned = ns['clean_env']({'HOME': '/home/demo', 'PATH': '/usr/bin', 'SSH_CLIENT': '1.2.3.4 1 22', 'SSH_CONNECTION': '1.2.3.4 1 5.6.7.8 22', 'SSH_TTY': '/dev/pts/0'})
assert cleaned == {'HOME': '/home/demo', 'PATH': '/usr/bin'}, cleaned
print('OK')
        """.trimIndent()
        val proc = ProcessBuilder("python3", "-c", testCode).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals(0, proc.waitFor(), out)
        assertTrue(out.trim().endsWith("OK"), out)
    }
}
