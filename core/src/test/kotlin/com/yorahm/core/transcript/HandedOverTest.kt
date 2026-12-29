package com.yorahm.core.transcript

import com.yorahm.core.hc.ActionCommands
import com.yorahm.core.hc.ActionResult
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The list of agents of Claude Code (← in the empty input box) hands the session over to another process: the one in front only shows it from
 * then on, or another one that was opened there, and its own file stands still for good (claude_home.py, D259). The files are as 2.1.337 to
 * 2.1.357 write them (seen 2026-12-24), with made-up numbers.
 */
class HandedOverTest {
    private val processes = mutableListOf<Process>()

    /** A process that lives as long as the test. [window]: from how much on its variables let it shorten a talk (D191). */
    private fun process(window: String? = null): Long =
        ProcessBuilder("sleep", "60").also { it.environment().apply { remove(WINDOW); window?.let { put(WINDOW, it) } } }.start().also(processes::add).pid()

    @AfterTest
    fun end() = processes.forEach { it.destroy() }

    private companion object {
        const val WINDOW = "CLAUDE_CODE_AUTO_COMPACT_WINDOW"
        const val BEFORE = "11111111-2222-3333-4444-555555555555"
        const val AFTER = "22222222-3333-4444-5555-666666666666"
        const val CLEARED = "33333333-4444-5555-6666-777777777777"
        const val OTHER = "44444444-5555-6666-7777-888888888888"
        const val HANDED = """"parkedJobId":"22222222","status":"idle""""
        const val WATCHED = """"kind":"bg","jobId":"22222222","status":"busy""""
        const val IDLE = """{"app":"claude-code","state":"idle"}"""
    }

    /** What a process says of itself, there all at once: somebody may be reading just then. */
    private fun FakeHome.says(pid: Long, session: String, more: String = """"status":"idle"""", start: String = FakeHome.startTime(pid)) {
        val new = file(".claude/new.json", """{"pid":$pid,"sessionId":"$session","cwd":"/home/user/demo","procStart":"$start",$more}""")
        Files.move(new.toPath(), File(dir, ".claude/sessions").apply { mkdirs() }.toPath().resolve("$pid.json"), StandardCopyOption.ATOMIC_MOVE)
    }

    /** What stays of a job that has ended: the session that it began with, and the one that it was in last. */
    private fun FakeHome.kept(job: String, session: String, last: String?) =
        file(".claude/jobs/$job/state.json", """{"state":"stopped","sessionId":"$session"${last?.let { ""","resumeSessionId":"$it"""" }.orEmpty()}}""")

    /** What hc says of the terminal. */
    private fun FakeHome.stands(pid: Long, screen: String = "", status: String? = IDLE) = recordingHc(
        mapOf("get" to """{"address":"t5","state":"live","turn":4,"foreground":{"name":"claude","pid":$pid},"status":$status}""", "read" to """{"text":${JsonPrimitive(screen)}}"""),
    )

    private fun FakeHome.wrote(session: String, words: String) =
        transcript(session, """{"type":"assistant","message":{"content":[{"type":"text","text":"$words"}]}}""" + "\n")

