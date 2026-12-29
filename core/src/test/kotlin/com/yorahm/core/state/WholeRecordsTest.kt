package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.Lines.feed
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.Can
import com.yorahm.core.system.ListedSystem
import com.yorahm.core.system.SessionLines
import kotlin.test.Test
import kotlin.test.assertEquals

/** A stream whose lines are whole records: what the phone has of it after each. */
class WholeRecordsTest {
    private fun list(vararg records: String, can: String = "\"read\"", running: Boolean = true) =
        """{"system":"herdr","version":"0.9.5","can":[$can],"running":$running,"terminals":[${records.joinToString(",")}]}"""

    private fun record(id: String, more: String = "", state: String = "live") = """{"address":"$id","state":"$state"$more}"""
    private fun session(id: String, more: String = "", state: String = "live") = """{"session":${record(id, more, state)}}"""
    private fun says(state: String, msg: String? = null) = ""","status":{"app":"claude-code","state":"$state"${msg?.let { ""","msg":"$it"""" }.orEmpty()}}"""

    private fun StreamState.hears(vararg lines: String) = lines.fold(this) { s, line -> s.apply(SessionLines.parse(line), nowMs = 5) }
    private val desk = StreamState("desk", from = Lines.Whole("herdr", "h"))
    private fun StreamState.only() = sessions.values.single()

