package com.yorahm.watch

import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** When a machine is asked for the limits of an agent's accounts, and what is kept of its answers: the same for every agent (D208, D236, D242). */
@OptIn(ExperimentalCoroutinesApi::class)
class QuotaFeedTest {
    /** All that a machine has said. */
    private data class Said(val answers: List<String?> = emptyList(), val atMs: Long = 0, val old: Boolean = false) : QuotaHost<Said, String> {
        override fun offline() = copy(old = true)
        override fun refresh(host: String, batch: String?, nowMs: Long) = Said(answers + batch, nowMs)
    }

    private inner class Rig(val scope: TestScope) {
        /** The second and the machine of each question, and the terminals that went along. */
        val asked = mutableListOf<String>()
        var answer: suspend (host: String) -> String? = { "ok" }
        var wallMs = 5_000_000L
        var terminals = emptyMap<String, List<String>>()
        val feed = QuotaFeed<Said, String>(
            { host, terminals -> asked += "${scope.currentTime / 1000.0} $host${terminals.joinToString("") { " $it" }}".replace(".0 ", " "); answer(host) },
            retryable = { it == "retry" }, unasked = Said(), elapsedMs = { scope.currentTime }, clockMs = { wallMs },
        )
        private var polling: Job? = null

        /** The app comes to the front, or its screen is built again, with these machines connected. */
        fun front(vararg connected: String) { away(); polling = scope.launch { feed.poll(SessionControl({ null }), connected.toList()) { terminals } }; scope.runCurrent() }
        fun away() { polling?.cancel(); scope.runCurrent() }
        fun pass(seconds: Int) { scope.advanceTimeBy(seconds * 1_000L); scope.runCurrent() }
        fun asks(during: () -> Unit): List<String> { asked.clear(); during(); return asked.toList() }
    }
    private fun rig(body: Rig.() -> Unit) = runTest { Rig(this).apply { body(); away() } }

    @Test
    fun `asked at once, then every minute - after failures every two, four and five, and again every minute once it answers`() = rig {
        val answers = ArrayDeque(listOf("ok", "ok", null, "retry", null, null, "ok", "ok", null, "ok"))
        answer = { answers.removeFirst() }
        assertEquals(
            listOf("0 desk", "60 desk", "120 desk", "240 desk", "480 desk", "780 desk", "1080 desk", "1140 desk", "1200 desk", "1320 desk"),
            asks { front("desk"); pass(1_379) },
        )
    }

    @Test
    fun `a screen that is built again waits for as long as was left, a machine that is new is asked at once (D242)`() = rig {
        front("desk")
        pass(20)
        assertEquals(emptyList(), asks { front("desk") })
        assertEquals(listOf("20 server"), asks { front("desk", "server") })
        assertEquals(listOf("60 desk"), asks { pass(59) })
        assertEquals(listOf("80 server"), asks { pass(1) })
        away()
        pass(20)
        assertEquals(listOf("120 desk"), asks { front("desk", "server"); pass(20) }, "the time went on while the app was away")
        away()
        pass(600)
        assertEquals(listOf("720 desk", "720 server"), asks { front("desk", "server") }, "and is over")
    }

    @Test
    fun `how often a machine has failed is kept too, for each of its own (D242)`() = rig {
        answer = { if (it == "desk") null else "ok" }
        front("desk", "server")
        assertEquals(listOf("60 server"), asks { front("desk", "server"); pass(60) })
        away()
        assertEquals(listOf("120 desk"), asks { front("desk"); pass(60) })
        assertEquals(listOf("360 desk"), asks { front("desk"); pass(299) }, "the second failure in a row")
    }

    @Test
    fun `another session asks again, the same ones on a screen that is built again do not (D242)`() = rig {
        val one = mapOf("desk" to listOf("t5")); val two = mapOf("desk" to listOf("t5", "t6"))
        front("desk")
        pass(10)
        assertEquals(emptyList(), asks { feed.sessionsAre(emptyMap()); pass(0) }, "without any session nobody waits for it")
        assertEquals(listOf("10 desk"), asks { feed.sessionsAre(one); pass(0) })
        assertEquals(emptyList(), asks { feed.sessionsAre(one); front("desk"); feed.sessionsAre(one); pass(5) })
        assertEquals(listOf("15 desk"), asks { feed.sessionsAre(two); pass(0) }, "one has started")
        assertEquals(listOf("15 desk"), asks { feed.sessionsAre(one); pass(0) }, "one has ended")
        assertEquals(emptyList(), asks { feed.sessionsAre(emptyMap()); pass(0) })
        assertEquals(listOf("15 desk"), asks { feed.sessionsAre(one); pass(0) })
        assertEquals(listOf("75 desk"), asks { pass(60) }, "a minute from the last time")
    }

    @Test
    fun `a machine that comes with a session of its own is one question to each, not two to itself`() = rig {
        front("desk")
        pass(10)
        assertEquals(listOf("10 desk", "10 server"), asks { away(); feed.sessionsAre(mapOf("server" to listOf("t1"))); front("desk", "server") })
    }

