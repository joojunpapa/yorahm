package com.yorahm.watch

import com.yorahm.core.hc.HcCommands
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.TranscriptCommands
import com.yorahm.core.transcript.TranscriptParser
import com.yorahm.core.transcript.fold
import com.yorahm.ssh.SshjConnector
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * D96·D97 against the three machines: every Claude session found from its terminal, its last page read and parsed.
 * Off unless asked: SCT_LIVE=1 ./gradlew :watch:test ([LiveMachines]).
 */
class LiveTranscriptTest {
    @Test
    fun `every claude session on every machine - found, last page read, nothing unreadable`() = runBlocking<Unit> {
        if (!LiveMachines.live) return@runBlocking
        val report = mutableListOf<String>()
        val problems = mutableListOf<String>()
        for (host in LiveMachines.hosts) {
            SshjConnector().connect(host, LiveMachines.credentials, keepAliveSec = 60).use { c ->
                val claude = c.exec("${HcCommands.HC} ls --json | jq -r '.terminals[] | select(.agent==\"claude-code\") | .address'")
                    .lines().filter { it.isNotBlank() && '/' !in it }
                for (t in claude) {
                    val started = System.nanoTime()
                    val found = TranscriptParser.parse(c.exec(TranscriptCommands.resolve(t)).trim())
                    if (found !is HelperLine.Resolved) { problems += "${host.name}/$t: $found"; continue }
                    // A Claude Code just started writes no file until the first message (2026-12-19): nothing to read.
                    if (!found.exists) { report += "${host.name}/$t: nothing said yet"; continue }
                    val raw = c.exec(TranscriptCommands.page(found.sessionId, -1))
                    val ms = (System.nanoTime() - started) / 1_000_000
                    val lines = raw.lineSequence().filter { it.isNotBlank() }.map(TranscriptParser::parse).toList()
                    val page = lines.first() as HelperLine.Page
                    val unreadable = lines.filterIsInstance<HelperLine.Unreadable>()
                    if (unreadable.isNotEmpty()) problems += "${host.name}/$t unreadable: ${unreadable.groupBy { it.type }.mapValues { it.value.size }}"
                    val items = fold(lines.filterIsInstance<HelperLine.Record>())
                    report += "${host.name}/$t: file ${page.size / 1024} KB, page ${(page.to - page.from) / 1024} KB raw → " +
                        "${raw.length / 1024} KB sent, ${items.size} items, $ms ms"
                }
                assertTrue(claude.isNotEmpty(), "${host.name}: no claude session to try")
            }
        }
        println(report.joinToString("\n"))
        assertEquals(emptyList(), problems)
    }
}