    @Test
    fun `a record takes the place of the session, and what it leaves out is not known any more`() {
        val first = desk.hears(list(record("h.a", ""","name":"login","title":"Fix it","cwd":"/s","turn":7,"status_ms":9,"foreground":{"name":"claude","argv":["claude","--agent","pm"]},"parent":"h.b"${says("done")}""")))
        val (name, title, state) = first.only().let { Triple(it.name, it.title, it.state) }
        assertEquals(listOf("login", "Fix it", DisplayState.DONE, "pm", "desk/h.b", 9L, 7L), first.only().let { listOf(name, title, state, it.persona, it.parent, it.changedAtMs, it.turn) })
        val next = first.hears(session("h.a", ""","name":"login""""))
        assertEquals(Session("desk/h.a", name = "login", system = first.system, untold = true, can = setOf(Can.READ)), next.only())
        assertEquals(DisplayState.UNKNOWN, next.only().state)
        assertEquals(listOf("desk/h.a", "desk/h.c"), next.hears(session("h.c")).sessions.keys.toList(), "a new one stands beside it")
        assertEquals(false, next.hears(session("h.a", state = "finished")).only().alive)
    }

    @Test
    fun `the first line can come again, and is all that there is then`() {
        val s = desk.hears(list(record("h.a"), record("h.b")), session("h.c"), """{"removed":"h.a"}""")
        assertEquals(setOf("desk/h.b", "desk/h.c"), s.sessions.keys)
        assertEquals(setOf("desk/h.d"), s.hears(list(record("h.d"))).sessions.keys)
        val stopped = s.hears(list(running = false))
        assertEquals(emptyMap<String, Session>() to false, stopped.sessions to stopped.system?.running)
        assertEquals(0, stopped.skippedLines)
    }

    @Test
    fun `it tells of its own sessions, and of those of other machines only if it passes them on`() {
        val odd = record("h.a;reboot")
        val s = desk.hears(list(record("h.a"), odd, record("server/h.b"), """{"address":"h.c"}"""), session("server/h.b"), """{"session":$odd}""", "garbage")
        assertEquals(setOf("desk/h.a") to 6, s.sessions.keys to s.skippedLines, "three in the list, and three lines")
        val relay = desk.hears(list(record("h.a"), record("server/h.b"), can = "\"read\",\"relay\""), session("server/h.c"))
        assertEquals(setOf("desk/h.a", "server/h.b", "server/h.c") to 0, relay.sessions.keys to relay.skippedLines)
        assertEquals(emptySet<String>() to 1, desk.hears(session("h.a")).let { it.sessions.keys to it.skippedLines }, "before anybody has said who speaks")
    }

    /** A machine can have several systems, each with a stream: what two of them say never comes together under one address. */
    @Test
    fun `a name says which system has it, and nobody has a say about what is another's`() {
        val s = desk.hears(list(record("h.a"), record("t5"), record("y.b"), record("7.c")), session("t5"), session("y.b", says("done")), """{"removed":"t5"}""")
        assertEquals(setOf("desk/h.a") to 5, s.sessions.keys to s.skippedLines)
        val relay = desk.hears(list(record("server/h.a"), record("server/t5"), can = "\"relay\""), session("server/t6"))
        assertEquals(setOf("server/h.a") to 2, relay.sessions.keys to relay.skippedLines)
        val other = list(record("h.a")).replace("herdr", "yorahm")
        assertEquals(desk.copy(skippedLines = 1), desk.hears(other), "nor does it speak for another")

        val hc = StreamState("desk").feed(
            Lines.snapshot(1, Lines.terminal("t5", "done"), Lines.terminal("h.a", "done"), Lines.terminal("server/h.a", "done"), Lines.terminal("server/t6", "done")),
            Lines.status(2, "h.a", "blocked"), Lines.status(3, "server/y.b", "blocked"), Lines.status(4, "t5", "working"),
        )
        assertEquals(setOf("desk/t5", "server/t6") to 2, hc.sessions.keys to hc.skippedLines)
        assertEquals(4L to emptyList(), hc.lastSeq to hc.gaps, "they are counted all the same")
    }

    @Test
    fun `whether it runs it says itself, and hc does as soon as it says anything`() {
        assertEquals(listOf(null, null, null), listOf(desk, desk.hears("garbage"), desk.hears(session("h.a"))).map { it.running }, "nothing is understood yet")
        assertEquals(listOf(true, false, true), listOf(desk.hears(list()), desk.hears(list(running = false)), desk.hears(list(running = false), list())).map { it.running })
        val hc = StreamState("desk")
        assertEquals(listOf(null, null, true, true), listOf(hc, hc.feed("garbage"), hc.feed(Lines.snapshot(1)), hc.feed(Lines.heartbeat(5))).map { it.running })
    }

    @Test
    fun `the state is the word alone`() {
        val table = mapOf(
            says("working") to DisplayState.WORKING, says("blocked") to DisplayState.BLOCKED, says("done") to DisplayState.DONE, says("background") to DisplayState.BACKGROUND,
            says("idle") to DisplayState.IDLE, says("error") to DisplayState.ERROR, says("unknown") to DisplayState.UNKNOWN, says("something-new") to DisplayState.UNKNOWN,
            ""","status":null""" to DisplayState.NO_AGENT, "" to DisplayState.UNKNOWN,
            // In hc's lines this is an answer with work behind it. Here the machine has a word for that, and has not said it.
            says("working", "1 shell still running") to DisplayState.WORKING, says("background", "1 shell still running") to DisplayState.BACKGROUND,
        )
        for ((status, state) in table) assertEquals(state, desk.hears(list(record("h.a", status))).only().state, status)
        // hc has no such word. Should it come to have one, nobody knows yet what it means there.
        assertEquals(DisplayState.UNKNOWN, Session("desk/t5", status = AgentStatus("claude-code", "background")).state)
    }

    @Test
    fun `a time that nobody has told is none, and the list says what is known - the program in front`() {
        val untold = desk.hears(list(record("h.a", ""","foreground":{"name":"tmux"}""")), session("h.a", ""","title":"new","foreground":{"name":"tmux"}"""))
        assertEquals(listOf(null, null, AgentKind.NONE), untold.only().let { listOf(it.changedAtMs, it.status, it.agent) })
        fun word(more: String) = boardRows(desk.hears(list(record("h.a", more))).sessions.values).single().word
        assertEquals("tmux", word(""","foreground":{"name":"tmux"}"""))
        assertEquals("unknown", word(""","foreground":{"name":"claude"}${says("unknown")}"""))
        assertEquals("background", word(says("background")))
        assertEquals("?", word(""))
    }

    @Test
    fun `which program has the keys nobody knows where a record leaves it out - hc's lines do so for the one that it began with`() {
        fun unseen(more: String) = desk.hears(list(record("h.a", more))).only().unseen
        assertEquals(listOf(true, true, false), listOf(unseen(""), unseen(says("idle")), unseen(""","foreground":{"name":"bash"}""")))
        assertEquals(false, StreamState("desk").feed(Lines.snapshot(1, Lines.terminal("t5", "done"))).only().unseen)
    }

    @Test
    fun `a person knows it by the name in its own windows - hc's by the address, and one without a name too`() {
        fun shown(more: String) = desk.hears(list(record("h.a", more))).only().shown
        assertEquals("desk/w2:p1", shown(""","show":"w2:p1""""))
        assertEquals("desk/h.a", shown(""))
        assertEquals("desk/h.a", shown(""","show":"""""))
        assertEquals("desk/t5", Session("desk/t5", name = "login").shown)
    }

    @Test
    fun `what can be done with it is what its system, the phone and its own program all allow - and with hc's everything`() {
        val front = ""","foreground":{"name":"claude"}"""
        val typed = StreamState("desk", from = ListedSystem("herdr", "h", Adapter(listOf("/a.py"), listOf("/a.py"), listOf("/a.py"), presses = listOf("/b.py"))))
        fun can(more: String, vararg words: String, phone: StreamState = typed) = phone.hears(list(record("h.a", more), can = words.joinToString(",") { "\"$it\"" })).only().can
        val all = arrayOf("read", "type", "start", "kill", "remove", "label", "relay")
        assertEquals(Can.HC, can(front, *all))
        assertEquals(setOf(Can.READ, Can.WORDS, Can.KEYS, Can.END), can(front, "read", "type", "kill"))
        assertEquals(emptySet(), can(front), "it can tell of its sessions, and no more")
        // The phone does not know yet how to type there.
        assertEquals(setOf(Can.READ), can(front, "read", "type", "kill", phone = desk))
        // One session can allow less than the others, and never more.
        assertEquals(setOf(Can.READ, Can.END), can("""$front,"can":["read","kill","label"]""", "read", "type", "kill"))
        assertEquals(emptySet(), can("""$front,"can":[]""", *all))
        assertEquals(setOf(Can.READ), can("""$front,"can":"kill"""", "read"), "an odd one counts as left out")
        // Which program has the keys nobody knows: they can be pressed, and no words go there that were written for another one.
        assertEquals(setOf(Can.READ, Can.KEYS, Can.END), can("", "read", "type", "kill"))

        // It comes with each record, and with each word of the system about itself.
        val s = typed.hears(list(record("h.a", front), can = """"read","type""""), session("h.a", """$front,"can":["read"]"""), session("h.b", front))
        assertEquals(mapOf("desk/h.a" to setOf(Can.READ), "desk/h.b" to setOf(Can.READ, Can.WORDS, Can.KEYS)), s.sessions.mapValues { it.value.can })
        val hc = StreamState("desk").feed(Lines.snapshot(1, Lines.terminal("t5", "done")), Lines.status(2, "t6", "done"))
        assertEquals(setOf(Can.HC), hc.sessions.values.map { it.can }.toSet())
    }

    @Test
    fun `one that is named and cannot be read is there all the same, as it was known last`() {
        val s = desk.hears(list(record("h.a", ""","name":"login"${says("blocked")}"""), record("h.b")))
        for (odd in listOf("""{"address":"h.a"}""", """{"address":"h.a","state":"asleep","name":"other"}""", """{"address":"h.a","state":7}""")) {
            val next = s.hears(list(odd, record("h.c")))
            assertEquals(s.sessions.getValue("desk/h.a"), next.sessions["desk/h.a"], odd)
            assertEquals(setOf("desk/h.a", "desk/h.c") to s.skippedLines + 1, next.sessions.keys to next.skippedLines)
            assertEquals(s.sessions, s.hears("""{"session":$odd}""").sessions)
        }
        // Of one that was never known there is nothing to show, and what is another system's keeps nobody here.
        assertEquals(setOf("desk/h.c"), s.hears(list("""{"address":"h.new"}""", """{"address":"y.a"}""", """{"address":7}""", record("h.c"))).sessions.keys)
        assertEquals("other", s.hears(list("""{"address":"h.a"}""", record("h.a", ""","name":"other""""))).only().name, "one of the two can be read")
        // What its system cannot do any more cannot be done with this one either.
        val more = desk.hears(list(record("h.a"), record("nas/h.a"), can = """"read","relay""""))
        assertEquals(listOf(setOf(Can.READ)) to setOf("desk/h.a", "nas/h.a"), more.sessions.values.map { it.can - Can.RELAY }.distinct() to more.sessions.keys)
        val less = more.hears(list("""{"address":"h.a"}""", """{"address":"nas/h.a"}""", can = """"kill""""))
        assertEquals(Triple("desk/h.a", emptySet<Can>(), setOf("kill")), less.only().let { Triple(it.address, it.can, it.system?.can) })
    }

    @Test
    fun `the limits hold for whole records too (D187)`() {
        val full = desk.hears(list(*(0..StreamState.SESSIONS + 5).map { record("h.$it", state = if (it < 3) "finished" else "live") }.toTypedArray()))
        assertEquals((3 until StreamState.SESSIONS + 3).map { "desk/h.$it" }.toSet(), full.sessions.keys)
        assertEquals(full.sessions.keys, full.hears(session("h.new")).sessions.keys)
        assertEquals(StreamState.SESSIONS, full.hears(session("h.7", state = "finished"), session("h.new")).sessions.size)
    }
}
