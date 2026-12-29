package com.yorahm.core.transcript

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** transcript.py through real python3 (skipped where there is none — the live test covers the machines). */
class TranscriptScriptTest {
    private val sid = "11111111-2222-3333-4444-555555555555"
    private val home = FakeHome()

    private fun obj(line: String): JsonObject = Json.parseToJsonElement(line).jsonObject
    private fun offsets(lines: List<String>) = lines.drop(1).map { obj(it)["sctOffset"]!!.jsonPrimitive.long }

    /** Line starts of [text], for the records the helper keeps. */
    private fun starts(text: String, keep: (String) -> Boolean): List<Long> {
        var at = 0L
        return text.split("\n").dropLast(1).mapNotNull { line -> at.takeIf { keep(line) }.also { at += line.encodeToByteArray().size + 1 } }
    }

    private fun user(i: Int, text: String = "말 $i") = """{"type":"user","message":{"role":"user","content":"$text"},"uuid":"u$i"}"""
    private val noise = """{"type":"api-request","body":"zzz"}"""
    private val hook = """{"type":"attachment","attachment":{"type":"hook_success","content":"secret instructions"}}"""
    private val queued = """{"type":"attachment","attachment":{"type":"queued_command","prompt":"working 중 보낸 말"}}"""

    @Test
    fun `page - drops noise and hook attachments, keeps queued messages, offsets are line starts`() {
        if (!FakeHome.available) return
        val text = listOf(user(1), noise, hook, queued, "not json", user(2)).joinToString("\n", postfix = "\n")
        home.transcript(sid, text)
        val out = home.run(TranscriptCommands.page(sid, -1))
        val head = obj(out.first())
        assertEquals("page", head["sct"]!!.jsonPrimitive.content)
        assertEquals(0L, head["from"]!!.jsonPrimitive.long)
        assertEquals(text.encodeToByteArray().size.toLong(), head["to"]!!.jsonPrimitive.long)
        assertEquals(starts(text) { it != noise && it != hook }, offsets(out))
        assertEquals("bad", obj(out[3])["sct"]!!.jsonPrimitive.content) // the line that is not JSON is reported, not dropped
        assertTrue(out.none { "secret" in it })
    }

    @Test
    fun `page - a tool call's start is noise, its tool_use is what shows (D250)`() {
        if (!FakeHome.available) return
        // The shape Claude Code writes since mid-December 2026 (seen 2026-12-19), words shortened.
        val started = """{"type":"call-started","sessionId":"s","timestamp":"2026-12-19T08:51:45.671Z","toolUseId":"toolu_1",""" +
            """"name":"Bash","input":{"command":"ls"},"promptUuid":"p","lastRowUuid":"r"}"""
        val text = listOf(user(1), started, user(2)).joinToString("\n", postfix = "\n")
        home.transcript(sid, text)
        val out = home.run(TranscriptCommands.page(sid, -1))
        assertEquals(starts(text) { it != started }, offsets(out))
        assertTrue(out.none { "call-started" in it })
    }

    @Test
    fun `page - records of a call that was turned down and of the session's colour are noise`() {
        if (!FakeHome.available) return
        // As Claude Code 2.1.357 writes them (2026-12-24), words shortened. The call's result is what shows.
        val declined = """{"type":"declined-call","sessionId":"s","call":{"id":"toolu_1","name":"Bash","fromHost":false,"madeElsewhere":false,""" +
            """"at":"2026-12-23T23:27:43.985Z","input":{"command":"ls"},"message":"The user doesn't want to proceed with this tool use.","markers":[]}}"""
        val colour = """{"type":"agent-color","agentColor":"blue","sessionId":"s"}"""
        val text = listOf(user(1), declined, colour, user(2)).joinToString("\n", postfix = "\n")
        home.transcript(sid, text)
        val out = home.run(TranscriptCommands.page(sid, -1))
        assertEquals(starts(text) { it != declined && it != colour }, offsets(out))
        assertTrue(out.none { "declined-call" in it || "agent-color" in it })
    }

