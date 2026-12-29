package com.yorahm.watch

import com.yorahm.core.system.Can
import com.yorahm.watch.NoStart.Why
import com.yorahm.watch.NewSessionRule.Folders
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the form for a new session offers, by what the machines have (D98, D264). */
class NewSessionRuleTest {
    private val typed = setOf(Can.READ, Can.WORDS, Can.KEYS, Can.START)
    private val hosts = listOf("none", "looked", "off", "desk", "server")

    /** desk has hc; the first three can begin none, each for a reason of its own. Of server nothing is known yet. */
    private val state = WatchState(
        systems = mapOf("off" to mapOf("herdr" to SystemState.NOT_RUNNING)),
        systemsCan = mapOf("none" to emptyMap(), "looked" to mapOf("herdr" to setOf(Can.READ)), "off" to mapOf("herdr" to typed), "desk" to mapOf("hc" to Can.ALL)),
    )
    private val why = state::noStart

    @Test
    fun `the first machine that can begin one is chosen, one of which nothing is known yet as well`() {
        assertEquals("desk", NewSessionRule.first(hosts, why))
        assertEquals("server", NewSessionRule.first(hosts - "desk", why))
        assertEquals("desk", NewSessionRule.first(listOf("desk", "server"), why), "with hc it is simply the first")
        assertEquals("" to "", NewSessionRule.first(listOf("none", "looked", "off"), why) to NewSessionRule.first(emptyList(), why))
    }

    @Test
    fun `one that turns out to have nothing does not stay chosen, unless somebody has chosen it`() {
        assertEquals(listOf("desk", "desk", "server"), listOf("none", "", "server").map { NewSessionRule.settled(it, byHand = false, hosts, why) })
        assertEquals(listOf("none", "server"), listOf("none", "server").map { NewSessionRule.settled(it, byHand = true, hosts, why) })
        assertEquals("off", NewSessionRule.settled("off", byHand = false, listOf("none", "off"), why), "there is no other")
    }

    @Test
    fun `each of the others stands there grey, with its reason`() {
        assertEquals(listOf("none" to NoStart(Why.NO_SYSTEM), "looked" to NoStart(Why.CANNOT, "herdr"), "off" to NoStart(Why.NOT_RUNNING, "herdr")), NewSessionRule.grey(hosts, why))
        assertEquals(emptyList(), NewSessionRule.grey(listOf("desk", "server"), why))
    }

    @Test
    fun `nobody waits for the folders of a machine on which none can be begun, nor of none at all`() {
        assertEquals(listOf("desk", "server"), hosts.plus("").filter { NewSessionRule.folders(it, why, linked = true, asked = false, loaded = false) == Folders.COMING })
        assertEquals(setOf(Folders.NOTHING), hosts.map { NewSessionRule.folders(it, why, linked = true, asked = true, loaded = true) }.toSet())
    }

    @Test
    fun `a machine that is not linked is not told as loading, and one that gave no answer neither`() {
        // Right after the pairing: loading stood there for good, although nothing was on its way.
        assertEquals(Folders.NOT_LINKED, NewSessionRule.folders("desk", why, linked = false, asked = false, loaded = false))
        assertEquals(Folders.COMING, NewSessionRule.folders("desk", why, linked = true, asked = false, loaded = false))
        assertEquals(Folders.UNREAD, NewSessionRule.folders("desk", why, linked = true, asked = true, loaded = false))
        // Its link went after they were read: they stay.
        assertEquals(Folders.NOTHING, NewSessionRule.folders("desk", why, linked = false, asked = false, loaded = true))
    }

    @Test
    fun `it can be sent off with a machine that can begin one, a name and a command, and once`() {
        assertEquals(listOf("desk", "server"), hosts.plus("").filter { NewSessionRule.opens(it, why, "demo", "claude", busy = false) })
        assertEquals(listOf(false, false, false), listOf(NewSessionRule.opens("desk", why, " ", "claude", busy = false), NewSessionRule.opens("desk", why, "demo", "", busy = false), NewSessionRule.opens("desk", why, "demo", "claude", busy = true)))
    }
}
