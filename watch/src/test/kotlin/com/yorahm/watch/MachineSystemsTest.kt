package com.yorahm.watch

import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.state.Alert
import com.yorahm.core.system.Can
import com.yorahm.core.system.SessionSystems
import com.yorahm.watch.Link.CONNECTING
import com.yorahm.watch.Link.DOWN
import com.yorahm.watch.Link.NO_SYSTEM
import com.yorahm.watch.Link.UP
import com.yorahm.watch.SystemState.SILENT
import com.yorahm.watch.SystemState.THERE
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which session systems a machine has it says itself: when it is connected, and when somebody opens the app (D264). */
@OptIn(ExperimentalCoroutinesApi::class)
class MachineSystemsTest {
    private val herdr = WholeRecords("herdr", "h")
    private val own = WholeRecords("yorahm", "y")
    private val known = SessionSystems(listOf(HcSystem, herdr, own))
    private fun there(vararg systems: SessionSystem, silent: List<SessionSystem> = emptyList()) = FakeSsh.there(*systems, silent = silent)

    /** One machine, desk, that says [has] when it is asked for its session systems. A stream whose system is not there ends at once, as on a real one. */
    private inner class Rig(private val scope: TestScope, has: String?, mode: Mode = Mode.FOREGROUND, answerMs: Long = 0) {
        val ssh = FakeSsh(known).apply { this.has["desk"] = has; answersMs = answerMs }
        var asClockIsRead: () -> Unit = {}
        val sup = Supervisor(
            ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts.take(1)), scope.backgroundScope, clock = { asClockIsRead(); scope.testScheduler.currentTime }, systems = known,
        )