    @Test
    fun `page - a record nested past the recursion limit is reported bad, the next one still comes`() {
        if (!FakeHome.available) return
        val deep = """{"type":"user","message":{"content":""" + "[".repeat(100_000) + "]".repeat(100_000) + "}}"
        val text = listOf(user(1), deep, user(2)).joinToString("\n", postfix = "\n")
        home.transcript(sid, text)
        val out = home.run(TranscriptCommands.page(sid, -1))
        assertEquals(listOf("u1", null, "u2"), out.drop(1).map { obj(it)["uuid"]?.jsonPrimitive?.content })
        assertEquals("bad", obj(out[2])["sct"]!!.jsonPrimitive.content)
    }

    @Test
    fun `page - a record with half a letter comes, and those behind it`() {
        if (!FakeHome.available) return
        // An emoji is two of these, and a text that was cut to a length can end between them. No encoding has a letter for one alone.
        home.transcript(sid, listOf(user(1), user(2, "cut \\ud83d"), user(3)).joinToString("\n", postfix = "\n"))
        for (letters in listOf("C.UTF-8", "C", "POSIX")) {
            val out = home.run("LC_ALL=$letters ${TranscriptCommands.page(sid, -1)}").drop(1).map { (TranscriptParser.parse(it) as HelperLine.Record).entries.single() as Entry.UserText }
            assertEquals(listOf("말 1", "cut ?", "말 3"), out.map { it.text }, letters)
        }
    }

    @Test
    fun `what a phone keeps of conversations goes by what transcript_py does, which alone says what it gets of a record, and by no word about it`() {
        val text = javaClass.getResource("transcript.py")!!.readText()
        assertEquals(TranscriptCommands.statements(text), TranscriptCommands.script, "every other change would have each conversation loaded anew")
        // What is sent in front of it says which session it is and where its record lies.
        val others = TranscriptCommands.helper.source.substringBefore(text)
        assertEquals(listOf("session_file", "kept_of", "shown_by", "session_of", "transcript"), Regex("(?m)^def (\\w+)").findAll(others).map { it.groupValues[1] }.toList())

        val (line, behind, docstring) = listOf(Regex("(?m)^( *)# .*$"), Regex("(?m)  # .*$"), Regex("(?s)\"\"\".*?\"\"\""))
        for (each in listOf(line, behind, docstring)) assertTrue(each.findAll(text).count() > 2, "$each")
        val reworded = text.replace(line, "$1# Said otherwise,\n\n$1# and in more lines.").replace(behind, "     # said otherwise").replace(docstring, "\"\"\"Said otherwise.\n\n    It is \"longer\".\"\"\"")
        assertEquals(TranscriptCommands.script, TranscriptCommands.statements(reworded))
        assertEquals(TranscriptCommands.script, TranscriptCommands.statements(text.replace(line, "").replace(behind, "").replace(docstring, "\"\"\"\"\"\"")))
        for ((old, new) in listOf("\"declined-call\"," to "", "TOOL_TEXT = 1500" to "TOOL_TEXT = 1501", "        obj = slim(obj)\n" to "")) {
            assertEquals(2, text.split(old).size, old)
            assertNotEquals(TranscriptCommands.script, TranscriptCommands.statements(text.replace(old, new)), old)
        }
    }

    @Test
    fun `page - long tool output is cut, inline file data dropped`() {
        if (!FakeHome.available) return
        val big = "a".repeat(5000)
        val line = """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"t1","content":"$big"},""" +
            """{"type":"image","source":{"type":"base64","media_type":"image/png","data":"$big"}}]},"toolUseResult":{"stdout":"$big"}}"""
        home.transcript(sid, line + "\n")
        val rec = home.run(TranscriptCommands.page(sid, -1))[1]
        assertTrue(rec.length < 2000, "${rec.length} chars")
        assertTrue("…[+3500]" in rec)
        assertTrue("toolUseResult" !in rec && "\"data\"" !in rec)
    }

