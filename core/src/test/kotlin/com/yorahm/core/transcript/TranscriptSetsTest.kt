package com.yorahm.core.transcript

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The daily watch (D62 ②) judges by transcript.py's SHOWN and BLOCKS; the app reads by TranscriptParser. They must
 * be the same lists, or the watch stays quiet about a kind the phone cannot read.
 */
class TranscriptSetsTest {
    private val script = TranscriptCommands.script

    private fun strings(literal: String) = Regex("\"([^\"]+)\"").findAll(literal).map { it.groupValues[1] }.toSet()

    @Test
    fun `helper SHOWN = parser known types`() {
        val shown = Regex("""SHOWN = \{([^}]*)\}""").find(script)!!.groupValues[1]
        assertEquals(TranscriptParser.knownTypes, strings(shown))
    }

    @Test
    fun `helper BLOCKS = parser known blocks`() {
        val blocks = Regex("""BLOCKS = \{(.*?)\n\}""", RegexOption.DOT_MATCHES_ALL).find(script)!!.groupValues[1]
        val parsed = Regex(""""(\w+)": \{([^}]*)\}""").findAll(blocks).associate { it.groupValues[1] to strings(it.groupValues[2]) }
        assertEquals(TranscriptParser.knownBlocks, parsed)
    }

    @Test
    fun `an unknown block is left out but counted, the known ones still show`() {
        val line = """{"sctOffset":3,"type":"assistant","message":{"id":"m","content":[{"type":"text","text":"가"},{"type":"web_search_tool_result"}]}}"""
        val rec = TranscriptParser.parse(line) as HelperLine.Record
        assertEquals(1, rec.skipped)
        assertEquals(listOf<Entry>(Entry.AssistantText("m", "가")), rec.entries)
    }

    @Test
    fun `survey - reports unknown kinds and versions in recent transcripts only`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        home.transcript("11111111-2222-3333-4444-555555555555", listOf(
            """{"type":"user","version":"2.1.400","message":{"content":"x"}}""",
            """{"type":"api-request"}""",
            """{"type":"brand-new","version":"2.1.400"}""",
            """{"type":"assistant","message":{"content":[{"type":"text"},{"type":"mystery"}]}}""",
            "not json",
        ).joinToString("\n", postfix = "\n"))
        home.transcript("99999999-2222-3333-4444-555555555555", """{"type":"old-kind"}""" + "\n").setLastModified(System.currentTimeMillis() - 5 * 86_400_000L)
        val out = Json.parseToJsonElement(home.run(TranscriptCommands.helper.command("survey", 2)).single()).jsonObject
        assertEquals(1L, out["files"]!!.jsonPrimitive.long)
        assertEquals("""{"type:brand-new":1,"block:assistant/mystery":1,"bad-json":1}""", out["unknown"].toString())
        assertEquals("""["2.1.400"]""", out["versions"].toString())
    }
}
