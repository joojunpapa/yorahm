package com.yorahm.core.transcript

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * transcript.py, codex.py and agy.py also run without the app: the developer's desktop list asks two of them for quotas by their
 * path, and the daily format check feeds the third to python3 through a pipe, on other machines too. So each stays where it is: the
 * survey needs nothing but transcript.py, and the other two find the files that the app sends along beside them.
 */
class HelpersAloneTest {
    @Test
    fun `the helpers that read conversations say the same by their path and from stdin as from the app`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val (sid, codex, agy) = listOf("11111111-2222-3333-4444-555555555555", "01234567-89ab-7cde-8f01-23456789abcd", "01234567-89ab-4cde-8f01-23456789abcd")
        home.transcript(sid, """{"type":"user","version":"2.1.355","message":{"content":"hello"}}""" + "\n")
        home.file(".gemini/antigravity-cli/brain/$agy/.system_generated/logs/transcript.jsonl", """{"step_index":0,"type":"USER_INPUT","content":"hello"}""" + "\n")
        val open = listOf(
            home.file(".codex/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$codex.jsonl", """{"type":"session_meta","payload":{"id":"$codex","source":"cli"}}""" + "\n" + """{"type":"compacted","payload":{}}""" + "\n"),
            home.file(".gemini/antigravity-cli/conversations/$agy.db", ""),
        )
        home.program("codex", "#!/bin/sh\nread request\nexit 1\n") // not before it was asked: when it ends is then the same each time
        home.program("agy", "#!/bin/sh\necho not logged in\nexit 1\n")
        val folder = File(javaClass.getResource("codex.py")!!.toURI()).parentFile.parentFile
        val files = folder.walk().toSet()
        home.holding(open) { pid ->
            home.session(pid, sid)
            val cases = listOf(
                Triple("transcript.py", "claude", listOf(TranscriptCommands.helper.command("survey", 1) to "survey 1")),
                Triple("codex.py", "codex", listOf(CodexTranscript.accountUsage(emptyList()) to "account_usage", CodexTranscript.accountUsage(listOf("t5")) to "account_usage t5", CodexTranscript.page("t5", null, -1) to "page t5 - -1 -1", CodexTranscript.models() to "models")),
                Triple("agy.py", "agy", listOf(AgyTranscript.accountUsage(emptyList()) to "account_usage", AgyTranscript.accountUsage(listOf("t5")) to "account_usage t5", AgyTranscript.page("t5", null, -1) to "page t5 - -1 -1", AgyTranscript.models() to "models")),
            )
            for ((name, program, calls) in cases) {
                home.hc("""{"state":"live","foreground":{"name":"$program","pid":$pid}}""")
                val file = File(javaClass.getResource(name)!!.toURI())
                val link = File(home.dir, "link-to-$name").also { Files.createSymbolicLink(it.toPath(), file.toPath()) }
                for ((command, args) in calls) {
                    val said = home.run(command)
                    assertEquals(false, said.isEmpty() || "unavailable" in said.first() || "\"none\"" in said.first(), "$name $args: $said")
                    val ways = listOf("cd /; python3 $file $args", "cd ${file.parent}; python3 $name $args", "cd /; python3 $link $args", "cd /; python3 - $args < $file")
                    // A pipe tells of no place that something could lie beside.
                    for (alone in ways + listOf("cd /; cat $file | python3 - $args").filter { name == "transcript.py" }) assertEquals(said, home.run(alone), alone)
                }
            }
        }
        // What lies beside a helper goes into the app: Python's own notes of a program it has run must not.
        assertEquals(files, folder.walk().toSet())
    }
}
