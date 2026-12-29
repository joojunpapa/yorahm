package com.yorahm.core.transcript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConversationTest {
    private fun records(vararg lines: String) = lines.mapIndexed { i, l ->
        TranscriptParser.parse(l.replaceFirst("{", """{"sctOffset":${i * 100},""")) as HelperLine.Record
    }

    private fun user(text: String, meta: Boolean = false) = """{"type":"user","isMeta":$meta,"message":{"role":"user","content":${q(text)}}}"""
    private fun text(msg: String, text: String) = """{"type":"assistant","message":{"id":"$msg","content":[{"type":"text","text":${q(text)}}]}}"""
    private fun think(msg: String) = """{"type":"assistant","message":{"id":"$msg","content":[{"type":"thinking","thinking":""}]}}"""
    private fun use(msg: String, id: String, name: String, input: String) =
        """{"type":"assistant","message":{"id":"$msg","content":[{"type":"tool_use","id":"$id","name":"$name","input":$input}]}}"""
    private fun result(id: String, out: String, error: Boolean = false) =
        """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"$id","content":${q(out)},"is_error":$error}]}}"""
    private fun q(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    @Test
    fun `tool calls and thinking between two messages fold into one line, results join their call (D13)`() {
        val items = fold(records(
            user("고쳐줘"),
            think("m1"),
            use("m1", "a", "Bash", """{"command":"git status\nmore","description":"x"}"""),
            result("a", "clean"),
            use("m2", "b", "Read", """{"file_path":"/x/y.kt"}"""),
            result("b", "no such file", error = true),
            text("m3", "고쳤어"),
        ))
        assertEquals(3, items.size)
        val tools = items[1] as ChatItem.Tools
        assertEquals(1, tools.thinking)
        assertEquals(
            listOf(ToolStep("a", "Bash", "git status", "clean", false), ToolStep("b", "Read", "/x/y.kt", "no such file", true)),
            tools.steps,
        )
        assertEquals(ChatItem.Assistant("600.0", "고쳤어"), items[2])
    }

    @Test
    fun `text blocks of one message join, a tool call in between splits them`() {
        val items = fold(records(text("m1", "가"), text("m1", "나"), use("m1", "a", "Bash", "{}"), text("m1", "다")))
        assertEquals(listOf("가\n\n나", "다"), items.filterIsInstance<ChatItem.Assistant>().map { it.text })
    }

    @Test
    fun `channel messages show with their source, model-only notes do not`() {
        val tg = """<channel source="plugin:telegram:telegram" chat_id="1" message_id="9" user="1" ts="x">
2번 진행하자
</channel>"""
        val items = fold(records(user(tg, meta = true), user("<system-reminder>x</system-reminder>", meta = true), user("<local-command-caveat>x</local-command-caveat>")))
        assertEquals(listOf<ChatItem>(ChatItem.User("0.0", "2번 진행하자", "telegram")), items)
    }

    @Test
    fun `model-only notes written as blocks do not show either - a loaded skill, a picture's source path (2026-12-05)`() {
        fun blocks(meta: Boolean, vararg texts: String) = """{"type":"user","isMeta":$meta,"message":{"role":"user","content":[""" +
            texts.joinToString(",") { """{"type":"text","text":${q(it)}}""" } + "]}}"
        val items = fold(records(
            blocks(false, "[Image #1]이 사진 봐 줘"),
            blocks(true, "[Image: source: /home/user/sct-files/a.jpg]"),
            blocks(true, "Base directory for this skill: /tmp/skills/claude-api\n\n# Building LLM-Powered Applications"),
        ))
        assertEquals(listOf<ChatItem>(ChatItem.User("0.0", "[Image #1]이 사진 봐 줘", null, pictures = listOf("/home/user/sct-files/a.jpg"))), items)
    }

    @Test
    fun `a picture's source path becomes a card on the message it came with, never a message of its own (2026-12-17)`() {
        // The shape of a real line pair (Claude Code 2.1.336): the message with two image blocks, then the note.
        val message = """{"type":"user","imagePasteIds":[18,19],"message":{"role":"user","content":[""" +
            """{"type":"text","text":"[Image #18] [Image #19]두 장 봐 줘"},""" +
            """{"type":"image","source":{"type":"base64","media_type":"image/jpeg"}},{"type":"image","source":{"type":"base64","media_type":"image/jpeg"}}]}}"""
        val note = """{"type":"user","isMeta":true,"message":{"role":"user","content":[""" +
            """{"type":"text","text":"[Image: source: /home/u/sct-files/act/a.jpg]"},{"type":"text","text":"[Image: source: /home/u/sct-files/act/b.jpg]"}]}}"""
        val items = fold(records(message, note))
        assertEquals(1, items.size)
        val user = items.single() as ChatItem.User
        assertEquals(listOf("/home/u/sct-files/act/a.jpg", "/home/u/sct-files/act/b.jpg"), user.pictures)
        assertEquals("[Image #18] [Image #19]두 장 봐 줘\n[image]\n[image]", user.text)
        // On its own (its message on an earlier page) it shows nothing; mixed with other words it is a note, hidden.
        assertEquals(emptyList(), fold(records(note)))
        val mixed = """{"type":"user","isMeta":true,"message":{"role":"user","content":[{"type":"text","text":"[Image: source: /x.jpg]\nmore"}]}}"""
        assertEquals(listOf<ChatItem>(ChatItem.User("0.0", "a", null)), fold(records(user("a"), mixed)))
    }

    @Test
    fun `a message with pictures sent while Claude works shows, the pictures marked (2026-12-04)`() {
        // The helper's output for a real line, data already cut (transcript.py limit).
        val queued = """{"type":"attachment","attachment":{"type":"queued_command","prompt":[{"type":"text","text":"[Image #6] [Image #7]두 장 중에 어느 쪽이 나아?"},""" +
            """{"type":"image","source":{"type":"base64","media_type":"image/jpeg"}},{"type":"image","source":{"type":"base64","media_type":"image/jpeg"}}]}}"""
        val items = fold(records(text("m1", "답"), queued, user("<system-reminder>x</system-reminder>", meta = true)))
        assertEquals(ChatItem.User("100.0", "[Image #6] [Image #7]두 장 중에 어느 쪽이 나아?\n[image]\n[image]", null), items[1])
    }

    @Test
    fun `words in a shape the parser did not expect still show, marked changed (D157 A)`() {
        val lines = records(
            // a queued message whose prompt became an object holding blocks
            """{"type":"attachment","attachment":{"type":"queued_command","prompt":{"content":[{"type":"text","text":"사진 봐 줘"},{"type":"image","source":{}}]}}}""",
            // an answer whose content became a bare string
            """{"type":"assistant","message":{"id":"m1","content":"봤어"}}""",
            // a person's message whose content became one block instead of a list
            """{"type":"user","message":{"content":{"type":"text","text":"고마워"}}}""",
        )
        assertTrue(lines.all { it.salvaged })
        assertEquals(
            listOf<ChatItem>(
                ChatItem.User("0.0", "사진 봐 줘\n[image]", null, changed = true),
                ChatItem.Assistant("100.0", "봤어", changed = true),
                ChatItem.User("200.0", "고마워", null, changed = true),
            ),
            fold(lines),
        )
    }

    @Test
    fun `salvaging keeps the hiding rules and leaves tool calls out - with no words the line stays unreadable (D157 A)`() {
        val lines = records(
            // a model-only note in the new shape: counted, still hidden
            """{"type":"user","isMeta":true,"message":{"content":{"type":"text","text":"<system-reminder>x</system-reminder>"}}}""",
            // a Telegram message in the new shape: still from telegram
            """{"type":"user","message":{"content":{"type":"text","text":"<channel source=\"plugin:telegram:telegram\" chat_id=\"1\">안녕</channel>"}}}""",
            // a tool call's input text is not an answer
            """{"type":"assistant","message":{"id":"m2","content":{"blocks":[{"type":"tool_use","id":"t","name":"x","input":{"text":"보낼 글"}}],"text":"말"}}}""",
        )
        assertTrue(lines.all { it.salvaged })
        assertEquals(
            listOf<ChatItem>(ChatItem.User("100.0", "안녕", "telegram", changed = true), ChatItem.Assistant("200.0", "말", changed = true)),
            fold(lines),
        )
        val wordless = TranscriptParser.parse("""{"sctOffset":5,"type":"user","message":{"content":{"type":"text","value":"어디"}}}""")
        assertEquals(HelperLine.Unreadable(5, "user"), wordless)
        assertEquals(HelperLine.Unreadable(6, "brand-new"), TranscriptParser.parse("""{"sctOffset":6,"type":"brand-new","text":"x"}"""))
    }

    @Test
    fun `commands, compaction and background task notices become markers`() {
        val items = fold(records(
            user("<command-name>/clear</command-name>\n<command-message>clear</command-message>"),
            """{"type":"system","subtype":"compact_boundary","content":"Conversation compacted"}""",
            user("<task-notification>\n<task-id>b1</task-id>\n<summary>Background command done</summary>\n</task-notification>"),
            user("[Request interrupted by user for tool use]"),
        ))
        assertEquals(
            listOf(
                ChatItem.Marker("0.0", MarkerKind.COMMAND, "/clear"),
                ChatItem.Marker("100.0", MarkerKind.COMPACTED),
                ChatItem.Note("200.0", "Background command done"),
                ChatItem.Note("300.0", "", NoteKind.INTERRUPTED),
            ),
            items,
        )
    }

    @Test
    fun `slash commands written as system lines show like the user ones, colours removed (D119 B)`() {
        val items = fold(records(
            """{"type":"system","subtype":"local_command","content":"<command-name>/context</command-name>\n<command-message>context</command-message>\n<command-args></command-args>"}""",
            """{"type":"system","subtype":"local_command","content":"<local-command-stdout> \u001b[1mContext usage\u001b[22m\n\u001b[37m⛁ ⛀\u001b[39m  Haiku 5.5</local-command-stdout>"}""",
            """{"type":"system","subtype":"local_command","content":"<local-command-stdout></local-command-stdout>"}""",
        ))
        assertEquals(listOf(ChatItem.Marker("0.0", MarkerKind.COMMAND, "/context"), ChatItem.Note("100.0", "Context usage\n⛁ ⛀  Haiku 5.5")), items)
    }

    @Test
    fun `what a command printed reads as on the terminal - no backticks round a name, no XML, an error like any other`() {
        fun printed(text: String, by: String = "local-command-stdout") = user("<$by>$text</$by>")
        val notes = listOf(
            printed("Kept model as `Haiku 5.5`") to "Kept model as Haiku 5.5",
            printed("Set model to `\u001b[1mOpus 5.6 (default)\u001b[22m` for this session only") to "Set model to Opus 5.6 (default) for this session only",
            printed("Back to the original: /resume 1234, or `claude -r 1234` in a new terminal. Or `claude --continue`.") to
                "Back to the original: /resume 1234, or claude -r 1234 in a new terminal. Or claude --continue.",
            // A name with a backtick of its own stands between two, with a blank beside it.
            printed("Set model to `` my`model` `` for this session only") to "Set model to my`model` for this session only",
            printed("One ` alone\nand ` one more, **as** _they_ are in /a/_b_/c") to "One ` alone\nand ` one more, **as** _they_ are in /a/_b_/c",
            printed("Not a command: &lt;x&gt; &amp;amp;", by = "local-command-stderr") to "Not a command: <x> &amp;",
            """{"type":"system","subtype":"local_command","content":"<local-command-stderr>No session `x`</local-command-stderr>"}""" to "No session x",
            // In the words for a background task the marks are the task's own.
            user("<task-notification>\n<summary>Background command \"make `all` &amp;&amp; echo &lt;ok&gt;\" completed (exit code 0)</summary>\n</task-notification>") to
                "Background command \"make `all` && echo <ok>\" completed (exit code 0)",
        )
        assertEquals(notes.mapIndexed { i, (_, shown) -> ChatItem.Note("${i * 100}.0", shown) }, fold(records(*notes.map { it.first }.toTypedArray())))
    }

    @Test
    fun `what Claude Code says beside any answer is a note - of a command that it does not know there is nothing else`() {
        fun said(words: String, meta: Boolean = false) = """{"type":"system","subtype":"informational","content":"$words","isMeta":$meta,"level":"warning"}"""
        val unknown = "Unknown command: /effrt. Did you mean /effort?"
        assertEquals(listOf(ChatItem.Note("0.0", unknown)), fold(records(said(unknown), said("words for the model", meta = true), said(""))))
    }

    @Test
    fun `a command that somebody at the desk gave the shell is one, and what it printed a note - neither is a message of theirs`() {
        val items = fold(records(
            user("<bash-input>ls /nowhere</bash-input>"),
            user("<bash-stdout></bash-stdout><bash-stderr>ls: cannot access '/nowhere': No such file or directory\n</bash-stderr>"),
            user("<bash-input>echo '`a` <b>'; ls /b</bash-input>"),
            user("<bash-stdout>`a` &lt;b&gt;</bash-stdout><bash-stderr>ls: no /b</bash-stderr>"),
            user("<bash-input>true</bash-input>"),
            user("<bash-stdout></bash-stdout><bash-stderr></bash-stderr>"),
        ))
        assertEquals(
            listOf(
                ChatItem.Marker("0.0", MarkerKind.COMMAND, "! ls /nowhere"), ChatItem.Note("100.0", "ls: cannot access '/nowhere': No such file or directory"),
                ChatItem.Marker("200.0", MarkerKind.COMMAND, "! echo '`a` <b>'; ls /b"), ChatItem.Note("300.0", "`a` <b>"), ChatItem.Note("300.1", "ls: no /b"),
                ChatItem.Marker("400.0", MarkerKind.COMMAND, "! true"),
            ),
            items,
        )
    }

    @Test
    fun `unknown kinds and broken known kinds are unreadable, never thrown`() {
        assertEquals(HelperLine.Unreadable(5, "brand-new"), TranscriptParser.parse("""{"sctOffset":5,"type":"brand-new"}"""))
        assertEquals(HelperLine.Unreadable(6, "assistant"), TranscriptParser.parse("""{"sctOffset":6,"type":"assistant","message":{}}"""))
        assertEquals(HelperLine.Unreadable(null, null), TranscriptParser.parse("{not json"))
        assertEquals(HelperLine.Unreadable(null, null), TranscriptParser.parse("""{"sct":"resolved"}"""))
        assertEquals(HelperLine.Unreadable(7, "sct:bad"), TranscriptParser.parse("""{"sct":"bad","sctOffset":7}"""))
    }

    @Test
    fun `a reply carries its model and effort, other records do not`() {
        val r = TranscriptParser.parse("""{"sctOffset":1,"type":"assistant","effort":"high","message":{"id":"m","model":"claude-opus-5-5","content":[]}}""") as HelperLine.Record
        assertEquals("claude-opus-5-5" to "high", r.model to r.effort)
        assertEquals(null, (TranscriptParser.parse("""{"sctOffset":2,"type":"user","message":{"content":"x"}}""") as HelperLine.Record).model)
        assertEquals("Opus 5.5", modelName("claude-opus-5-5"))
        assertEquals("Fable 5.2", modelName("claude-fable-5-2[1m]"))
    }

    @Test
    fun `a turn's end shows how long it took and when (D21)`() {
        val items = fold(records(text("m", "끝"), """{"type":"system","subtype":"turn_duration","durationMs":192000,"timestamp":"2026-12-01T10:16:00.000Z"}"""))
        assertEquals(ChatItem.Took("100.0", 192_000, 1796120160000), items.last())
    }

    @Test
    fun `room left before auto-compact - the measured case, unknown models give nothing (D83)`() {
        // /context said 57.6k used, free 909.4k = 91% of 1m (buffer 33k); the transcript said 57,372
        assertEquals(91, ContextGauge.remainingPercent("claude-opus-5-5", 57_372, CompactWindow(1_000_000)))
        assertEquals(null, ContextGauge.remainingPercent("claude-sonnet-5-5", 57_372, CompactWindow(1_000_000)))
        // /context of 2.1.357 on 2026-12-25: 27.4k and 27.8k of 1m used, 94 % free, the same buffer
        assertEquals(94, ContextGauge.remainingPercent("claude-opus-5-6", 27_400, CompactWindow(1_000_000)))
        assertEquals(94, ContextGauge.remainingPercent("claude-sonnet-5-6", 27_800, CompactWindow(1_000_000)))
        // Fable 5.2, this session's own /context on 2026-12-03: 810.1k used, 156.9k (15.7 %) free
        assertEquals(16, ContextGauge.remainingPercent("claude-fable-5-2", 810_062, CompactWindow(1_000_000)))
        assertEquals(0, ContextGauge.remainingPercent("claude-opus-5-5", 990_000, CompactWindow(1_000_000)))
        // D191: the machine's window decides — per model, else for all, else 400k (2.1.337's own pick); nothing before
        // the machine is asked; a setting past the model's 1m is capped like Claude Code does ("capped to … by model")
        assertEquals(81, ContextGauge.remainingPercent("claude-opus-5-5", 42_500, CompactWindow()))
        assertEquals(null, ContextGauge.remainingPercent("claude-opus-5-5", 42_500, null))
        assertEquals(91, ContextGauge.remainingPercent("claude-opus-5-5", 57_372, CompactWindow(2_000_000)))
        val perModel = CompactWindow(500_000, mapOf("claude-opus-5-5" to 1_000_000))
        assertEquals(91, ContextGauge.remainingPercent("claude-opus-5-5[1m]", 57_372, perModel))
        assertEquals(82, ContextGauge.remainingPercent("claude-haiku-5-5", 57_372, perModel))
        val r0 = TranscriptParser.parse("""{"sct":"resolved","pid":1,"sessionId":"s","cwd":null,"exists":true,"window":{"all":null,"models":{"claude-opus-5-5":1000000}}}""")
        assertEquals(CompactWindow(null, mapOf("claude-opus-5-5" to 1_000_000L)), (r0 as HelperLine.Resolved).window)
        val r = TranscriptParser.parse("""{"sctOffset":1,"type":"assistant","message":{"id":"m","model":"claude-opus-5-5","usage":{"input_tokens":2,"cache_creation_input_tokens":30760,"cache_read_input_tokens":26606,"output_tokens":4},"content":[]}}""") as HelperLine.Record
        assertEquals(57_372L, r.contextTokens)
    }

    @Test
    fun `sidechain records - skipped in the conversation, read in the subagent's own view (D22)`() {
        val line = """{"sctOffset":1,"type":"user","isSidechain":true,"message":{"content":"서브"}}"""
        assertEquals(emptyList(), (TranscriptParser.parse(line) as HelperLine.Record).entries)
        assertEquals(listOf<Entry>(Entry.UserText("서브", null)), (TranscriptParser.parse(line, sidechain = true) as HelperLine.Record).entries)
    }

    @Test
    fun `fetchable files - file tools and paths an answer names (D14)`() {
        assertEquals("/home/u/p/a.kt", FilePaths.ofTool("Write", "/home/u/p/a.kt"))
        assertEquals(null, FilePaths.ofTool("Bash", "/home/u/p/a.kt"))
        assertEquals(
            listOf("/home/user/project/blog/out/표지.png", "notes/plan.md"),
            FilePaths.inText("만들었어: /home/user/project/blog/out/표지.png 그리고 ~/notes/plan.md. 폴더 /home/user/x/ 는 아님, https://a.b/c.png 도 아님"),
        )
    }

    @Test
    fun `tool names - mcp tools read as tool (server)`() {
        assertEquals("reply (telegram)", ToolSummary.displayName("mcp__plugin_telegram_telegram__reply"))
        assertEquals("Bash", ToolSummary.displayName("Bash"))
        val reply = kotlinx.serialization.json.Json.parseToJsonElement("""{"chat_id":"7000000001","text":"계획 보냄"}""") as kotlinx.serialization.json.JsonObject
        assertEquals("계획 보냄", ToolSummary.of("mcp__plugin_telegram_telegram__reply", reply))
    }

    @Test
    fun `a real dummy session through the helper - message, two tools with results, answer, then clear`() {
        if (!FakeHome.available) return
        val items = fold(helperRecords("dummy-tools.jsonl"))
        val tools = items.filterIsInstance<ChatItem.Tools>().single()
        assertEquals(listOf("Bash" to "echo hello", "Read" to "/home/user/demo/notes.txt"), tools.steps.map { it.name to it.summary })
        assertTrue(tools.steps.all { it.result != null && !it.isError })
        assertEquals(
            listOf(ChatItem.User::class, ChatItem.Tools::class, ChatItem.Assistant::class, ChatItem.Took::class, ChatItem.Marker::class),
            items.map { it::class },
        )
        assertEquals("notes.txt lists apples and pears.", (items[2] as ChatItem.Assistant).text)
    }

    @Test
    fun `real record shapes (anonymised, Claude Code 2_1_332) - nothing unreadable (D62)`() {
        if (!FakeHome.available) return
        val lines = helperLines("shapes-2.1.332.jsonl")
        assertReadWhole(lines)
        val items = fold(lines.filterIsInstance<HelperLine.Record>())
        assertTrue(items.any { it is ChatItem.User && it.via == "telegram" })
        assertTrue(items.any { it is ChatItem.Marker && it.kind == MarkerKind.COMPACTED })
        assertTrue(items.any { it is ChatItem.Tools && it.thinking > 0 })
    }

    /**
     * D157 C: every shape of the transcript where a photo message went missing (2026-12-04), made by
     * tools/transcript-shapes.py — among them the queued message whose prompt is blocks with pictures.
     */
    @Test
    fun `real record shapes 2 (a real transcript, 2_1_332) - read whole, the photo message shows`() {
        if (!FakeHome.available) return
        val lines = helperLines("shapes-2.1.332-2.jsonl")
        assertReadWhole(lines)
        val items = fold(lines.filterIsInstance<HelperLine.Record>())
        assertTrue(items.any { it is ChatItem.User && it.text == "x\n[image]\n[image]" }, items.toString())
    }

    /** Nothing unreadable, no block left out, nothing salvaged from an unexpected shape. */
    private fun assertReadWhole(lines: List<HelperLine>) {
        assertEquals(emptyList(), lines.filterIsInstance<HelperLine.Unreadable>())
        val records = lines.filterIsInstance<HelperLine.Record>()
        assertEquals(emptyList(), records.filter { it.skipped > 0 || it.salvaged }.map { it.offset })
    }

    private fun helperLines(fixture: String): List<HelperLine> {
        val home = FakeHome()
        val sid = "11111111-2222-3333-4444-555555555555"
        home.transcript(sid, javaClass.getResource("/transcript/$fixture")!!.readText())
        return home.run(TranscriptCommands.page(sid, -1)).drop(1).map(TranscriptParser::parse)
    }

    private fun helperRecords(fixture: String) = helperLines(fixture).map { it as HelperLine.Record }

    @Test
    fun `a line nested beyond reason is unreadable, not a crash`() {
        // The JSON reader refuses deep input with an exception the parser catches (measured 2026-12-06: 201 levels
        // read, 500 refused), so walking a record never goes deep enough to overflow. This keeps it so.
        val deep = """{"sctOffset":7,"type":"user","message":{"content":""" + "[".repeat(100_000) + "\"x\"" + "]".repeat(100_000) + "}}"
        assertTrue(TranscriptParser.parse(deep) is HelperLine.Unreadable)
    }
}
