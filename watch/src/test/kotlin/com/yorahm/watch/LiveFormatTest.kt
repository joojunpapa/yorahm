package com.yorahm.watch

import com.yorahm.core.transcript.ContextGauge
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.TranscriptCommands
import com.yorahm.core.transcript.TranscriptParser
import com.yorahm.core.transcript.TranscriptShape
import com.yorahm.ssh.SshConnection
import com.yorahm.ssh.SshjConnector
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * D158 (D156 revived): every transcript the app could open that was written in the last [days] — closed sessions and
 * subagents too, every line, not only the last page of what runs now — read through the app's helper and parser on
 * the three machines. A line the parser cannot wholly read (TranscriptShape.why) fails the test. The kind list the
 * daily survey compares (D62 ②) missed a known line in a new shape (2026-12-04); the parser itself does not.
 *
 * The developer's daily check (outside this repo) runs this on desk and reads the report ([reportTo]). Off unless asked:
 * SCT_LIVE=1 ./gradlew :watch:test --tests '*LiveFormatTest*'   (SCT_LIVE_DAYS, SCT_LIVE_REPORT)
 */
class LiveFormatTest {
    private val days = System.getenv("SCT_LIVE_DAYS")?.toDoubleOrNull() ?: 2.0
    private val reportTo = System.getenv("SCT_LIVE_REPORT")?.let(::File)

    private class Problem(val shape: String?) {
        val hosts = sortedSetOf<String>()
        var count = 0
    }

    @Test
    fun `every line of the transcripts written lately on every machine - read whole by the app's parser`() = runBlocking<Unit> {
        if (!LiveMachines.live) return@runBlocking
        val report = mutableListOf<String>()
        val problems = linkedMapOf<Pair<String, String>, Problem>()
        val failed = sortedMapOf<String, String>()
        val models = sortedMapOf<String, MutableSet<String>>() // those that give no 「N% until auto-compact」 (D83)
        for (host in LiveMachines.hosts) {
            val started = System.nanoTime()
            try {
                SshjConnector().connect(host, LiveMachines.credentials, keepAliveSec = 60).use { c ->
                    val minutes = (days * 1440).toLong()
                    val targets = c.exec("cd ~/.claude/projects && find . -name '*.jsonl' -mmin -$minutes -printf '%P\\n'").lines().mapNotNull(::targetOf)
                    var records = 0
                    for (target in targets) {
                        records += readWhole(c, target) { raw, line ->
                            (line as? HelperLine.Record)?.model?.takeIf { '/' !in target && it.startsWith("claude-") && !ContextGauge.knows(it) }?.let { models.getOrPut(it, ::sortedSetOf) += host.name }
                            val why = TranscriptShape.why(line) ?: return@readWhole
                            problems.getOrPut(reportWords(why) to TranscriptShape.signature(raw)) { Problem(TranscriptShape.of(raw)) }.apply { hosts += host.name; count++ }
                        }
                    }
                    report += "host\t${host.name}\tfiles=${targets.size}\trecords=$records\tms=${(System.nanoTime() - started) / 1_000_000}"
                }
            } catch (e: Exception) {
                failed[host.name] = "${e::class.simpleName}: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}"
            }
        }
        failed.forEach { (host, why) -> report += "failed\t$host\t$why" }
        problems.forEach { (k, p) -> report += "problem\t${k.first}\t${k.second}\t${p.count}\t${p.hosts.joinToString(",")}\t${p.shape.orEmpty()}" }
        models.forEach { (model, hosts) -> report += "model\t$model\t${hosts.joinToString(",")}" }
        reportTo?.writeText(report.joinToString("\n", postfix = "\n"))
        println(report.joinToString("\n"))
        assertEquals(emptyMap(), failed)
        assertEquals(emptyList(), problems.keys.toList())
    }

    // The daily check's alert (outside this repo) is in Korean and keys what it already sent by these words.
    private fun reportWords(why: TranscriptShape.OddWhy): String = when (why) {
        TranscriptShape.OddWhy.Unreadable -> "못 읽음"
        TranscriptShape.OddWhy.Salvaged -> "형식 바뀜 — 글자만 살림"
        is TranscriptShape.OddWhy.Skipped -> "모르는 칸 ${why.fields}개 빠짐"
    }

    /** Every line of one transcript, last page first, each as the helper sent it and as the app reads it. Returns the line count. */
    private suspend fun readWhole(c: SshConnection, target: String, each: (String, HelperLine) -> Unit): Int {
        var end = -1L
        var count = 0
        do {
            val lines = c.exec(TranscriptCommands.page(target, end, PAGE_BYTES)).lineSequence().filter { it.isNotBlank() }.toList()
            val page = TranscriptParser.parse(lines.first()) as HelperLine.Page
            lines.drop(1).forEach { raw -> count++; each(raw, TranscriptParser.parse(raw, sidechain = '/' in target)) }
            end = page.from
        } while (page.from > 0)
        return count
    }

    /** What the app could open: a conversation, or one of its subagents (D22) — not workflow agents, which it never lists. */
    private fun targetOf(path: String): String? =
        SESSION.matchEntire(path)?.let { it.groupValues[1] }
            ?: AGENT.matchEntire(path)?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }

    private companion object {
        val SESSION = Regex("""[^/]+/([0-9a-f-]{36})\.jsonl""")
        val AGENT = Regex("""[^/]+/([0-9a-f-]{36})/subagents/agent-(a[0-9a-f]{6,40})\.jsonl""")

        /** Bigger pages than the phone asks for: fewer round trips over a few hundred MB. */
        const val PAGE_BYTES = 4 shl 20
    }
}
