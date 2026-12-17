package com.yorahm.watch

import com.yorahm.core.transcript.AgyTranscript.AccountQuota
import com.yorahm.core.transcript.AgyTranscript.AccountUsageBatch
import com.yorahm.core.transcript.AgyTranscript.Bucket
import com.yorahm.core.transcript.AgyTranscript.QuotaGroup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgyQuotaTest {
    @Test
    fun `ready multi-group quota maps to session and summary without fabricating windows`() {
        val groups = listOf(
            QuotaGroup("Gemini Models", listOf(Bucket("gemini-weekly", "Weekly", "weekly", 12.0, 6000), Bucket("gemini-5h", "5h", "5h", 4.0, 2000))),
            QuotaGroup("Claude and GPT models", listOf(Bucket("3p-weekly", "Weekly", "weekly", 0.0, null))),
        )
        val host = AgyQuotaHost().refresh("desk", AccountUsageBatch("p1", mapOf("p1" to AccountQuota("ready", groups)), mapOf("t1" to "p1")), 1000)
        val view = AgyQuotaView(mapOf("desk" to host))

        val reading = assertNotNull(view.forSession("desk/t1", 1000))
        assertEquals(2, reading.groups.size)
        assertFalse(reading.stale)
        assertEquals(1, view.summaries(1000).size)
        assertTrue(view.hasData())
        assertFalse(view.unauthenticated())
        assertFalse(view.missing())
    }

    @Test
    fun `retry and offline retain stale reading while unauthenticated and missing clear cache`() {
        val groups = listOf(QuotaGroup("Gemini Models", listOf(Bucket("gemini-weekly", "Weekly", "weekly", 25.0, 6000))))
        val initial = AgyQuotaHost().refresh("desk", AccountUsageBatch("p1", mapOf("p1" to AccountQuota("ready", groups)), mapOf("t1" to "p1")), 1000)

        val offline = AgyQuotaView(mapOf("desk" to initial.offline()))
        assertTrue(assertNotNull(offline.forSession("desk/t1", 2000)).stale)

        val retried = initial.refresh("desk", AccountUsageBatch("p1", mapOf("p1" to AccountQuota("retry")), mapOf("t1" to "p1")), 3000)
        val staleReading = assertNotNull(AgyQuotaView(mapOf("desk" to retried)).forSession("desk/t1", 3000))
        assertTrue(staleReading.stale)
        assertEquals(1000L, staleReading.checkedAtMs)

        val loggedOut = initial.refresh("desk", AccountUsageBatch("p1", mapOf("p1" to AccountQuota("unauthenticated")), emptyMap()), 4000)
        val outView = AgyQuotaView(mapOf("desk" to loggedOut))
        assertNull(outView.forSession("desk/t1", 4000))
        assertTrue(outView.unauthenticated())
        assertFalse(outView.hasData())

        val missing = initial.refresh("desk", AccountUsageBatch("p1", mapOf("p1" to AccountQuota("missing")), emptyMap()), 5000)
        val missingView = AgyQuotaView(mapOf("desk" to missing))
        assertTrue(missingView.missing())
        assertFalse(missingView.hasData())
    }

    @Test
    fun `one ready host stays visible even when other hosts are missing or unauthenticated`() {
        val groups = listOf(QuotaGroup("Gemini Models", listOf(Bucket("gemini-weekly", "Weekly", "weekly", 10.0, 6000))))
        val desk = AgyQuotaHost().refresh("desk", AccountUsageBatch("p1", mapOf("p1" to AccountQuota("ready", groups)), mapOf("t1" to "p1")), 1000)
        val server = AgyQuotaHost().refresh("server", AccountUsageBatch("p2", mapOf("p2" to AccountQuota("missing")), emptyMap()), 1000)
        val nas = AgyQuotaHost().refresh("nas", AccountUsageBatch("p3", mapOf("p3" to AccountQuota("unauthenticated")), emptyMap()), 1000)

        val view = AgyQuotaView(mapOf("desk" to desk, "server" to server, "nas" to nas))
        assertTrue(view.hasData())
        assertFalse(view.unauthenticated())
        assertFalse(view.missing())
        assertEquals(listOf("desk"), view.summaries(1000).map { it.source })
        assertEquals(10, assertNotNull(view.forSession("desk/t1", 1000)).groups.single().activeBucket("weekly", 1000)?.used)
    }
}