    @Test
    fun `asked for by hand, every machine is asked at once, also while it is being asked`() = rig {
        answer = { delay(3_000); if (it == "desk") null else "ok" }
        front("desk", "server")
        pass(10)
        assertEquals(listOf("10 desk", "10 server"), asks { feed.refresh(); feed.refresh(); pass(0) })
        assertEquals(listOf("13 desk", "13 server"), asks { pass(1); feed.refresh(); feed.refresh(); pass(2) }, "once more when these have answered")
        assertEquals(emptyList(), asks { pass(50) })
        away()
        assertEquals(emptyList(), asks { feed.refresh() })
        assertEquals(listOf("63 desk"), asks { front("desk") }, "it waits for the app to come back")
    }

    @Test
    fun `it says that it asks from the first question to the last answer, or until nobody looks`() = rig {
        answer = { host -> delay(if (host == "desk") 1_000 else 3_000); host }
        val refreshing = { feed.state.value.refreshing to feed.state.value.hosts.keys.toList() }
        assertEquals(false to emptyList<String>(), refreshing())
        front("desk", "server")
        assertEquals(listOf("0 desk", "0 server"), asked.toList(), "both at once")
        assertEquals(true to emptyList<String>(), refreshing())
        pass(1)
        assertEquals(true to listOf("desk"), refreshing())
        pass(2)
        assertEquals(false to listOf("desk", "server"), refreshing())
        pass(61)
        assertEquals(true to listOf("desk", "server"), refreshing())
        away()
        assertEquals(false to listOf("desk", "server"), refreshing())
    }

    @Test
    fun `where the agent runs goes along, as it is when the machine is asked`() = rig {
        terminals = mapOf("desk" to listOf("t5", "t6"), "nas" to listOf("t1"))
        assertEquals(listOf("0 desk t5 t6", "0 server"), asks { front("desk", "server") })
        terminals = mapOf("server" to listOf("t7"))
        assertEquals(listOf("60 desk", "60 server t7"), asks { pass(60) })
    }

    @Test
    fun `what a machine said stays when it is gone, as old, and so does all it said before`() = rig {
        front("desk", "server")
        wallMs += 90_000_000 // the phone's clock is set: that is when it was read, and no reason to wait or to hurry
        assertEquals(listOf("60 desk", "60 server"), asks { pass(60) })
        assertEquals(Said(listOf("ok", "ok"), 95_000_000), feed.state.value.hosts["desk"])
        assertEquals(mapOf("desk" to false, "server" to true), feed.state.value.among(listOf("desk", "nas")).mapValues { it.value.old })
        assertEquals(listOf("120 desk"), asks { front("desk"); pass(60) })
        assertEquals(listOf<String?>("ok", "ok"), feed.state.value.among(listOf("desk"))["server"]?.answers)
        assertEquals(emptyList(), asks { front(); feed.refresh(); pass(600) }, "nobody is connected")
    }

    /** An agent's own feed on a machine that answers [ready] and then 「retry」. [read] = what a session of that agent shows: how much is used, and if that is old. */
    private fun <H : QuotaHost<H, B>, B> own(question: String, ready: String, feed: (() -> Long) -> QuotaFeed<H, B>, read: (Map<String, H>) -> Pair<Double?, Boolean>?) = runTest {
        val machine = FakeSsh().Conn("desk")
        fun answer(account: String) { machine.streams.last().say("""{"defaultProfile":"p","profiles":{"p":$account},"terminals":{"t5":"p"}}"""); runCurrent() }
        val limits = feed { currentTime }
        backgroundScope.launch { limits.poll(SessionControl({ machine }), listOf("desk")) { mapOf("desk" to listOf("t5")) } }
        runCurrent()
        assertEquals(RemoteCommand.untilStdinCloses(question), machine.streams.single().command)
        assertEquals(null, read(limits.state.value.among(listOf("desk"))))
        answer(ready)
        assertEquals(30.0 to false, read(limits.state.value.among(listOf("desk"))))
        advanceTimeBy(60_001)
        answer("""{"status":"retry"}""")
        assertEquals(30.0 to true, read(limits.state.value.among(listOf("desk"))))
        advanceTimeBy(119_000)
        assertEquals(2, machine.streams.size, "that was a failure")
        advanceTimeBy(1_001)
        assertEquals(3, machine.streams.size)
    }

    @Test
    fun `Codex's asks Codex's own helper`() = own(
        CodexTranscript.accountUsage(listOf("t5")), """{"status":"ready","limits":[{"used_percent":30,"window_minutes":300,"resets_at":9000}]}""", QuotaFeed.Companion::codex,
    ) { hosts -> CodexQuotaView(hosts).forSession("desk/t5", 0)?.let { it.report.limits.single().used to it.stale } }

    @Test
    fun `Antigravity's asks Antigravity's`() = own(
        AgyTranscript.accountUsage(listOf("t5")), """{"status":"ready","groups":[{"name":"Gemini Models","buckets":[{"window":"weekly","used_percent":30}]}]}""", QuotaFeed.Companion::agy,
    ) { hosts -> AgyQuotaView(hosts).forSession("desk/t5", 0)?.let { it.groups.single().buckets.single().used to it.stale } }
}
