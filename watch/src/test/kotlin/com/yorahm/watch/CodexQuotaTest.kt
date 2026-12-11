package com.yorahm.watch

import com.yorahm.core.transcript.CodexTranscript.AccountQuota
import com.yorahm.core.transcript.CodexTranscript.AccountUsageBatch
import com.yorahm.core.transcript.CodexTranscript.Limit
import com.yorahm.core.transcript.CodexTranscript.UsageReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CodexQuotaTest {
    @Test
    fun `same accounts share the freshest official reading and other accounts stay separate`() {
        val desk = host("desk", "alpha", 10, 1000)
        val server = host("server", "alpha", 30, 2000)
        val other = host("other", "beta", 65, 2500)
        val unknown = host("unknown", null, 80, 2500)
        val view = CodexQuotaView(mapOf("desk" to desk, "server" to server, "other" to other, "unknown" to unknown))

        assertEquals(30, assertNotNull(view.forSession("desk/t1", 3000)).percent())
        assertEquals(65, assertNotNull(view.forSession("other/t1", 3000)).percent())
        assertEquals(80, assertNotNull(view.forSession("unknown/t1", 3000)).percent())
        assertNull(view.forSession("server/t2", 3000))
        assertEquals(listOf(30, 65, 80), view.summaries(3000).map { it.percent() }.sorted())
    }

    @Test
    fun `retry retains only the matching profile and marks the last successful read`() {
        val previous = host("desk", "alpha", 10, 1000)
        val previousView = CodexQuotaView(mapOf("desk" to previous.offline()))
        assertTrue(assertNotNull(previousView.forSession("desk/t1", 3000)).stale)
        val retry = previous.refresh("desk", batch("profile", AccountQuota("retry")), 3000)
        val reading = assertNotNull(CodexQuotaView(mapOf("desk" to retry)).forSession("desk/t1", 3000))
        assertEquals(1000L, reading.updatedAtMs)
        assertTrue(reading.stale)
        val changed = previous.refresh("desk", batch("other-profile", AccountQuota("retry")), 3000)
        assertNull(CodexQuotaView(mapOf("desk" to changed)).forSession("desk/t1", 3000))
    }

    @Test
    fun `explicit unavailability removes the official cache and allows only exact-session fallback`() {
        val previous = host("desk", "alpha", 10, 1000)
        val recent = UsageReport("1970-01-01T00:00:02Z", listOf(Limit(42.0, 10080, 100)))
        val unavailable = batch("profile", AccountQuota("unsupported")).copy(recent = mapOf("t1" to recent))
        val inactive = previous.refresh("desk", unavailable, 3000)
        val view = CodexQuotaView(mapOf("desk" to inactive, "other" to host("other", "alpha", 91, 2500)))
        val fallback = assertNotNull(view.forSession("desk/t1", 3000))
        assertEquals(42, fallback.percent())
        assertEquals(2000L, fallback.updatedAtMs)
        assertTrue(fallback.stale)
        assertNull(view.forSession("desk/t2", 3000))
        assertTrue(view.summaries(100_000).isEmpty())
    }

    private fun batch(profile: String, reply: AccountQuota) =
        AccountUsageBatch(profile, mapOf(profile to reply), mapOf("t1" to profile))

    private fun host(name: String, id: String?, percent: Int, nowMs: Long) =
        CodexQuotaHost().refresh(
            name, batch("profile", AccountQuota("ready", id, listOf(Limit(percent.toDouble(), 10080, 100)))), nowMs,
        )

    private fun CodexQuotaReading.percent(): Int = report.limits.single().used!!.toInt()
}