        /** Every state that the link was in, also one that lasted for no time at all. */
        val links = mutableListOf<Link>()
        val alerts = mutableListOf<Alert>()
        private val looking = scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            launch { sup.alerts.collect { alerts += it } }
            sup.state.collect { s -> s.links["desk"]?.let { if (links.lastOrNull() != it) links += it } }
        }

        init { sup.start(mode); scope.runCurrent() }

        val desk get() = ssh.live.getValue("desk")
        val link get() = sup.state.value.links["desk"]
        val systems get() = sup.state.value.systems["desk"].orEmpty()

        /** What the notification says of alerts that cannot come. */
        val warning get() = NotificationPlan.ongoing(sup.state.value, WatchConfig(FakeSsh.hosts.take(1)), Toggles(), AppStrings.notificationWords("values")).warning
        fun command(system: SessionSystem) = if (sup.state.value.mode == Mode.FOREGROUND) system.full else system.background(includeWorking = true)

        /** Which of them have a stream at this moment that somebody listens to. */
        val heard get() = known.all.filter { system -> desk.streams.any { it.heard && it.command == command(system) } }

        /** How many streams each has had on this connection. */
        fun begun(system: SessionSystem) = desk.streams.count { it.command in listOf(system.full, system.background(true)) }
        fun stream(system: SessionSystem) = ssh.stream("desk", command(system))
        fun says(system: SessionSystem, vararg lines: String) { stream(system).say(*lines); scope.runCurrent() }
        fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }
        fun mode(mode: Mode) { scope.backgroundScope.launch { sup.setMode(mode) }; scope.runCurrent() }

        /** How often it is asked for its session systems in the time to come. */
        fun asked(ms: Long): Int { val before = desk.questions; pass(ms); return desk.questions - before }
        fun tap() { sup.retry(listOf("desk")); scope.runCurrent() }
        fun end() { sup.stop(); looking.cancel(); scope.runCurrent() }
    }

    private val hour = 3_600_000L
    private val list = Hc.snapshot(1, Hc.terminal("t4", "working"))

    // ── hc alone, as nearly everybody has it ─────────────────────────────────────────────────────────────────

    @Test
    fun `hc alone - its stream does not wait for the answer, and the answer changes nothing`() = runTest {
        val r = Rig(this, there(HcSystem), answerMs = 3_000)
        assertEquals(Triple(listOf(HcSystem), listOf(CONNECTING, UP), 1), Triple(r.heard, r.links.toList(), r.desk.questions))
        r.says(HcSystem, list)
        assertEquals(setOf("desk/t4"), r.sup.state.value.sessions.keys)
        val before = r.sup.state.value
        r.pass(3_001)
        assertEquals(before, r.sup.state.value)
        r.pass(8 * hour)
        assertEquals(Triple(before, 1, 1), Triple(r.sup.state.value, r.begun(HcSystem), r.desk.questions), "and it is not asked again by itself")
        assertEquals(HcSystem, r.sup.startsIn("desk"))
        assertEquals(HcSystem, r.sup.startsIn("elsewhere"), "one that is not linked says for itself that it is not")
    }

    @Test
    fun `it is asked once for each connection, when somebody opens the app and with a tap, and never else`() = runTest {
        val r = Rig(this, there(HcSystem), Mode.BACKGROUND)
        r.says(HcSystem, list)
        repeat(5) {
            assertEquals(1, r.desk.questions)
            r.pass(hour); r.sup.wake(); runCurrent()
            r.stream(HcSystem).ends(); r.pass(10 * 60_000); r.says(HcSystem, list)
            assertEquals(1, r.desk.questions, "a stream that ends asks nothing")
            r.stream(HcSystem).drop(); r.pass(60_001); r.says(HcSystem, list)
        }
        assertEquals(6 to 1, r.ssh.connects["desk"] to r.desk.questions)
        r.mode(Mode.FOREGROUND)
        assertEquals(2, r.desk.questions)
        r.mode(Mode.BACKGROUND)
        assertEquals(2, r.desk.questions)
        r.mode(Mode.FOREGROUND); r.tap()
        assertEquals(4, r.desk.questions)
    }

    // ── others ───────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `every system that the machine has gets a stream as soon as it has said so, and a new session goes to the first of them`() = runTest {
        for ((has, first) in listOf(listOf(HcSystem, herdr) to HcSystem, listOf(own, herdr) to herdr, listOf(own) to own)) {
            val r = Rig(this, there(*has.toTypedArray()), answerMs = 500)
            assertEquals(1 to 0, r.desk.streams.size to r.begun(has.last()))
            val asked = async { r.sup.startsIn("desk") } // somebody is quick
            r.pass(500)
            assertEquals(known.all.filter { it in has }, r.heard, "$has")
            assertEquals(first, asked.await())
            assertEquals(listOf(CONNECTING, UP), r.links, "hc has none here, and the phone knew that this can be so")
            r.says(has.last(), (has.last() as? WholeRecords)!!.run { list(record("$letter.1", "working", 1)) })
            assertEquals(mapOf(has.last().name to THERE) to 1, r.systems to r.desk.questions)
            r.end()
        }
    }

    @Test
    fun `one that gives no answer is there all the same - it is tried again, and new sessions go nowhere else`() = runTest {
        val r = Rig(this, there(herdr, silent = listOf(HcSystem)))
        assertEquals(listOf(HcSystem, herdr), r.heard)
        r.says(herdr, herdr.list())
        r.stream(HcSystem).ends(); runCurrent()
        assertEquals(Triple(UP, mapOf("hc" to SILENT, "herdr" to THERE), HcSystem), Triple(r.link, r.systems, r.sup.startsIn("desk")))
        assertEquals(listOf(LinkNote(DOWN, listOf("desk"), "hc")), r.sup.state.value.notes, "its sessions are missing, and that is said")
        r.pass(2_001); r.says(HcSystem, list)
        assertEquals(emptyList(), r.sup.state.value.notes)
    }

    @Test
    fun `a new session waits for the answer only as long as another system could go before the one that is known`() = runTest {
        suspend fun Rig.starts() = testScheduler.currentTime.let { from -> sup.startsIn("desk") to testScheduler.currentTime - from }
        val r = Rig(this, there(HcSystem, herdr), answerMs = 5_000)
        r.says(HcSystem, list)
        assertEquals(HcSystem to 0L, r.starts(), "hc speaks, and is the first of all")
        val other = Rig(this, there(herdr), answerMs = 5_000)
        other.pass(1_000)
        assertEquals(herdr to 4_000L, other.starts())
        runCurrent(); other.says(herdr, herdr.list()); other.tap(); other.pass(1_000)
        assertEquals(herdr to 4_000L, other.starts(), "hc may have come meanwhile")
        other.tap(); other.ssh.failNext["desk"] = 9; other.desk.breaks(); runCurrent()
        assertEquals(herdr to 0L, other.starts(), "a machine that is gone will not say it")

        // Somebody is as quick as can be: the machine has never said it, and has only just been connected.
        val quick = Rig(this, null)
        quick.ssh.has["desk"] = there(herdr); quick.desk.breaks(); runCurrent()
        val asked = async(UnconfinedTestDispatcher(testScheduler)) { quick.sup.state.first { it.links["desk"] == UP }; quick.sup.startsIn("desk") }
        quick.pass(10_000)
        assertEquals(herdr, asked.await())
    }

    // ── what they can ────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `what a system can is known by its own word, as far as the phone can do it too - also while it is silent, and until it says something else`() = runTest {
        val typed = WholeRecords("herdr", "h", types = true)
        val known = SessionSystems(listOf(HcSystem, typed, own))
        val ssh = FakeSsh(known).apply { has["desk"] = there(typed, own) }
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts.take(1)), backgroundScope, clock = { testScheduler.currentTime }, systems = known)
        fun can() = sup.state.value.systemsCan["desk"]?.mapValues { it.value.map { can -> can.name }.sorted().joinToString(" ") }
        fun says(system: WholeRecords, vararg lines: String) { ssh.stream("desk", system.full).say(*lines); runCurrent() }
        val (all, look) = Can.HC.map { it.name }.sorted().joinToString(" ") to "READ RELAY"
        sup.start(Mode.FOREGROUND); runCurrent()
        assertEquals(mapOf("herdr" to all, "yorahm" to look), can(), "neither has said a word: as much as the phone can do there")
        says(typed, typed.list(typed.record("h.1", "idle", 1), can = listOf("read", "kill"))); says(own, own.list(own.record("y.1", "idle", 1), can = listOf("read", "type", "start")))
        assertEquals(mapOf("herdr" to "END READ", "yorahm" to "READ"), can())
        assertEquals(mapOf("desk/h.1" to setOf(Can.READ, Can.END), "desk/y.1" to setOf(Can.READ)), sup.state.value.sessions.mapValues { it.value.can })
        ssh.stream("desk", typed.full).ends(); runCurrent()
        assertEquals("END READ" to emptySet(), can()!!["herdr"] to sup.state.value.sessions.keys - "desk/y.1")
        assertEquals(setOf(Can.READ, Can.END), sup.state.value.can("desk/h.1"), "and so it is with its sessions, which are not in the list just now")
        assertEquals("herdr" to NoStart(NoStart.Why.CANNOT, "herdr"), sup.state.value.run { startsIn("desk") to noStart("desk") })
        advanceTimeBy(2_001); says(typed, typed.list(can = listOf("read", "type", "start")))
        assertEquals("KEYS READ START WORDS", can()!!["herdr"])
        assertEquals(typed to null, sup.startsIn("desk") to sup.state.value.noStart("desk"))
        // The first system that can begin one, which need not be the first that is there.
        says(typed, typed.list(can = listOf("read")))
        assertEquals("READ", can()!!["herdr"], "it can say so at any time, and its stream goes on")
        assertEquals(typed, sup.startsIn("desk"), "none can, so it is the first that has to say why")
    }

    @Test
    fun `where one of two can begin a session it is the one that gets it`() = runTest {
        val first = WholeRecords("herdr", "h")
        val second = WholeRecords("yorahm", "y", types = true)
        val known = SessionSystems(listOf(HcSystem, first, second))
        val ssh = FakeSsh(known).apply { has["desk"] = there(first, second) }
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts.take(1)), backgroundScope, clock = { testScheduler.currentTime }, systems = known)
        sup.start(Mode.FOREGROUND); runCurrent()
        assertEquals(second to null, sup.startsIn("desk") to sup.state.value.noStart("desk"))
        // What the phone does to sessions goes by the same state, and knows the same systems.
        ssh.live.getValue("desk").reply = { """{"sct":"done","ok":true,"address":"y.7"}""" }
        ssh.stream("desk", first.full).say(first.list(first.record("h.1", "idle", 1))); runCurrent()
        val control = sup.control()
        assertEquals(listOf("desk/y.7", null), listOf(control.create("desk", "demo", null, "claude"), control.create("server", "demo", null, "claude")).map { it.address })
        assertEquals(listOf("cannot", null), listOf(control.send("desk/h.1", "hello"), control.send("desk/y.7", "hello")).map { it.why })
        ssh.stream("desk", second.full).say(second.list(second.record("y.7", "idle", 1), can = listOf("read"))); runCurrent()
        assertEquals("cannot", control.send("desk/y.7", "hello").why, "by what the system has said since")
    }

    // ── none ─────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `none - the machine stays connected and is told as what it is, and never as one that gives no answer`() = runTest {
        for (answerMs in listOf(0L, 700L)) {
            val r = Rig(this, there(), answerMs = answerMs)
            r.pass(answerMs)
            assertEquals(listOf(CONNECTING, UP, NO_SYSTEM), r.links)
            assertEquals(Triple(emptyList(), emptyMap(), null), Triple(r.heard, r.systems, r.sup.startsIn("desk")))
            assertEquals(listOf(LinkNote(NO_SYSTEM, listOf("desk"))), r.sup.state.value.notes)
            r.pass(8 * hour)
            assertEquals(listOf(CONNECTING, UP, NO_SYSTEM) to 1, r.links.toList() to r.ssh.connects["desk"], "nothing is dialled")
            assertTrue(r.desk.streams.size <= 1, "hc's stream was tried once, before the machine had said that it is not there")
            assertTrue(r.asked(hour) in 58..60, "while somebody looks it is asked every minute")
            r.tap()
            assertEquals(4, r.asked(34_000), "and soon again after a tap: somebody may be installing one just now")
            r.mode(Mode.BACKGROUND); r.pass(hour)
            assertTrue(r.asked(hour) in 58..60, "and in a pocket too: it can be hc that comes back")
            assertEquals(false, r.desk.closed)
            assertEquals(true, r.sup.state.value.backgroundBlind(WatchConfig(FakeSsh.hosts.take(1))), "nothing can ring")
            r.end()
        }
    }

    @Test
    fun `one that comes later is found - while somebody looks, with a tap, and when the app is opened`() = runTest {
        for (found in listOf<Rig.() -> Unit>({ pass(60_001) }, { tap() }, { mode(Mode.BACKGROUND); mode(Mode.FOREGROUND) })) {
            val r = Rig(this, there())
            r.pass(10_000)
            r.ssh.has["desk"] = there(herdr); r.found()
            assertEquals(Triple(UP, listOf(herdr), herdr), Triple(r.link, r.heard, r.sup.startsIn("desk")))
            r.says(herdr, herdr.list(herdr.record("h.1", "blocked", 5)))
            assertEquals(emptyList(), r.alerts, "its first list is no news")
            r.end()
        }
        // Beside another one it is no hurry.
        val r = Rig(this, there(HcSystem))
        r.says(HcSystem, list)
        r.ssh.has["desk"] = there(HcSystem, herdr); r.pass(hour)
        assertEquals(listOf(HcSystem), r.heard)
        r.mode(Mode.BACKGROUND); r.mode(Mode.FOREGROUND)
        assertEquals(listOf(HcSystem, herdr) to 1, r.heard to r.ssh.connects["desk"])
    }

    @Test
    fun `hc is missing just as the machine is asked in a pocket, as while it is brought up to date - it is not missed all night`() = runTest {
        val r = Rig(this, there(HcSystem), Mode.BACKGROUND)
        r.says(HcSystem, list)
        r.ssh.has["desk"] = there(); r.desk.breaks(); r.pass(2_001)
        assertEquals(NO_SYSTEM, r.link)
        r.ssh.has["desk"] = there(HcSystem); r.pass(2_000)
        assertEquals(UP to listOf<SessionSystem>(HcSystem), r.link to r.heard, "within seconds, as when its stream ends")
        r.says(HcSystem, Hc.snapshot(1, Hc.terminal("t4", "blocked")))
        assertEquals(listOf("desk/t4"), r.alerts.map { it.address })
        // Also when that has taken half the night: a minute later it speaks again.
        r.ssh.has["desk"] = there(); r.desk.breaks(); r.pass(4 * hour)
        r.ssh.has["desk"] = there(HcSystem); r.pass(60_000)
        assertEquals(UP to listOf<SessionSystem>(HcSystem), r.link to r.heard)
    }

    @Test
    fun `one that is gone is not begun again, and is not told as silent`() = runTest {
        val r = Rig(this, there(HcSystem, herdr))
        r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        r.ssh.has["desk"] = there(HcSystem); r.stream(herdr).ends(); r.pass(5 * 60_000)
        assertEquals(mapOf("hc" to THERE, "herdr" to SILENT), r.systems)
        val begun = r.begun(herdr)
        r.tap(); r.pass(hour)
        assertEquals(Triple(mapOf("hc" to THERE), begun + 1, emptyList()), Triple(r.systems, r.begun(herdr), r.sup.state.value.notes), "the tap has tried it once more")
        r.ssh.has["desk"] = there(); r.stream(HcSystem).ends(); r.tap()
        assertEquals(NO_SYSTEM to emptyMap(), r.link to r.systems, "and the last one as well")
    }

    @Test
    fun `one that is gone has no say any more, though its last word may be on the way just then`() = runTest {
        val r = Rig(this, there(herdr), answerMs = 1_000)
        r.pass(1_000); r.says(herdr, herdr.list(running = false))
        assertEquals(UP to listOf<SessionSystem>(herdr), r.link to r.heard)
        r.ssh.has["desk"] = there(); r.tap(); r.pass(999)
        // The answer is there in the very moment in which the stream ends. On the phone these are two threads.
        r.asClockIsRead = { r.asClockIsRead = {}; r.pass(1) }
        r.stream(herdr).ends(); runCurrent()
        assertEquals(listOf(CONNECTING, UP, NO_SYSTEM) to emptyMap(), r.links.toList() to r.systems)
    }

    @Test
    fun `one that is missing has no say any more either, though its first word is just being read`() = runTest {
        var asItIsRead: () -> Unit = {}
        val other = object : SessionSystem by herdr { override fun parse(line: String) = herdr.parse(line).also { asItIsRead() } }
        val known = SessionSystems(listOf(HcSystem, other))
        val ssh = FakeSsh(known).apply { has["desk"] = there(HcSystem, other); answersMs = 1_000 }
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts.take(1)), backgroundScope, clock = { testScheduler.currentTime }, systems = known)
        fun pass(ms: Long) { advanceTimeBy(ms); runCurrent() }
        sup.start(Mode.FOREGROUND); pass(1_000)
        ssh.stream("desk", HcSystem.full).say(list); ssh.stream("desk", other.full).say(herdr.list()); runCurrent()
        ssh.stream("desk", other.full).ends(); pass(2_001) // it is being tried by now
        ssh.has["desk"] = there(HcSystem); sup.retry(listOf("desk")); pass(999)
        // On the phone these are two threads.
        asItIsRead = { asItIsRead = {}; pass(1) }
        ssh.stream("desk", other.full).say(herdr.list(herdr.record("h.1", "working", 1))); runCurrent()
        assertEquals(mapOf("hc" to THERE, "herdr" to SILENT) to setOf("desk/t4"), sup.state.value.run { systems["desk"] to sessions.keys }, "nobody listens to it any more")
    }

    @Test
    fun `one that tells of its sessions is there, whatever the machine says of it`() = runTest {
        // hc is brought up to date in the moment of the question: its program is missing, and its server goes on.
        val r = Rig(this, there(HcSystem))
        r.says(HcSystem, list)
        r.ssh.has["desk"] = there(); r.tap()
        assertEquals(Triple(UP, mapOf("hc" to THERE), setOf("desk/t4")), Triple(r.link, r.systems, r.sup.state.value.sessions.keys))
        assertEquals(1 to HcSystem, r.begun(HcSystem) to r.sup.startsIn("desk"))
    }

    // ── one that had been there ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `hc is missing beside another one just as the machine is asked, as while it is brought up to date - that is said, and it speaks again within a minute of its return`() = runTest {
        for ((mode, times) in listOf(Mode.FOREGROUND to listOf(1_000L, 40_000L, 4 * 60_000L), Mode.BACKGROUND to listOf(1_000L, 40_000L, 4 * hour))) for (awayMs in times) {
            val r = Rig(this, there(HcSystem, herdr), mode)
            r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
            r.ssh.has["desk"] = there(herdr)
            if (mode == Mode.FOREGROUND) { r.stream(HcSystem).ends(); r.tap() } else { r.desk.breaks(); r.pass(2_001) }
            r.pass(awayMs)
            if (mode == Mode.BACKGROUND) r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
            assertEquals(Triple(UP, mapOf("hc" to SILENT, "herdr" to THERE), listOf(herdr)), Triple(r.link, r.systems, r.heard), "$mode, $awayMs")
            assertEquals(listOf(LinkNote(DOWN, listOf("desk"), "hc")), r.sup.state.value.notes, "its sessions have left the list, and that is no empty one")
            assertEquals("hc on desk doesn't answer — no alerts from its sessions for now".takeIf { mode == Mode.BACKGROUND }, r.warning)
            assertEquals(HcSystem, r.sup.startsIn("desk"), "or sessions would begin in two places")
            r.ssh.has["desk"] = there(HcSystem, herdr); r.pass(minOf(60_000, 2 * awayMs + 2_000))
            assertEquals(listOf(HcSystem, herdr) to 1, r.heard to r.desk.streams.count { it.heard && it.command == r.command(HcSystem) }, "$mode, $awayMs")
            r.says(HcSystem, Hc.snapshot(1, Hc.terminal("t4", "blocked")))
            assertEquals(listOf("desk/t4"), r.alerts.map { it.address }, "$mode, $awayMs")
            assertEquals(Triple(emptyList(), null, 0), Triple(r.sup.state.value.notes, r.warning, r.asked(hour)))
            r.end()
        }
    }

    @Test
    fun `one that somebody has taken off the machine is waited for until the app has been open for five minutes, in all - then it is gone`() = runTest {
        val r = Rig(this, there(HcSystem, herdr))
        r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        r.ssh.has["desk"] = there(herdr); r.stream(HcSystem).ends(); r.tap()
        val begun = r.begun(HcSystem)
        // In a pocket nobody sees that it is given up. It can be hc that comes back, so that is asked every minute.
        r.mode(Mode.BACKGROUND); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1))); r.pass(8 * hour)
        assertTrue(r.asked(hour) in 58..60)
        // Whoever taps in a hurry gives it no time, and a short look is only that.
        repeat(20) { r.mode(Mode.FOREGROUND); repeat(3) { r.tap(); r.pass(500) }; r.mode(Mode.BACKGROUND) }
        r.mode(Mode.FOREGROUND); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        assertEquals(mapOf("hc" to SILENT, "herdr" to THERE), r.systems)
        // Two minutes, and a while later the other three.
        r.pass(122_000); r.mode(Mode.BACKGROUND); r.pass(hour); r.mode(Mode.FOREGROUND); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        assertEquals(SILENT, r.systems["hc"])
        r.pass(3 * 60_000 + 10_000)
        assertEquals(mapOf("herdr" to THERE) to emptyList(), r.systems to r.sup.state.value.notes)
        assertEquals(herdr to begun, r.sup.startsIn("desk") to r.begun(HcSystem))
        r.ssh.has["desk"] = there(HcSystem, herdr); r.mode(Mode.BACKGROUND); r.mode(Mode.FOREGROUND)
        assertEquals(listOf(HcSystem, herdr), r.heard, "whoever puts it there again finds it when the app is opened")

        // Another one is missed just so, but in a pocket not every minute.
        val other = Rig(this, there(HcSystem, herdr), Mode.BACKGROUND)
        other.says(HcSystem, list); other.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        other.ssh.has["desk"] = there(HcSystem); other.desk.breaks(); other.pass(2_001); other.says(HcSystem, list); other.pass(hour)
        assertEquals(mapOf("hc" to THERE, "herdr" to SILENT), other.systems)
        assertTrue(other.asked(hour) in 11..12)
    }

    @Test
    fun `one that is taken for gone is asked for ever more seldom, and comes back by itself all the same`() = runTest {
        for (mode in Mode.entries) {
            val r = Rig(this, there(HcSystem, herdr))
            r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
            r.ssh.has["desk"] = there(herdr); r.stream(HcSystem).ends(); r.tap(); r.pass(7 * 60_000)
            assertEquals(mapOf("herdr" to THERE), r.systems)
            r.mode(mode)
            assertTrue(r.asked(hour) in 3..5); assertTrue(r.asked(8 * hour) in 2..4, "all through a night")
            r.ssh.has["desk"] = there(HcSystem, herdr); r.pass(10 * hour)
            assertEquals(listOf(HcSystem, herdr), r.heard, "$mode")
            r.says(HcSystem, Hc.snapshot(1, Hc.terminal("t4", "blocked")))
            assertEquals(listOf("desk/t4") to 0, r.alerts.map { it.address } to r.asked(24 * hour), "it is there, and nothing is asked any more")
            r.end()
        }
    }

    /**
     * A day of hc's: its program is missing for some minutes at a time, its stream ends, the connection breaks, the app comes and goes, somebody taps.
     * [others] are on the machine as well, all the time. All else is the same each time. What of hc is heard, listed and has rung, step by step.
     */
    private fun TestScope.dayOfHc(run: Int, others: List<WholeRecords>): List<Any?> {
        val random = Random(run * 41L)
        fun has(hc: Boolean) = there(*(listOf<SessionSystem>(HcSystem).filter { hc } + others).toTypedArray())
        val r = Rig(this, has(true), if (random.nextBoolean()) Mode.FOREGROUND else Mode.BACKGROUND)
        var gone = 0
        return List(80) { step ->
            val what = random.nextInt(12)
            val state = listOf("working", "blocked", "done", "idle")[random.nextInt(4)]
            val passes = random.nextInt(50_000).toLong()
            if (gone > 0 && (what < 6 || --gone == 0)) { gone = 0; r.ssh.has["desk"] = has(true) } // within four minutes, or somebody may have given it up
            when {
                what == 0 -> { gone = 5; r.ssh.has["desk"] = has(false); if (HcSystem in r.heard) r.stream(HcSystem).ends() }
                what == 1 -> r.desk.breaks()
                what == 2 -> r.tap()
                what == 3 -> r.mode(if (random.nextBoolean()) Mode.FOREGROUND else Mode.BACKGROUND)
                HcSystem in r.heard -> r.says(HcSystem, if (what == 4) Hc.status(1_000L + step, "t4", state) else Hc.snapshot(step.toLong(), Hc.terminal("t4", state, turn = step)))
            }
            others.filter { it in r.heard }.forEach { r.says(it, it.list(it.record("${it.letter}.1", state, step.toLong()))) }
            r.pass(passes)
            // It has just gone, and with others there that is told. Alone the machine is told as one that has nothing.
            if (gone > 0 && others.isNotEmpty() && r.link == UP) assertTrue(HcSystem in r.heard || "hc" in r.sup.state.value.silent("desk"), "run $run, step $step: ${r.systems}")
            listOf(HcSystem in r.heard, r.sup.state.value.sessions.keys.filter { it == "desk/t4" }, r.alerts.filter { it.address == "desk/t4" }.map { "${it.state} ${it.turn}" })
        }.also { r.end() }
    }

    @Test
    fun `beside others hc is heard, listed and rings just as it does alone, however often its program is missing for a while`() {
        var rings = 0
        for (run in 1..200) {
            val days = mutableListOf<List<Any?>>()
            for (others in listOf(emptyList(), listOf(herdr), listOf(herdr, own))) runTest { days += dayOfHc(run, others) } // each on a clock of its own
            for (beside in days.drop(1)) assertEquals(days.first(), beside, "run $run")
            rings += (days.first().last() as List<*>).last().let { it as List<*> }.size
        }
        assertTrue(rings > 2_000, "$rings")
    }

    @Test
    fun `one that did not run has no sessions that could be missed - it is gone as soon as the machine says so`() = runTest {
        val r = Rig(this, there(HcSystem, herdr))
        r.says(HcSystem, list); r.says(herdr, herdr.list(running = false))
        r.ssh.has["desk"] = there(HcSystem); r.tap()
        assertEquals(Triple(mapOf("hc" to THERE), listOf<SessionSystem>(HcSystem), 0), Triple(r.systems, r.heard, r.asked(hour)))
    }

    @Test
    fun `all are missing for a moment, as before the disk with them is there - each is waited for by itself`() = runTest {
        val r = Rig(this, there(HcSystem, herdr), Mode.BACKGROUND)
        r.says(HcSystem, list); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        r.ssh.has["desk"] = there(); r.desk.breaks(); r.pass(10_000)
        assertEquals(NO_SYSTEM to emptyMap(), r.link to r.systems)
        assertEquals(null to NoStart(NoStart.Why.NO_SYSTEM), r.sup.startsIn("desk") to r.sup.state.value.noStart("desk"))
        r.ssh.has["desk"] = there(herdr); r.pass(60_000); r.says(herdr, herdr.list(herdr.record("h.1", "working", 1)))
        assertEquals(UP to mapOf("hc" to SILENT, "herdr" to THERE), r.link to r.systems)
        r.ssh.has["desk"] = there(HcSystem, herdr); r.pass(60_000)
        assertEquals(listOf(HcSystem, herdr), r.heard)
    }

    // ── no answer ────────────────────────────────────────────────────────────────────────────────────────────

    /** Silence, a login that says something else, no python3 there (it ends without a word), and what is no such answer. */
    private val none = listOf(null, "Welcome to desk", "", """{"systems":"hc"}""", """{"systems":[{"version":"1"}]}""")

    @Test
    fun `no answer leaves everything as it was`() = runTest {
        for (said in none) {
            val r = Rig(this, said)
            r.says(HcSystem, list)
            assertEquals(Triple(listOf(HcSystem), mapOf("hc" to THERE), 1), Triple(r.heard, r.systems, r.desk.questions), "$said")
            r.pass(hour)
            assertEquals(listOf(CONNECTING, UP), r.links, "$said")
            assertEquals(HcSystem, r.sup.startsIn("desk"), "$said")
            r.end()

            // What it has said on an earlier connection holds.
            for (has in listOf(listOf(herdr), emptyList())) {
                val known = Rig(this, there(*has.toTypedArray()))
                known.pass(1_000); known.ssh.has["desk"] = said
                known.desk.breaks(); known.pass(12_001)
                assertEquals(Triple(2, has, 0), Triple(known.ssh.connects["desk"], known.heard, known.begun(HcSystem)), "$said")
                assertEquals(if (has.isEmpty()) NO_SYSTEM else UP, known.link, "$said")
                known.end()
            }
        }
    }

    @Test
    fun `a machine that has never said which it has is asked on though hc speaks - another one there would never be heard of`() = runTest {
        // As in the night, when Android starts the app anew and the line is slow: nothing is known from before.
        for ((mode, every) in listOf(Mode.FOREGROUND to 60_000L, Mode.BACKGROUND to 5 * 60_000L)) for (said in none) {
            val r = Rig(this, said, mode)
            r.says(HcSystem, list); r.pass(hour)
            val expected = (hour / (every + if (said == null) 10_000 else 0)).toInt()
            r.asked(hour).let { assertTrue(it in expected - 1..expected + 1, "$mode, $said: $it, not $expected") }
            r.ssh.has["desk"] = there(HcSystem, herdr); r.pass(every + 10_001)
            assertEquals(listOf(HcSystem, herdr) to 1, r.heard to r.begun(HcSystem), "$mode, $said")
            assertEquals(0, r.asked(hour), "now it is known")
            r.end()
        }
        // A phone that knows hc and nothing else has nothing to ask for where hc speaks.
        val hcOnly = SessionSystems(listOf(HcSystem))
        val ssh = FakeSsh(hcOnly).apply { has["desk"] = null }
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts.take(1)), backgroundScope,
            clock = { testScheduler.currentTime }, systems = hcOnly)
        sup.start(Mode.FOREGROUND); runCurrent()
        ssh.stream("desk").say(list); advanceTimeBy(8 * hour); runCurrent()
        assertEquals(1, ssh.live.getValue("desk").questions)
    }

    @Test
    fun `an answer counts whatever else is said, though its command does not come to an end, and though the connection breaks behind it`() = runTest {
        val login = Rig(this, "Welcome to desk\n${there(herdr)}\nlogout")
        assertEquals(listOf(herdr), login.heard)
        for (breaks in listOf(false, true)) {
            val r = Rig(this, null)
            r.pass(10_001); r.ssh.has["desk"] = there(herdr); r.ssh.lingers = true
            r.tap()
            if (breaks) r.desk.breaks()
            r.pass(10_001)
            assertEquals(Triple(UP, listOf(herdr), herdr), Triple(r.link, r.heard, r.sup.startsIn("desk")))
            r.end()
        }
    }

    @Test
    fun `as long as the machine has never said which it has and hc is silent it is asked again, in a pocket too but seldom`() = runTest {
        for ((mode, every) in listOf(Mode.FOREGROUND to 60_000L, Mode.BACKGROUND to 5 * 60_000L)) for (said in none) {
            val r = Rig(this, said, mode)
            r.stream(HcSystem).ends(); r.pass(hour)
            assertEquals(listOf(CONNECTING, UP, DOWN), r.links.take(3), "that hc is silent is said when the time for the answer is up")
            val expected = (hour / (every + if (said == null) 10_000 else 0)).toInt()
            r.asked(hour).let { assertTrue(it in expected - 1..expected + 1, "$mode, $said: $it, not $expected") }
            r.ssh.has["desk"] = there(herdr); r.pass(every + 10_001)
            assertEquals(listOf(herdr) to UP, r.heard to r.link)
            val questions = r.desk.questions
            r.pass(hour)
            assertEquals(questions, r.desk.questions, "now it is known")
            r.end()
        }
    }

    @Test
    fun `that hc says nothing at first is no silence until the machine has said that hc is there`() = runTest {
        val r = Rig(this, there(HcSystem), answerMs = 4_000)
        r.stream(HcSystem).ends(); r.pass(3_999)
        assertEquals(listOf(CONNECTING, UP), r.links)
        r.pass(1)
        assertEquals(DOWN to mapOf("hc" to SILENT), r.link to r.systems)
        // But when it has told something its end is told at once.
        r.pass(6_001); r.says(HcSystem, list); r.tap()
        r.stream(HcSystem).ends(); runCurrent()
        assertEquals(DOWN, r.link)
    }

    // ── the connection ───────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a connection on which no stream runs is missed as well when it falls`() = runTest {
        for (mode in Mode.entries) {
            val r = Rig(this, there(), mode)
            r.pass(hour)
            r.desk.breaks(); runCurrent()
            assertEquals(DOWN, r.link)
            r.pass(2_001)
            assertEquals(Triple(2, NO_SYSTEM, 0), Triple(r.ssh.connects["desk"], r.link, r.desk.streams.size), "and what is known of the machine is still known")
            r.desk.probeOk = false; r.sup.networkChanged(PhoneNetwork(joined = 1, local = true)); r.pass(2_001)
            assertEquals(3 to NO_SYSTEM, r.ssh.connects["desk"] to r.link, "nor does it outlive a change of network")
            r.end()
        }
    }

    @Test
    fun `whatever happens, within a minute of a look each system that is there has one stream, and a machine without one is told as that`() {
        var none = 0
        var hadBeen = 0
        for (run in 1..200) runTest {
            val random = Random(run * 13L)
            fun some() = known.all.filter { random.nextInt(2) == 0 }
            fun say(systems: List<SessionSystem>) = systems.partition { random.nextInt(6) > 0 }.let { (well, silent) -> there(*well.toTypedArray(), silent = silent) }
            var has = some()
            val r = Rig(this, say(has), if (random.nextBoolean()) Mode.FOREGROUND else Mode.BACKGROUND)
            repeat(25) { step ->
                when (random.nextInt(8)) {
                    0, 1 -> { has = some(); r.ssh.has["desk"] = say(has); known.all.filter { it !in has }.forEach { gone -> r.desk.streams.filter { it.command in listOf(gone.full, gone.background(true)) }.forEach { it.ends() } } }
                    2 -> r.ssh.has["desk"] = this@MachineSystemsTest.none[random.nextInt(4)]
                    3 -> r.desk.breaks()
                    4 -> r.mode(if (random.nextBoolean()) Mode.FOREGROUND else Mode.BACKGROUND)
                    5 -> r.heard.let { if (it.isNotEmpty()) r.stream(it[random.nextInt(it.size)]).ends() }
                    6 -> r.tap()
                    else -> r.heard.let { if (it.isNotEmpty()) it[random.nextInt(it.size)].let { each -> r.says(each, (each as? WholeRecords)?.list() ?: list) } }
                }
                r.pass(random.nextInt(30_000).toLong())
                assertEquals(r.heard.size, r.desk.streams.count { it.heard }, "run $run, step $step: one stream for each")
                // While the machine takes its time to say which it has, one that has ended without a word is not told as silent yet.
                val speaks = r.heard.any { r.systems[it.name] != SILENT } // or may be about to: one that is only tried again does not count
                if (r.ssh.has["desk"] != null || r.link != UP) assertEquals(speaks, r.link == UP, "run $run, step $step: ${r.link} with ${r.heard.map { it.name }}, ${r.systems}")
            }
            r.ssh.has["desk"] = say(has); r.mode(Mode.FOREGROUND); r.tap(); r.pass(130_000)
            assertEquals(has, r.heard, "run $run")
            has.forEach { each -> r.says(each, (each as? WholeRecords)?.list() ?: list) }
            assertEquals(if (has.isEmpty()) NO_SYSTEM else UP, r.link, "run $run")
            // One that had been there is asked for a while longer, and new sessions go nowhere else as long as it may come back.
            val missed = r.systems.keys - has.map { it.name }.toSet()
            assertTrue(missed.all { r.systems[it] == SILENT }, "run $run: ${r.systems}")
            r.pass(6 * 60_000)
            assertEquals(has.map { it.name }.toSet(), r.systems.keys, "run $run")
            assertEquals(has.firstOrNull(), r.sup.startsIn("desk"), "run $run")
            if (missed.isNotEmpty()) hadBeen++
            if (has.isEmpty()) none++
            r.end()
        }
        assertTrue(none > 10 && hadBeen > 10, "$none $hadBeen")
    }
}
