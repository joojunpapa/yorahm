package com.yorahm.core.state

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.state.DisplayState.BACKGROUND
import com.yorahm.core.state.DisplayState.BLOCKED
import com.yorahm.core.state.DisplayState.DONE
import com.yorahm.core.system.SessionLines
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Sessions that are told in whole records: each stop rings once, by its number. */
class StopsTest {
    /** What a phone keeps of one stream over all its lines and over every break in it. */
    private class Phone {
        private var stream = first
        private var known = emptyMap<String, Session>()

        fun hear(line: String): List<Alert> {
            stream = stream.apply(SessionLines.parse(line), nowMs = 0)
            val rings = alertsBetween(known, stream.sessions)
            for ((address, now) in stream.sessions) knownAfter(known[address], now)?.let { known = known + (address to it) }
            return rings
        }

        /** The stream has ended, and a new one begins with all there is. */
        fun again() { stream = first }
    }

    private companion object { val first = StreamState("desk", from = Lines.Whole("yorahm", "y")) }

    private fun record(status: String, turn: String?) = """{"address":"y.a","state":"live"$status${turn?.let { ""","turn":$it""" }.orEmpty()}}"""
    private fun list(record: String) = """{"system":"yorahm","can":["read"],"running":true,"terminals":[$record]}"""

    /**
     * The rings of one session, by its states one after the other: `done:5` with the number of its stop, `done` where nobody knows it, `shell`,
     * `-` where nobody knows even the state, and `|` for a break: the next one comes in a first line.
     */
    private fun rings(told: String): List<Pair<DisplayState, Long?>> {
        val phone = Phone()
        var first = true
        return told.split(' ').flatMap { word ->
            if (word == "|") { first = true; phone.again(); return@flatMap emptyList() }
            val (state, turn) = word.split(':').let { it.first() to it.getOrNull(1) }
            val status = when (state) { "-" -> ""; "shell" -> ""","status":null"""; else -> ""","status":{"app":"claude-code","state":"$state"}""" }
            phone.hear(record(status, turn).let { if (first) list(it) else """{"session":$it}""" }).also { first = false }
        }.map { it.state to it.turn }
    }

    @Test
    fun `each stop rings once, whatever its state was in between`() {
        assertEquals(listOf(DONE to 5L, BLOCKED to 7L, DONE to 9L), rings("shell working:1 done:5 working:6 blocked:7 working:8 done:9"))
        assertEquals(listOf(DONE to 5L), rings("shell done:5 idle:9 done:5"), "it is called idle once somebody has looked, and done again")
        assertEquals(listOf(DONE to 5L), rings("shell done:5 working:6 done:5 blocked:5 background:5"))
        assertEquals(listOf(BACKGROUND to 5L), rings("shell background:5 done:5 background:5"), "the work behind an answer comes to an end")
        assertEquals(listOf(BLOCKED to 5L, BLOCKED to 6L), rings("shell blocked:5 blocked:6"), "answered, and asked again, between two looks")
        assertEquals(listOf(DONE to 5L, DONE to 6L), rings("shell done:5 done:6"))
        assertEquals(listOf(DONE to 9L), rings("shell done:9 done:7 blocked:8 done:9"), "a number does not go back: an old one that is told again is no news")
        assertEquals(emptyList(), rings("shell working:5 idle:6 error:7 shell:8 unknown:9"))
    }

    @Test
    fun `a session that comes on a machine that was known rings at the first look, and any other one does not`() {
        val asks = first.apply(SessionLines.parse(list(record(""","status":{"state":"blocked"}""", "1"))), 0).sessions
        for (live in listOf(true, false)) {
            assertEquals(listOf(Alert("desk/y.a", BLOCKED, 1)), alertsBetween(emptyMap(), asks, acrossDrop = !live, known = setOf("desk")))
            for (known in listOf(emptySet(), setOf("nas"))) assertEquals(emptyList(), alertsBetween(emptyMap(), asks, acrossDrop = !live, known = known))
            // A question whose program has ended waits for nobody.
            assertEquals(emptyList(), alertsBetween(emptyMap(), asks.mapValues { it.value.copy(alive = false) }, acrossDrop = !live, known = setOf("desk")))
        }
    }

    @Test
    fun `at work or at rest a number is none of a stop`() {
        assertEquals(listOf(DONE to 5L), rings("shell working:9 done:5"))
        assertEquals(listOf(DONE to 5L), rings("shell idle:9 done:5"))
        assertEquals(listOf(DONE to 5L, DONE to 7L), rings("shell done:5 idle:9 done:7"))
    }

