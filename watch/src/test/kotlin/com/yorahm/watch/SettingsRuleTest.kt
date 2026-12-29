package com.yorahm.watch

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.system.Can
import com.yorahm.core.system.SessionSystems
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the settings say of the session systems that the machines have (D47, D264). */
class SettingsRuleTest {
    private val hosts = listOf("server", "desk", "nas")
    private val looked = setOf(Can.READ)

    /** Which sessions cannot ring while server alone stays connected. A machine without a word here is one of which nothing is known. */
    private fun unheard(vararg machines: Pair<String, Map<String, Set<Can>>>, listens: Boolean = true) =
        SettingsRule.unheard(WatchState(systemsCan = machines.toMap()), "server", hosts, listens).joinToString { (host, system) -> "$system on $host" }

    @Test
    fun `one on another machine is heard of only where the same system runs on the machine that stays connected, and passes it on`() {
        val hc = "hc" to Can.ALL
        val herdr = "herdr" to looked
        val table = listOf(
            // hc passes on what the hc of the others tells. With hc on all of them there is nothing to be said.
            unheard("server" to mapOf(hc), "desk" to mapOf(hc), "nas" to mapOf(hc)) to "",
            unheard("server" to mapOf(hc), "desk" to mapOf(hc, herdr), "nas" to mapOf("yorahm" to looked)) to "herdr on desk, yorahm on nas",
            unheard("server" to mapOf(hc, herdr), "desk" to mapOf(hc, herdr)) to "herdr on desk",
            // Another one can pass on as well, but only its own.
            unheard("server" to mapOf("herdr" to looked + Can.RELAY), "desk" to mapOf(hc, herdr)) to "hc on desk",
            unheard("server" to emptyMap(), "desk" to mapOf(hc), "nas" to emptyMap()) to "hc on desk",
            // What the machine itself has is heard, whatever it passes on.
            unheard("server" to mapOf(herdr)) to "",
        )
        for ((i, row) in table.withIndex()) assertEquals(row.second, row.first, "row $i")
    }

    @Test
    fun `nothing is said of what is not known, nor where nobody listens while the app is closed`() {
        val desk = "desk" to mapOf("herdr" to looked)
        assertEquals("", unheard(desk), "what stays connected may have anything")
        assertEquals("", unheard("server" to mapOf("hc" to Can.ALL)))
        assertEquals("herdr on desk" to "", unheard("server" to mapOf("hc" to Can.ALL), desk) to unheard("server" to mapOf("hc" to Can.ALL), desk, listens = false))
        assertEquals(emptyList(), SettingsRule.unheard(null, "server", hosts, listens = true))
        assertEquals(emptyList(), SettingsRule.unheard(WatchState(systemsCan = mapOf("server" to mapOf("hc" to Can.ALL), desk)), "server", listOf("server", "nas"), listens = true), "a row that is taken off the screen goes from here as well")
    }

    @Test
    fun `where nothing keeps the place for a session that an agent opens, that is said`() {
        fun noPlace(vararg systems: Set<Can>) = SettingsRule.noPlace(WatchState(systemsCan = mapOf("desk" to systems.withIndex().associate { "${it.index}" to it.value })), "desk")
        assertEquals(listOf(false, false, true, true), listOf(noPlace(Can.ALL), noPlace(looked, Can.ALL), noPlace(looked), noPlace(looked, Can.ALL - Can.LABEL)))
        assertEquals(listOf(false, false, false), listOf(noPlace(), SettingsRule.noPlace(WatchState(), "desk"), SettingsRule.noPlace(null, "desk")), "nothing is known, or there is nothing at all")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `with hc on every machine they say nothing, before the machines have answered as after it`() = runTest {
        val herdr = WholeRecords("herdr", "h")
        val ssh = FakeSsh(SessionSystems(listOf(HcSystem, herdr))).apply { answersMs = 1_000 }
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts, "server"), backgroundScope, clock = { testScheduler.currentTime }, systems = SessionSystems(listOf(HcSystem, herdr)))
        fun said() = SettingsRule.unheard(sup.state.value, "server", hosts, listens = true) to hosts.filter { SettingsRule.noPlace(sup.state.value, it) }
        assertEquals(emptyList<Pair<String, String>>() to emptyList(), said())
        sup.start(Mode.FOREGROUND); runCurrent()
        assertEquals(emptyList<Pair<String, String>>() to emptyList(), said())
        hosts.forEach { ssh.stream(it, HcSystem.full).say(Hc.snapshot(1, Hc.terminal("t1", "done"))) }
        testScheduler.advanceTimeBy(1_001); runCurrent()
        assertEquals(emptyList<Pair<String, String>>() to emptyList(), said())
        // And the other way round: one of them gets another system as well.
        ssh.has["desk"] = FakeSsh.there(HcSystem, herdr); sup.retry(listOf("desk")); testScheduler.advanceTimeBy(1_001); runCurrent()
        assertEquals(listOf("desk" to "herdr") to emptyList(), said())
    }
}
