package com.yorahm.watch

import com.yorahm.core.system.OwnCommands
import com.yorahm.watch.OwnSetup.Doing
import com.yorahm.watch.OwnSetup.End
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Yorahm's own session system is put on a machine, and taken away (D254). What that does there: core's OwnSystemTest. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnSetupTest {
    private val nothing = """{"sct":"done","ok":true,"python":"3.12.3","others":[],"version":null,"free":true,"sessions":[],"unreachable":[]}"""
    private fun there(version: String = "1") = """{"sct":"done","ok":true,"python":"3.12.3","others":[],"version":"$version","free":true,"runs":true,"ends":false,"sessions":[],"unreachable":[]}"""

    /** Each answer takes a second. "server" is linked, no other machine is. */
    private inner class Rig(scope: TestScope) {
        val ssh = FakeSsh()
        val server = ssh.Conn("server").apply { answerMs = 1_000; reply = { if (it == OwnCommands.look()) looks else says } }
        var looks = nothing
        var says = """{"sct":"done","ok":true,"version":"1"}"""
        val changed = mutableListOf<String>()
        var held = 0
        val setup = OwnSetup(scope.backgroundScope, { _, block -> held++; try { block() } finally { held-- } }, { host -> server.takeIf { host == "server" } }, { changed += it })
        val now get() = setup.of("server")
    }

    @Test
    fun `an install is followed by a look, and the machine is asked anew what it has`() = runTest {
        val rig = Rig(this)
        rig.looks = there()
        assertTrue(rig.setup.install("server"))
        advanceTimeBy(500)
        assertEquals(Doing.INSTALLING to 1, rig.now.doing to rig.held, "the machine stays linked, whatever becomes of the screen")
        advanceTimeBy(2_000)
        assertEquals(listOf(OwnCommands.install(), OwnCommands.look()), rig.server.execs)
        assertEquals(listOf(OwnCommands.program.toList()), rig.server.inputs.map { it.toList() }, "the program goes along with the first")
        assertEquals(listOf<Any?>(null, Doing.INSTALLING, End.Done, "1", 0), listOf(rig.now.doing, rig.now.last, rig.now.end, rig.now.told?.version, rig.held))
        assertEquals(listOf("server"), rig.changed)
        rig.setup.seen("server")
        assertEquals(listOf(null, null, "1"), listOf(rig.now.last, rig.now.end, rig.now.told?.version))
    }

    @Test
    fun `a look does not hold the connections, also where it waits for a machine that is not linked`() = runTest {
        val rig = Rig(this)
        rig.setup.look("server"); rig.setup.look("nas")
        advanceTimeBy(500)
        assertEquals(listOf(Doing.LOOKING, Doing.LOOKING, 0), listOf(rig.now.doing, rig.setup.of("nas").doing, rig.held), "what is paired meanwhile is followed at once")
        advanceTimeBy(16_000)
        assertEquals(listOf(null, null, true), listOf(rig.now.doing, rig.setup.of("nas").doing, rig.setup.of("nas").asked))
    }

    @Test
    fun `one thing at a time - a second tap does nothing, and after the first there is room again`() = runTest {
        val rig = Rig(this)
        assertTrue(rig.setup.install("server"))
        assertFalse(rig.setup.install("server"))
        assertFalse(rig.setup.look("server"))
        assertTrue(rig.setup.look("nas"), "another machine is a matter of its own")
        advanceTimeBy(3_000)
        assertEquals(1, rig.server.execs.count { it == OwnCommands.install() })
        assertTrue(rig.setup.look("server"))
    }

    @Test
    fun `a look alone changes nothing, and leaves standing how the last thing ended`() = runTest {
        val rig = Rig(this)
        rig.says = """{"sct":"done","ok":false,"why":"others","others":["hc"]}"""
        rig.setup.install("server")
        advanceTimeBy(3_000)
        assertEquals(listOf("hc"), (rig.now.end as End.Refused).reply.others)
        rig.changed.clear()
        rig.setup.look("server")
        advanceTimeBy(3_000)
        assertTrue(rig.now.end is End.Refused && rig.changed.isEmpty())
    }

    @Test
    fun `not linked is nothing done, and an answer that never came is not known, but looked after`() = runTest {
        val rig = Rig(this)
        rig.setup.install("nas")
        runCurrent()
        assertEquals(End.Offline to null, rig.setup.of("nas").let { it.end to it.doing })
        assertTrue(rig.changed.isEmpty())
        // The connection breaks off, or a login shell says something else: it may have been done all the same.
        rig.looks = there()
        for (said in listOf("", "bash: python3: command not found", """{"ok":true}""")) {
            rig.says = said
            rig.setup.install("server")
            advanceTimeBy(3_000)
            assertEquals(End.Unknown to "1", rig.now.end to rig.now.told?.version, said)
        }
        rig.server.breaks()
        rig.setup.install("server")
        advanceTimeBy(3_000)
        assertEquals(listOf(End.Unknown, null, null, true), listOf(rig.now.end, rig.now.told, rig.now.doing, rig.now.asked))
    }

    @Test
    fun `what goes with a removal is what the person was told, and more than that takes nothing away`() = runTest {
        val rig = Rig(this)
        rig.says = """{"sct":"done","ok":false,"why":"changed"}"""
        rig.setup.remove("server", OwnCommands.Removal("1", setOf("y.bbbbbbbb", "y.aaaaaaaa")), alsoLinger = true)
        advanceTimeBy(3_000)
        assertTrue(rig.server.execs.first().endsWith(" own_remove off checked 1 y.aaaaaaaa y.bbbbbbbb"), rig.server.execs.first().takeLast(80))
        assertEquals("changed", (rig.now.end as End.Refused).reply.why)
        assertEquals(Doing.REMOVING, rig.now.last)
    }

    @Test
    fun `isGoing holds while installing, removing or setting, and not while only looking`() = runTest {
        val rig = Rig(this)
        assertFalse(rig.setup.isGoing)
        rig.setup.look("server")
        advanceTimeBy(500)
        assertFalse(rig.setup.isGoing, "looking alone must not keep the service alive")
        advanceTimeBy(2_000)
        assertFalse(rig.setup.isGoing)
        rig.setup.install("server")
        advanceTimeBy(500)
        assertTrue(rig.setup.isGoing)
        advanceTimeBy(3_000)
        assertFalse(rig.setup.isGoing)
    }

    @Test
    fun `look waits up to 15 s for a machine to link, and stops with null when it never does`() = runTest {
        val rig = Rig(this)
        var linked = false
        val setup = OwnSetup(
            backgroundScope,
            { _, block -> block() },
            { host -> rig.server.takeIf { host == "server" && linked } },
            { rig.changed += it },
        )
        rig.looks = there()
        setup.look("server")
        advanceTimeBy(3_000)
        linked = true
        advanceTimeBy(2_000)
        assertEquals(listOf<Any?>(null, true, "1"), listOf(setup.of("server").doing, setup.of("server").asked, setup.of("server").told?.version))

        setup.look("nas")
        advanceTimeBy(16_000)
        assertEquals(listOf<Any?>(null, true, null), listOf(setup.of("nas").doing, setup.of("nas").asked, setup.of("nas").told))
    }

    @Test
    fun `limits switch sends own_limits and refreshes look (D282)`() = runTest {
        val rig = Rig(this)
        rig.looks = """{"sct":"done","ok":true,"python":"3.12.3","others":[],"version":"1","free":true,"runs":true,"ends":false,"limits_relaxed":true,"sessions":[],"unreachable":[]}"""
        rig.says = """{"sct":"done","ok":true,"limits_relaxed":true}"""
        assertTrue(rig.setup.limits("server", true))
        advanceTimeBy(3_000)
        assertEquals(listOf(OwnCommands.limits(true), OwnCommands.look()), rig.server.execs)
        assertEquals(End.Done to true, rig.now.end to rig.now.told?.limitsRelaxed)
    }
}