    @Test
    fun `what is seen for the first time is no news, and unknown is not seen`() {
        assertEquals(emptyList(), rings("done:5 done:5 idle:6 done:5"))
        assertEquals(listOf(DONE to 6L), rings("done:5 done:6"))
        assertEquals(emptyList(), rings("- unknown:3 - done:5"), "its program was silent at first: how old the answer is nobody knows")
        assertEquals(listOf(DONE to 6L), rings("- done:5 - unknown done:6"))
        assertEquals(listOf(DONE to 5L), rings("shell done:5 - done:5 unknown done:5"), "unknown for seconds, and there again")
    }

    @Test
    fun `what is known outlives a break - what is there after it and was not told rings, what has come and gone does not`() {
        assertEquals(listOf(DONE to 5L), rings("shell working:1 | done:5 | done:5 | idle:6 | done:5"))
        assertEquals(listOf(DONE to 5L, DONE to 8L), rings("shell done:5 | done:8"))
        assertEquals(listOf(DONE to 5L), rings("shell done:5 | working:9 | idle:9"))
        assertEquals(listOf(DONE to 5L, BLOCKED to 7L), rings("shell done:5 | - blocked:7"))
    }

    @Test
    fun `without a number another state is a new stop, and done and background are one`() {
        assertEquals(listOf(DONE to null, BLOCKED to null, BACKGROUND to null), rings("shell done done blocked blocked working background done"))
        assertEquals(listOf(DONE to null), rings("shell done - unknown done"))
        assertEquals(listOf(DONE to null, DONE to null), rings("shell done idle done"))
        // A number can be missing for once.
        assertEquals(listOf(DONE to 5L), rings("shell done:5 done done:5 idle done:5"))
        assertEquals(listOf(DONE to 5L), rings("shell done:5 done idle done:5"), "it is still known from before")
        assertEquals(listOf(DONE to null), rings("shell done done:5 idle done:5"))
        assertEquals(listOf(DONE to 5L, DONE to null), rings("shell done:5 working done done:9"), "the second stop gets its number later")
        assertEquals(listOf(DONE to 5L, DONE to null, DONE to 12L), rings("shell done:5 working done done:9 working done:12"))
    }

    /** The rule once more, told by what is true and not by what was kept: [seen] = the stops that somebody has looked at. */
    @Test
    fun `whatever a day brings, a stop rings when it is looked at first, and never again`() {
        val random = Random(20261224)
        var rang = 0
        repeat(3_000) {
            var time = 100L
            var stop = false; var number = time; var word = "shell"
            val seen = mutableSetOf<Long>(); var known = false
            val told = StringBuilder("|"); val expected = mutableListOf<Pair<DisplayState, Long?>>()
            repeat(5 + random.nextInt(30)) {
                time += 1 + random.nextInt(5)
                // It stops, goes on, or is what it was; an answer can lose the work behind it, and be called idle once somebody has looked.
                when (random.nextInt(4)) {
                    0 -> { stop = true; number = time; word = listOf("done", "background", "blocked")[random.nextInt(3)] }
                    1 -> { stop = false; number = time; word = listOf("working", "idle", "error", "shell")[random.nextInt(4)] }
                    2 -> if (stop && word != "blocked") word = if (random.nextInt(3) == 0) "idle" else "done"
                }
                if (random.nextInt(5) == 0) told.append(" |")
                if (random.nextInt(3) > 0) { // somebody looks
                    val shown = if (random.nextInt(6) == 0) listOf("-", "unknown")[random.nextInt(2)] else word
                    told.append(" $shown:$number")
                    if (shown in listOf("done", "background", "blocked") && seen.add(number) && known) expected += DisplayState.valueOf(shown.uppercase()) to number
                    if (shown != "-" && shown != "unknown") known = true
                }
            }
            assertEquals(expected, rings(told.toString()), "$told")
            rang += expected.size
        }
        assertEquals(true, rang > 5_000, "$rang")
    }

    @Test
    fun `what another system has said under the same address counts for nothing, either way`() {
        val done = first.apply(SessionLines.parse(list(record(""","status":{"state":"done"}""", "5"))), 0).sessions
        val working = mapOf("desk/y.a" to Session("desk/y.a", status = AgentStatus(state = "working"), turn = 1))
        assertEquals(emptyList(), alertsBetween(working, done))
        assertEquals(5L, knownAfter(working.getValue("desk/y.a").copy(turn = 99), done.getValue("desk/y.a"))?.turn)
        val hc = mapOf("desk/y.a" to Session("desk/y.a", status = AgentStatus(state = "blocked"), turn = 9))
        assertEquals(emptyList(), alertsBetween(done, hc, acrossDrop = true))
    }

