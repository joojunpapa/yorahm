package com.yorahm.core.hc

import com.yorahm.core.state.Session
import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PressSafetyTest {
    private val home = FakeHome()
    private val rule = "─".repeat(40)
    private val working = """{"address":"t5","state":"live","turn":1,"foreground":{"name":"claude"},"status":{"app":"claude-code","state":"working"}}"""
    private val idle = working.replace("working", "idle")
    private fun screen(text: String) = """{"text":${JsonPrimitive(text)}}"""
    private fun box(words: String = "") = "$rule\n❯ $words\n$rule"
    private fun run(command: String): JsonObject = Json.parseToJsonElement(home.run(command).last()).jsonObject
    private val keys get() = home.hcCalls.filter { it.startsWith("[\"keys\",") }

    @Test
    fun `approval survives changes outside the dialog`() {
        if (!FakeHome.available) return
        val prompt = "$rule\n Allow this command?\n ❯ 1. Yes\n   2. No"
        val asked = "approve Bash: ls"
        val record = """{"address":"t5","state":"live","turn":4,"status":{"state":"blocked","kind":"permission","msg":"$asked"}}"""
        home.recordingHc(
            mapOf("read" to screen("Earlier output\n$prompt\n\n  week 20% · 11:00"), "get" to record),
            later = mapOf("read" to listOf(screen("More output\n$prompt\n\n  week 21% · 11:01"))),
        )
        val result = run(ActionCommands.permit("t5", 4, asked, true))
        assertEquals(JsonPrimitive(true), result["ok"], result.toString())
        assertEquals(listOf("""["keys","t5","1","--json"]"""), keys)
    }

    @Test
    fun `two simultaneous taps answer one displayed request only once`() {
        if (!FakeHome.available) return
        val prompt = "$rule\n Allow this command?\n ❯ 1. Yes\n   2. No"
        val asked = "approve Bash: ls"
        val record = """{"address":"t5","state":"live","turn":4,"status":{"state":"blocked","kind":"permission","msg":"$asked"}}"""
        home.recordingHc(mapOf("read" to screen(prompt), "get" to record),
            afterKeys = mapOf("read" to listOf(screen(box())), "get" to listOf(idle)))
        val results = listOf(1, 2).parallelStream().map { run(ActionCommands.permit("t5", 4, asked, true)) }.toList()
        assertEquals(listOf("false", "true"), results.map { it.getValue("ok").toString() }.sorted())
        assertEquals(JsonPrimitive("changed"), results.first { it["ok"] == JsonPrimitive(false) }["why"])
        assertEquals(listOf("""["keys","t5","1","--json"]"""), keys)
    }

    @Test
    fun `stop clears a folded return only when the old box was empty`() {
        if (!FakeHome.available) return
        val folded = "[Pasted text #1 +80 lines]"
        for (draft in listOf("", "keep this draft")) {
            val initial = screen(box(draft))
            val returned = screen(box(draft.ifEmpty { folded }))
            val fixture = FakeHome().apply {
                recordingHc(mapOf("read" to initial, "get" to working),
                    later = mapOf("read" to listOf(initial, returned), "get" to listOf(working, idle)))
            }
            val result = ActionResult.parse(fixture.run(ActionCommands.stop("t5", 2)).last())
            assertTrue(result.ok, result.toString())
            val pressed = fixture.hcCalls.filter { it.startsWith("[\"keys\",") }
            assertEquals(listOf("""["keys","t5","esc","--json"]""") +
                if (draft.isEmpty()) listOf("""["keys","t5","ctrl+u","ctrl+u","--json"]""") else emptyList(), pressed)
        }
    }

    @Test
    fun `an agent that rests after one second still confirms the stop`() {
        if (!FakeHome.available) return
        val initial = screen(box())
        home.recordingHc(mapOf("read" to initial, "get" to working),
            later = mapOf("read" to listOf(initial, screen(box("returned"))), "get" to listOf(working, working, idle)),
            slow = mapOf("get" to listOf(0.0, 0.0, 1.15)))
        val result = run(ActionCommands.stop("t5", 2))
        assertEquals(JsonPrimitive(true), result["stopped"], result.toString())
    }

    @Test
    fun `a key of the terminal's own pad goes in while the screen goes on, and into no other picker than the one there was`() {
        if (!FakeHome.available) return
        fun pressed(vararg screens: String): Pair<String?, Int> = FakeHome().run {
            recordingHc(mapOf("read" to screen(screens.first()), "get" to working), later = mapOf("read" to screens.drop(1).map(::screen)))
            ActionResult.parse(run(ActionCommands.keys("t5", listOf("up"))).last()).why to hcCalls.count { it.startsWith("[\"keys\",") }
        }
        assertEquals(null to 1, pressed("building 1%\n${box()}", "building 2%\n${box()}"))
        assertEquals("changed" to 0, pressed("Select model\n ❯ 1. One\n   2. Two\nEnter to confirm · Esc to cancel", box()))
    }

    @Test
    fun `a picker whose words go along with the cursor is the same one - Antigravity tells what each effort is good for`() {
        if (!FakeHome.available) return
        fun effort(bar: String, says: String) = "Set Effort\n\n  ◂      $bar      ▸\n        low      medium      high       xhigh\n    $says\n\nKeyboard: ←/→ Effort  enter Select  esc Go Back\n 5h 3% used"
        val before = effort("●━━━━━━━━━━◉──────────○──────────○", "Balanced speed and reasoning quality for most tasks  (current)")
        val after = effort("●━━━━━━━━━━●━━━━━━━━━━◉──────────○", "Deeper reasoning for hard problems").replace("3% used", "4% used")
        val pick = withKeyTarget(ActionCommands.keys("t5", listOf("right", "enter")), Session("server/t5", foreground = "agy"), before)
        for ((late, moved) in listOf(0 to after, 12 to after)) FakeHome().run {
            recordingHc(mapOf("read" to screen(before), "get" to idle.replace("claude", "agy")), afterKeys = mapOf("read" to listOf(screen(moved), screen("> "))), late = late)
            assertEquals(null, ActionResult.parse(run(pick).last()).why, "after $late looks")
            assertEquals(listOf("right", "enter"), hcCalls.filter { it.startsWith("[\"keys\",") }.map { it.split('"')[5] })
        }
        // Another one by then: no Enter.
        home.recordingHc(mapOf("read" to screen(before), "get" to idle.replace("claude", "agy")), afterKeys = mapOf("read" to listOf(screen(before.replace("Set Effort", "Switch Model")))))
        assertEquals(JsonPrimitive("changed"), run(pick)["why"])
        assertEquals(listOf("""["keys","t5","right","--json"]"""), keys)
    }

    @Test
    fun `what an agent at work says of itself is no other request - the pad over a menu goes on`() {
        if (!FakeHome.available) return
        val menu = "▔".repeat(40) + "\n  /model\n  Enter to select · Esc to cancel"
        fun at(msg: String) = working.replace("\"state\":\"working\"", "\"state\":\"working\",\"msg\":\"$msg\"")
        home.recordingHc(mapOf("read" to screen(menu), "get" to at("Reading a.kt")), later = mapOf("get" to listOf(at("Reading b.kt"))))
        assertEquals(JsonPrimitive(true), run(ActionCommands.menuKey("t5", null, "down"))["ok"])
    }
}