    @Test
    fun `page - thinking goes out as its type only, usage as its four counts`() {
        if (!FakeHome.available) return
        val line = """{"type":"assistant","wireToolInputs":{"a":"b"},"message":{"id":"m","usage":{"input_tokens":5,"cache_read_input_tokens":7,"server_tool_use":{"x":1}},""" +
            """"content":[{"type":"thinking","thinking":"secret plan","signature":"${"s".repeat(3000)}"}]}}"""
        home.transcript(sid, line + "\n")
        val rec = obj(home.run(TranscriptCommands.page(sid, -1))[1])
        val msg = rec["message"]!!.jsonObject
        assertEquals("""[{"type":"thinking"}]""", msg["content"].toString())
        assertEquals("""{"input_tokens":5,"cache_read_input_tokens":7}""", msg["usage"].toString())
        assertTrue("wireToolInputs" !in rec)
    }

    @Test
    fun `page - walking back page by page sees every record exactly once, even past a line longer than a page`() {
        if (!FakeHome.available) return
        val lines = (1..40).map { if (it == 17) user(it, "긴 줄 ".repeat(400)) else user(it) }
        val text = lines.joinToString("\n", postfix = "\n")
        home.transcript(sid, text)
        val seen = mutableListOf<Long>()
        var end = -1L
        var pages = 0
        while (true) {
            val out = home.run(TranscriptCommands.page(sid, end, maxBytes = 300))
            seen.addAll(0, offsets(out))
            end = obj(out.first())["from"]!!.jsonPrimitive.long
            pages++
            if (end == 0L) break
            check(pages < 100) { "no progress" }
        }
        assertEquals(starts(text) { true }, seen)
    }

    @Test
    fun `page - a line still being written is left for the follower`() {
        if (!FakeHome.available) return
        val done = user(1) + "\n"
        home.transcript(sid, done + """{"type":"user","mess""")
        val out = home.run(TranscriptCommands.page(sid, -1))
        assertEquals(done.encodeToByteArray().size.toLong(), obj(out.first())["to"]!!.jsonPrimitive.long)
        assertEquals(1, out.size - 1)
    }

    @Test
    fun `resolve - pid from hc, session file checked against the live process`() {
        if (!FakeHome.available) return
        val pid = ProcessHandle.current().pid()
        home.hc("""{"address":"t5","state":"live","foreground":{"name":"claude","pid":$pid}}""")
        home.session(pid, sid)
        home.transcript(sid, user(1) + "\n")
        assertEquals(HelperLine.Resolved(pid.toInt(), sid, "/home/user/demo", true), TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single()))