    @Test
    fun `the talk of a session that was handed over goes on, and one that was opened from the list is shown`() {
        if (!FakeHome.available) return
        val front = process("111k"); val another = process("444k"); val job = process("222k"); val third = process()
        val windows = mapOf("11111111" to 222_000L, "22222222" to 222_000L, "44444444" to 444_000L) // of the process that has it now
        val gone = ProcessBuilder("true").start().also { it.waitFor() }.pid()
        val list: String? = null // hc's record has no state while the list of agents is there

        /** What the phone gets once [files] are there, after a session that has begun as [BEFORE] and been handed over. */
        fun shows(what: String, expected: String, status: String? = IDLE, written: List<String> = listOf(BEFORE, AFTER, OTHER), window: Long? = windows[expected.take(8)], files: FakeHome.() -> Unit) {
            val home = FakeHome()
            home.stands(front, status = status)
            home.says(front, BEFORE, HANDED)
            for (session in written) home.wrote(session, "words of ${session.take(8)}")
            home.files()
            val said = when (val line = TranscriptParser.parse(home.run(TranscriptCommands.resolve("t5")).single())) {
                is HelperLine.Resolved -> "${line.sessionId.take(8)}${if (line.exists) "" else " without a word yet"}".also {
                    assertEquals(listOf(front.toInt(), window ?: line.window.all, "/home/user/demo"), listOf(line.pid, line.window.all, line.cwd), what)
                }
                is HelperLine.NotFound -> "none: ${line.why}"
                else -> "nobody knows"
            }
            assertEquals(expected, said, what)
            val last = (TranscriptParser.parse(home.run(TranscriptCommands.last("t5")).single()) as? HelperLine.Last)?.text
            assertEquals("words of ${expected.take(8)}".takeIf { expected.length == 8 }, last, "$what - the line in the alert")
        }

        shows("not a word since: all of the talk is on the record before", "11111111", written = listOf(BEFORE)) { says(job, AFTER, WATCHED) }
        shows("it was never handed over, and the jobs are others'", "33333333") {
            says(front, CLEARED)
            wrote(CLEARED, "words of 33333333")
            says(job, AFTER, WATCHED)
        }
        shows("the process that is to have it is not there yet", "11111111", list, listOf(BEFORE), window = 111_000) {}
        shows("the next message begins a record of its own, with all of the talk in it", "22222222") { says(job, AFTER, WATCHED) }
        shows("/clear there: a new session under the old job", "33333333 without a word yet") { says(job, CLEARED, WATCHED) }
        shows("/clear before any word there: the talk before does not come back", "33333333 without a word yet", written = listOf(BEFORE)) { says(job, CLEARED, WATCHED) }
        shows("the list is open: Esc leads back", "22222222", list) { says(job, AFTER, """$WATCHED,"unwatched":true""") }
        shows("and it stays so with one that a terminal beside shows", "22222222", list) {
            says(job, AFTER, """$WATCHED,"unwatched":true""")
            says(another, OTHER, """"kind":"bg","jobId":"44444444","status":"idle"""")
        }
        shows("another one was opened from the list", "44444444") {
            says(job, AFTER, """$WATCHED,"unwatched":true""")
            says(another, OTHER, """"kind":"bg","jobId":"44444444","status":"idle"""")
            says(third, CLEARED, """"kind":"bg","jobId":"33333333","status":"idle","unwatched":true""")
        }
        shows("a spare one that is kept at hand is no session", "22222222") {
            says(job, AFTER, """$WATCHED,"unwatched":true""")
            says(another, OTHER, """"kind":"bg","jobId":"44444444","spare":true""")
        }
        shows("one that has gone leaves its file", "22222222") {
            says(job, AFTER, """$WATCHED,"unwatched":true""")
            says(gone, OTHER, """"kind":"bg","jobId":"44444444","status":"idle"""", start = "1")
        }
        shows("terminals show two: which one is here nobody can tell", "nobody knows") {
            says(job, AFTER, """$WATCHED,"unwatched":true""")
            says(another, OTHER, """"kind":"bg","jobId":"44444444","status":"idle"""")
            says(third, CLEARED, """"kind":"bg","jobId":"33333333","status":"idle"""")
        }
        // It ends by itself after an hour at the list, or by claude stop. Its file is gone then.
        shows("it was ended: what is kept of it says which it was", "22222222", list, window = 111_000) { kept("22222222", AFTER, AFTER) }
        shows("the same with a state", "22222222", window = 111_000) { kept("22222222", AFTER, AFTER) }
        shows("it was ended after /clear", "33333333 without a word yet", list, window = 111_000) { kept("22222222", AFTER, CLEARED) }
        shows("it was ended without a word since: all of the talk is on the record before", "11111111", list, listOf(BEFORE), window = 111_000) { kept("22222222", AFTER, AFTER) }
        shows("it was ended after /clear, without a word before that", "33333333 without a word yet", list, listOf(BEFORE), window = 111_000) { kept("22222222", AFTER, CLEARED) }
        shows("what is kept says no more than how it began", "22222222", list, window = 111_000) { kept("22222222", AFTER, null) }
        shows("it was ended, and another one is on the terminal", "44444444") {
            kept("22222222", AFTER, AFTER)
            says(another, OTHER, """"kind":"bg","jobId":"44444444","status":"idle"""")
        }
        shows("it was ended, and nothing is kept of it", "nobody knows", list) {}
        shows("it was ended, and what is kept is no help", "nobody knows") { file(".claude/jobs/22222222/state.json", "[]") }
        shows("a file that says no more than another one's start", "none: no-claude") { says(front, BEFORE, HANDED, start = "1") }
    }

    @Test
    fun `follow - it says so when another session stands there, or could, and not at each key that opens the list or leaves it`() {
        if (!FakeHome.available) return
        val front = process(); val job = process(); val another = process()

        /** A followed session of a home of its own, and what happens there once the first line has come. */
        class Followed(val what: String, session: String, before: FakeHome.() -> Unit, front: Long, val happens: FakeHome.() -> Unit) {
            val home = FakeHome().apply { wrote(session, "one"); before() }
            val process: Process = home.start(TranscriptCommands.follow(front.toInt(), session, 0))
            val said = Said(process)
        }
        val parked: FakeHome.() -> Unit = { says(front, BEFORE, HANDED); says(job, AFTER, WATCHED) }
        val listed: FakeHome.() -> Unit = { says(front, BEFORE, HANDED); says(job, AFTER, """$WATCHED,"unwatched":true""") }
        val beside: FakeHome.() -> Unit = { says(another, OTHER, """"kind":"bg","jobId":"44444444"""") }
        val ends = process()
        val switches = listOf(
            Followed("it was another one before the first look", BEFORE, { says(front, CLEARED) }, front) {},
            Followed("the first message since it was handed over begins a record of its own", BEFORE, parked, front) { wrote(AFTER, "two") },
            Followed("/clear", AFTER, parked, front) { says(job, CLEARED, WATCHED) },
            Followed("another one is opened, or a terminal beside shows it", AFTER, parked, front) { listed(); beside() },
            Followed("it is ended, and nothing is kept of it", AFTER, parked, front) { file(".claude/sessions/$job.json", "") },
        )
        val gone = Followed("Claude Code has ended", AFTER, { says(ends, BEFORE, HANDED); says(job, AFTER, WATCHED) }, ends) { processes.last { it.pid() == ends }.destroy() }
        val same = listOf(
            Followed("it is handed over: not a word since", BEFORE, { says(front, BEFORE) }, front, listed),
            Followed("and Esc leads back to it", BEFORE, listed, front, parked),
            Followed("the list is opened again", AFTER, parked, front, listed),
            Followed("the terminal beside shows none any more", AFTER, { listed(); beside() }, front) { file(".claude/sessions/$another.json", "") },
            Followed("it is ended", AFTER, listed, front) { kept("22222222", AFTER, AFTER); file(".claude/sessions/$job.json", "") },
            Followed("it works, and is done", AFTER, parked, front) { says(job, AFTER, WATCHED.replace("busy", "idle")) },
        )
        try {
            for (each in switches + gone + same) assertTrue("one" in each.said.next(), each.what)
            Thread.sleep(300) // it has looked at the files by then
            for (each in switches + gone + same) each.home.(each.happens)()
            for (each in switches + gone) {
                assertEquals(HelperLine.Moved(if (each === gone) "gone" else "switch"), TranscriptParser.parse(each.said.next()), each.what)
                assertTrue(each.process.waitFor(10, TimeUnit.SECONDS), each.what)
            }
            Thread.sleep(1_100) // it looks once a second
            for (each in same) assertTrue(each.process.isAlive && !each.said.more, each.what)
        } finally {
            for (each in switches + gone + same) each.process.outputStream.close()
        }
        for (each in same) assertTrue(each.process.waitFor(10, TimeUnit.SECONDS), each.what)
    }

    @Test
    fun `a key goes by the session that stands there, not by the file that has stood still`() {
        if (!FakeHome.available) return
        val front = process(); val job = process()
        // A menu without its hints: the terminal is too short for them (/config), and only Claude Code's own file says that it waits.
        val screen = "  Config\n\n  Auto-compact        true\n  Show tips           true"
        fun pressed(said: String, now: String, status: String? = IDLE): List<String> {
            val home = FakeHome().apply { stands(front, screen, status); says(front, BEFORE, HANDED.replace("idle", said)); says(job, AFTER, now) }
            val result = ActionResult.parse(home.run(ActionCommands.menuKey("t5", null, "down")).single())
            return listOf(if (result.ok) "ok" else result.why!!) + home.hcCalls.filter { it.startsWith("[\"keys\"") }
        }
        val waits = WATCHED.replace("busy", "waiting")
        assertEquals(listOf("ok", """["keys","t5","down","--json"]"""), pressed("idle", waits), "it waits for keys, and the one in front knows nothing of it")
        assertEquals(listOf("changed"), pressed("waiting", WATCHED), "it works, and what the one in front has said is old")
        assertEquals(listOf("ok", """["keys","t5","down","--json"]"""), pressed("idle", """$WATCHED,"unwatched":true""", status = null), "the list of agents has the keys")
        assertEquals(listOf("changed"), pressed("idle", WATCHED, status = null), "it is on the terminal, and has not yet said what it does")
        // What is typed into the list would begin another session.
        val home = FakeHome().apply { stands(front, screen, null); says(front, BEFORE, HANDED); says(job, AFTER, """$WATCHED,"unwatched":true""") }
        assertEquals("menu", ActionResult.parse(home.run(ActionCommands.send("t5", "hello")).single()).why)
        assertTrue(home.hcCalls.none { it.startsWith("[\"send\"") })
    }
}
