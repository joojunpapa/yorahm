package com.yorahm.core.hc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class HcStreamParserTest {
    /** Real desk stream (2026-11-28), paths, titles and messages replaced. */
    private val sample: List<String> =
        javaClass.getResource("/hc/desk-stream.jsonl")!!.readText().lines().filter { it.isNotBlank() }

    private fun parsed() = sample.map(HcStreamParser::parse)

    @Test
    fun `real sample has no malformed or unknown lines`() {
        val bad = parsed().filter { it is HcMessage.Malformed || it is HcMessage.Unknown }
        assertEquals(emptyList(), bad)
    }

    @Test
    fun `snapshot lists local and relayed terminals`() {
        val snapshot = assertIs<HcMessage.Snapshot>(parsed().first())
        assertEquals(9077, snapshot.seq)
        assertEquals(listOf("t4", "t5", "t11", "nas/t8", "server/t1f", "server/t1m"), snapshot.terminals.map { it.address })
        val child = snapshot.terminals.single { it.address == "server/t1m" }
        assertEquals("server/t1f", child.parent)
        val shell = snapshot.terminals.single { it.address == "t5" }
        assertNull(shell.status)
        assertEquals("bash", shell.foreground?.name)
    }

    @Test
    fun `millisecond timestamps beyond Int range survive`() {
        val snapshot = assertIs<HcMessage.Snapshot>(parsed().first())
        assertEquals(1795829655290, snapshot.terminals.first().statusMs)
    }

    @Test
    fun `some relayed terminals carry no status_ms`() {
        // Observed 2026-11-28: server/t1f and server/t1m arrive through desk with status_ms = null.
        val snapshot = assertIs<HcMessage.Snapshot>(parsed().first())
        assertNull(snapshot.terminals.single { it.address == "server/t1f" }.statusMs)
    }

    @Test
    fun `event kinds decode in stream order`() {
        val changes = parsed().filterIsInstance<HcMessage.Event>().map { it.change }
        assertEquals(
            listOf("Status", "Turn", "Status", "Status", "Title", "Foreground", "Status", "Status"),
            changes.map { it::class.simpleName },
        )
        assertEquals(TerminalChange.Turn("done", 23), changes[1])
        assertEquals(TerminalChange.Status(null), changes[3])
        assertEquals(AgentStatus("claude-code", "working", "Reading the server record"), (changes.last() as TerminalChange.Status).status)
    }

    @Test
    fun `heartbeat carries the last emitted seq`() {
        assertEquals(HcMessage.Heartbeat(9079), parsed()[3])
    }

    @Test
    fun `unknown event type is kept as Other`() {
        val line = """{"jsonrpc":"2.0","method":"event","params":{"data":{"cols":80,"rows":24},"seq":5,"terminal":"t1","type":"size"}}"""
        val event = assertIs<HcMessage.Event>(HcStreamParser.parse(line))
        val other = assertIs<TerminalChange.Other>(event.change)
        assertEquals("size", other.type)
    }

    @Test
    fun `unknown method is Unknown, not an error`() {
        assertIs<HcMessage.Unknown>(HcStreamParser.parse("""{"jsonrpc":"2.0","method":"bye","params":{}}"""))
    }

    @Test
    fun `escaped Korean title decodes`() {
        val line = """{"jsonrpc":"2.0","method":"event","params":{"data":{"title":"한국어 제목"},"seq":7,"terminal":"t1","type":"title"}}"""
        val event = assertIs<HcMessage.Event>(HcStreamParser.parse(line))
        assertEquals(TerminalChange.Title("한국어 제목"), event.change)
    }

    @Test
    fun `bad lines come back as Malformed`() {
        val bad = listOf(
            "",
            "not json",
            "[1,2]",
            """{"jsonrpc":"2.0","method":"heartbeat","params":{}}""",
            """{"jsonrpc":"2.0","method":"event","params":{"seq":1,"terminal":"t1","type":"turn","data":{"state":"done"}}}""",
            """{"jsonrpc":"2.0","method":"event","params":{"seq":"x","terminal":"t1","type":"title","data":{"title":"a"}}}""",
            """{"channel":null,"seq":1,"terminals":[{"address":"t1"}]}""",
            """{"jsonrpc":"2.0","method":"event","params":"oops"}""",
        )
        for (line in bad) assertIs<HcMessage.Malformed>(HcStreamParser.parse(line), line)
    }
}