        val twin = home.file(".claude/projects/-home-user-other/$sid.jsonl", user(2) + "\n") // which of the two goes on nobody can tell
        assertEquals(HelperLine.Resolved(pid.toInt(), sid, "/home/user/demo", false), TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single()))
        twin.delete()

        home.session(pid, sid, procStart = "1") // the pid now belongs to another process
        assertEquals(HelperLine.NotFound("no-claude"), TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single()))

        home.hc("""{"address":"t5","state":"finished"}""")
        assertEquals(HelperLine.NotFound("no-program"), TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single()))
        home.hc("""{"address":"t5","state":"live","foreground":null}""") // hc cannot tell who it is: what the phone shows stays
        assertEquals("""{"state":"unavailable"}""", home.run(TranscriptCommands.resolve("t5")).single())
    }

    @Test
    fun `resolve - a session file that is written at that very moment is read once more, one that stays half is none`() {
        if (!FakeHome.available) return
        val pid = ProcessHandle.current().pid()
        home.hc("""{"address":"t5","state":"live","foreground":{"name":"claude","pid":$pid}}""")
        home.transcript(sid, user(1) + "\n")
        val file = home.session(pid, sid)
        val whole = home.file("whole.json", file.readText())
        file.writeText(whole.readText().take(40))
        assertEquals(HelperLine.NotFound("no-claude"), TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single()))
        // Whoever writes it is done by the time that the helper has waited for a moment.
        home.file("later/sitecustomize.py", "import os, time\nwait = time.sleep\ntime.sleep = lambda seconds: (os.path.exists('$whole') and os.replace('$whole', '$file'), wait(seconds))\n")
        assertEquals(
            HelperLine.Resolved(pid.toInt(), sid, "/home/user/demo", true),
            TranscriptParser.parse(home.run("PYTHONPATH=${home.dir}/later ${home.letIn(TranscriptCommands.resolve("t5"))}").single()),
        )
    }

    @Test
    fun `resolve - the auto-compact window the machine sets for that Claude (D191)`() {
        if (!FakeHome.available) return
        fun claude(window: String?) = ProcessBuilder("sleep", "30").also { pb ->
            pb.environment().remove("CLAUDE_CODE_AUTO_COMPACT_WINDOW")
            window?.let { pb.environment()["CLAUDE_CODE_AUTO_COMPACT_WINDOW"] = it }
        }.start()
        val plain = claude(null)
        val told = claude("250k")
        try {
            home.transcript(sid, user(1) + "\n")
            fun window(p: Process): CompactWindow {
                home.hc("""{"address":"t5","state":"live","foreground":{"name":"claude","pid":${p.pid()}}}""")
                home.session(p.pid(), sid, cwd = "${home.dir}/work/demo")
                return (TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single()) as HelperLine.Resolved).window
            }
            assertEquals(CompactWindow(), window(plain)) // nothing set: the app uses its default
            home.file(".claude/settings.json", """{"autoCompactWindow":1000000,"modelSettings":{"m1":{"autoCompactWindow":500000},"m2":{"effortLevel":"high"}}}""")
            assertEquals(CompactWindow(1_000_000, mapOf("m1" to 500_000L)), window(plain))
            home.file("work/demo/.claude/settings.json", """{"autoCompactWindow":"400k","modelSettings":{"m1":{"autoCompactWindow":"1m"}}}""")
            assertEquals(CompactWindow(400_000, mapOf("m1" to 1_000_000L)), window(plain)) // the project's beats the user's
            home.file("work/demo/.claude/settings.local.json", """{"env":{"CLAUDE_CODE_AUTO_COMPACT_WINDOW":"300k"}}""")
            assertEquals(CompactWindow(300_000), window(plain)) // the variable beats every setting, per model too
            assertEquals(CompactWindow(250_000), window(told)) // and the process's own environment beats every file
            home.file("work/demo/.claude/settings.local.json", "{}")
            home.file("work/demo/.claude/settings.json", """{"autoCompactWindow":{"opus":1},"modelSettings":[]}""") // shapes not known: skipped
            assertEquals(CompactWindow(1_000_000, mapOf("m1" to 500_000L)), window(plain))
        } finally {
            plain.destroy(); told.destroy()
        }
    }

    @Test
    fun `last - the opening line of the last answer, not a subagent's, cut for an alert (D124)`() {
        if (!FakeHome.available) return
        val pid = ProcessHandle.current().pid()
        home.hc("""{"address":"t5","state":"live","foreground":{"name":"claude","pid":$pid}}""")
        home.session(pid, sid)
        fun said(text: String, side: Boolean = false) =
            """{"type":"assistant","isSidechain":$side,"message":{"id":"m","content":[{"type":"text","text":${kotlinx.serialization.json.JsonPrimitive(text)}}]}}"""
        val long = "가".repeat(300)
        home.transcript(sid, listOf(said("옛 답"), said("\n\n  D86 넣었어. 오늘 밤 자동\n둘째 줄"), user(1), said("서브에이전트 말", side = true)).joinToString("\n") + "\n")
        assertEquals(HelperLine.Last("D86 넣었어. 오늘 밤 자동"), TranscriptParser.parse(home.run(TranscriptCommands.last("t5")).single()))

        home.transcript(sid, said(long) + "\n")
        assertEquals(HelperLine.Last("가".repeat(200) + "…"), TranscriptParser.parse(home.run(TranscriptCommands.last("t5")).single()))

        home.hc("""{"address":"t5","state":"finished"}""")
        assertEquals(HelperLine.Last(null), TranscriptParser.parse(home.run(TranscriptCommands.last("t5")).single()))
    }

    @Test
    fun `via - a command for another machine, quoted whole, never asking (D124)`() {
        val inner = TranscriptCommands.last("t5")
        val outer = TranscriptCommands.via("desk", inner)
        assertTrue(outer.startsWith("ssh -o BatchMode=yes -o ConnectTimeout=5 -o StrictHostKeyChecking=yes desk '"))
        // the shell gives back exactly the inner command
        val echoed = ProcessBuilder("bash", "-c", "printf %s " + outer.substringAfter("desk ")).start().inputStream.bufferedReader().readText()
        assertEquals(inner, echoed)
        assertFailsWith<IllegalArgumentException> { TranscriptCommands.via("desk; rm -rf ~", inner) }
    }

    @Test
    fun `follow - new lines as written, a half-written line waits, then the session change ends it`() {
        if (!FakeHome.available) return
        val pid = ProcessHandle.current().pid()
        home.session(pid, sid)
        val file = home.transcript(sid, user(1) + "\n")
        val from = file.length()
        val p = home.start(TranscriptCommands.follow(pid.toInt(), sid, from))
        val out = Said(p)
        try {
            file.appendText(user(2) + "\n" + """{"type":"user","message":{"content":""")
            assertEquals(from, obj(out.next())["sctOffset"]!!.jsonPrimitive.long)
            file.appendText("\"셋\"}}\n")
            assertEquals("셋", (TranscriptParser.parse(out.next()) as HelperLine.Record).entries.single().let { (it as Entry.UserText).text })
            home.session(pid, "99999999-2222-3333-4444-555555555555") // /clear
            assertEquals(HelperLine.Moved("switch"), TranscriptParser.parse(out.next()))
            assertTrue(p.waitFor(10, TimeUnit.SECONDS)) // by itself: the app looks for the conversation again whether it has ended or broken off
        } finally {
            p.outputStream.close()
        }
    }

    @Test
    fun `follow - closing stdin ends the remote side (the app's cancel)`() {
        if (!FakeHome.available) return
        val pid = ProcessHandle.current().pid()
        home.session(pid, sid)
        home.transcript(sid, "")
        val p = home.start(TranscriptCommands.follow(pid.toInt(), sid, 0))
        Thread.sleep(500)
        p.outputStream.close()
        assertTrue(p.waitFor(10, TimeUnit.SECONDS))
    }

    @Test
    fun `subagents - listed from their meta files, and their transcripts page like the conversation (D22)`() {
        if (!FakeHome.available) return
        val main = home.transcript(sid, user(1) + "\n")
        val dir = java.io.File(main.parentFile, "$sid/subagents").apply { mkdirs() }
        java.io.File(dir, "agent-a7b44fa5224ea09cb.jsonl").writeText(user(2, "서브") + "\n")
        java.io.File(dir, "agent-a7b44fa5224ea09cb.meta.json").writeText("""{"agentType":"general-purpose","description":"Run echo","finished":true}""")
        assertEquals(
            HelperLine.Subagents(listOf(HelperLine.Subagent("a7b44fa5224ea09cb", "Run echo", "general-purpose", true))),
            TranscriptParser.parse(home.run(TranscriptCommands.subagents(sid)).single()),
        )
        val page = home.run(TranscriptCommands.page("$sid/a7b44fa5224ea09cb", -1))
        assertEquals("서브", ((TranscriptParser.parse(page[1]) as HelperLine.Record).entries.single() as Entry.UserText).text)
        assertFailsWith<IllegalArgumentException> { TranscriptCommands.page("$sid/../../x", -1) }
    }

    @Test
    fun `only checked values reach the command line`() {
        assertFailsWith<IllegalArgumentException> { TranscriptCommands.resolve("t5; rm -rf ~") }
        assertFailsWith<IllegalArgumentException> { TranscriptCommands.resolve("server/t5") }
        assertFailsWith<IllegalArgumentException> { TranscriptCommands.page("../x", -1) }
        assertFailsWith<IllegalArgumentException> { TranscriptCommands.follow(1, "$sid'", 0) }
    }
}