    // ── what the real Claude Code said ───────────────────────────────────────────────────────────────────────

    /** One word that it said to its terminal, and in which step. [record] = the session after it. */
    private class Word(val step: Int, val ms: Long, val record: JsonObject)

    /**
     * The steps of [version], and every word in them with the time in ms, measured 2026-12-24 in a terminal that keeps such words (OSC 7501).
     * The records are made of them as the helpers on a machine do it: `working` with its own words for work that goes on is `background`, and
     * a stop has the number of the first word that told of it, however many there are.
     */
    private fun real(version: String): Pair<List<Step>, List<Word>> {
        val steps = Step.of("/system/stops-$version.txt")
        var state = ""; var turn = 0; var status = JsonObject(emptyMap()); var said = 0
        val work = mutableMapOf<String, JsonObject>()
        val words = steps.flatMapIndexed { step, it -> it.lines.map { line -> Triple(step, line.substringBefore(' ').toLong(), Json.parseToJsonElement(line.substringAfter(' ')).jsonObject) } }
            .map { (step, ms, word) ->
                said++
                val id = word["id"]?.jsonPrimitive?.content
                if (id != null) {
                    if (word.getValue("state").jsonPrimitive.content == "clear") work -= id else work[id] = JsonObject(word - "id")
                } else {
                    val left = Regex("\\d+ .+ still running").matches(word["msg"]?.jsonPrimitive?.content.orEmpty())
                    val now = if (left) "background" else word.getValue("state").jsonPrimitive.content
                    if (now == "blocked" || (if (now == "background") "done" else now) != (if (state == "background") "done" else state)) turn = said
                    state = now
                    status = JsonObject(word + ("app" to JsonPrimitive("claude-code")) + ("state" to JsonPrimitive(now)))
                }
                Word(step, ms, buildJsonObject { put("address", "y.a"); put("state", "live"); put("status", status); put("turn", turn); put("status_ms", ms); put("records", JsonObject(work.toMap())) })
            }
        return steps to words
    }

    /** How often it rings in each step, when the phone hears these lines. */
    private fun rung(steps: List<Step>, looks: List<Word>, line: (JsonObject) -> JsonObject = { it }): List<Step> {
        val phone = Phone()
        phone.hear(list(record(""","status":null""", null)))
        val rings = looks.groupBy({ it.step }, { look -> phone.hear("""{"session":${line(look.record)}}""").size })
        return steps.mapIndexed { i, step -> step.copy(rings = rings[i].orEmpty().sum()) }
    }

    /** Nobody hears the words themselves: the helpers look once a second, the first time [after] ms from the first word. */
    private fun onceASecond(words: List<Word>, after: Long): List<Word> =
        generateSequence(words.first().ms + after) { it + 1_000 }.takeWhile { it < words.last().ms + 2_000 }.map { at -> words.last { it.ms <= at } }.toList()

    @Test
    fun `every stop of a real day rings once, word by word and when it is looked at once a second`() {
        for ((version, stops) in listOf("2.1.355" to 13, "2.1.337" to 11)) {
            val (steps, words) = real(version)
            assertEquals(stops, steps.sumOf { it.rings })
            assertEquals(steps, rung(steps, words), version)
            for (after in 0L..950 step 50) assertEquals(steps, rung(steps, onceASecond(words, after)), "$version, looked at $after ms later")
        }
    }

    @Test
    fun `it is the same with the app closed, when only what may ring is told`() {
        for (version in listOf("2.1.355", "2.1.337")) {
            val (steps, words) = real(version)
            fun state(r: JsonObject) = r.getValue("status").jsonObject.getValue("state").jsonPrimitive.content.let { if (it == "background") "done" else it }
            for (after in 0L..950 step 50) {
                val looks = onceASecond(words, after)
                // A line comes when the state is another one, or it has stopped anew; done and background are one (contract, section 7).
                val told = looks.filterIndexed { i, look -> i == 0 || state(look.record) != state(looks[i - 1].record) || state(look.record) in listOf("done", "blocked") && look.record["turn"] != looks[i - 1].record["turn"] }
                assertEquals(true, told.size < 30, "${told.size} lines of ${looks.size}")
                assertEquals(steps, rung(steps, told), version)
            }
        }
    }

    @Test
    fun `without numbers a real day rings as often, as long as every state is heard`() {
        for (version in listOf("2.1.355", "2.1.337")) real(version).let { (steps, words) -> assertEquals(steps, rung(steps, words) { JsonObject(it - "turn") }, version) }
    }
}
