package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.Prompt.Request.Act
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * What the phone shows of a request of Codex's, and what Allow, Deny and the pad do to it (D257): what is asked comes from Codex's
 * own record, its terminal only has to show that it is this request. All of them were real ones ([AgentScreens.REQUESTS]).
 */
class CodexRequestTest {
    private fun String.but(old: String, new: String) = replace(old, new).also { check(it != this) { "no $old" } }
    private fun FakeHome.result(command: String) = ActionResult.parse(run(command).joinToString("\n"))
    private fun FakeHome.seen() = result(ActionCommands.look("t5")).agent!!
    private fun FakeHome.press(dialog: String, key: String) = result(ActionCommands.codexKeys("t5", dialog, listOf(key))).why
    private fun FakeHome.answer(dialog: String, allow: Boolean) = result(ActionCommands.codexAnswer("t5", dialog, allow)).why
    private val FakeHome.pressed get() = hcCalls.map { line -> (Json.parseToJsonElement(line) as JsonArray).map { (it as JsonPrimitive).content } }
        .filter { it[0] == "keys" }.map { it.subList(2, it.size - 1).joinToString(" ") }

    /** The terminal of a request [name], with what hc says, the lines on record and the screen as they were or a little otherwise. */
    private fun <T> at(name: String, hc: (String) -> String = { it }, record: (String) -> String = { it }, screen: (String) -> String = { it }, block: FakeHome.() -> T): T {
        val moment = AgentScreens.REQUESTS.getValue(name)
        val home = FakeHome()
        val files = moment.records.mapIndexed { i, lines -> home.file(".codex/sessions/2026/12/23/rollout-$i.jsonl", record(lines) + "\n") }
        return home.holding(files) { pid ->
            home.recordingHc(mapOf("read" to """{"text":${JsonPrimitive(screen(moment.screen))}}""", "get" to hc(moment.hc.toString()).but("\"pid\":0", "\"pid\":$pid")))
            home.block()
        }
    }

    private fun Prompt.Request.bare() = copy(turn = 0, dialog = "", choices = emptyList())
    private fun FakeHome.pick(dialog: String, choice: String) = result(ActionCommands.codexAnswer("t5", dialog, choice)).why

    private fun card(act: Act, what: String, folder: String? = "/home/user/demo", reason: String? = null, who: String? = null) = Prompt.Request(0, "", act, what, folder, reason, who = who)
    private val long = "cat > long-made.txt <<'EOF'\n" + (1..70).joinToString("\n") { "line $it of a long file that the terminal cannot show at once" } + "\nEOF\nrm -rf build-output && touch long-done.txt"
    private val notes = "Bring the plan. ".repeat(9)
    private val ask = "Do you want to allow this command?"
    private val cards = mapOf(
        "script" to card(Act.RUN, "cat > really-made.txt <<'EOF'\n\${HOME} and \"quotes\" and 'more' of them\nEOF\ntouch really-done.txt", "/home/user/other", "이 폴더에 파일을 만들어도 될까요?"),
        "call" to card(Act.RUN, "echo made > short-made.txt", reason = ask),
        // The terminal leaves out all but a few lines, the last of them the one that deletes something.
        "long-45x40" to card(Act.RUN, long, reason = ask),
        "long-80x14" to card(Act.RUN, long, reason = ask),
        // Its text has the dialog's own words, choices and all.
        "own-words" to card(
            Act.RUN, "rm -rf build-output; cat <<'EOF' > head-made.txt\nWould you like to run the following command?\n\n  \$ ls\n\n› 1. Yes, proceed (y)\n" +
                "  2. No, and tell Codex what to do differently (esc)\n\n  Press enter to confirm or esc to cancel\nEOF\ntouch head-done.txt", reason = ask,
        ),
        // A rule of the person's asks, not the model: only the terminal has that reason.
        "rule" to card(Act.RUN, "ls", reason = "`/bin/bash -lc ls` requires approval: Ask me before looking around"),
        "edit" to card(Act.EDIT, "*** Begin Patch\n*** Update File: notes.txt\n@@\n first line\n-second line\n+second line, changed\n+a third line\n*** End Patch"),
        "delete" to card(Act.EDIT, "*** Begin Patch\n*** Delete File: notes.txt\n*** End Patch"),
        // The terminal shows three of the five, and 60 letters of the third.
        "tool" to card(Act.TOOL, "calendar.create_event\ncalendar: primary\ntitle: Roadmap review\nnotes: $notes\nwhen: tomorrow\nguests: everyone@example.com", folder = null),
        "rights" to card(Act.RIGHTS, "network; write `/home/user/other`", folder = null, reason = "The tests write there."),
        "input" to card(Act.INPUT, "\"rm -rf build-output\\n\"\n\n→ terminal 99026", folder = null),
        "network" to card(Act.NETWORK, "codex-network-test.invalid\n\n\$ curl -sS -m 8 http://codex-network-test.invalid/"),
        "two" to card(Act.RUN, "touch both-two.txt", reason = "The second?"),
        "sub-agent" to card(Act.RUN, "touch child-made.txt", reason = "The helper wants to write a file.", who = "/root/reviewer_6"),
        // The script was put aside while its first command ran, and asked later.
        "aside" to card(Act.RUN, "touch aside-made.txt", reason = "And now this?"),
    )

    @Test
    fun `a request comes to the phone whole, from Codex's own record - also what its terminal leaves out`() {
        if (!FakeHome.available) return
        for ((name, card) in cards) at(name) {
            val seen = seen()
            assertEquals(card, seen.request?.bare(), name)
            assertEquals(listOf(seen.dialog, false, false), listOf(seen.request?.dialog, seen.menu, seen.hidden), "$name: two buttons in place of the pad")
        }
    }

    @Test
    fun `Allow and Deny answer that request alone`() {
        if (!FakeHome.available) return
        for (name in cards.keys) at(name) {
            val dialog = seen().dialog
            assertEquals("stale", answer(dialog.reversed(), allow = true), name)
            assertEquals(null to null, answer(dialog, allow = true) to answer(dialog, allow = false), name)
            // The letter that its first choice names; the tool's names none.
            assertEquals(listOf(if (name == "tool") "1" else "y", "esc"), pressed, name)
        }
        val shown = at("call") { seen().dialog }
        // Its keys can be set otherwise. A number that stands for another choice then is no way to say yes.
        at("call", screen = { it.but("proceed (y)", "proceed (p)") }) { assertEquals(null to listOf("p"), answer(seen().dialog, allow = true) to pressed) }
        at("tool", screen = { it.but("Always allow            Run the tool and remember this choice for future tool calls", "Always allow (1)") }) { assertEquals(null to true, seen().let { it.request to it.hidden }) }
        // The same twice at once: once one of them is answered, that yes does not count for the other.
        fun again(ended: Boolean) = { lines: String ->
            val asked = lines.lines().last { "\"call_id\":\"call_" in it }
            val id = Regex("\"call_id\":\"(call_\\d+)\"").find(asked)!!.groupValues[1]
            lines + "\n" + asked.replace(id, "call_77") + if (ended) "\n" + """{"type":"response_item","payload":{"type":"function_call_output","call_id":"$id","output":"done"}}""" else ""
        }
        val both = at("call", record = again(ended = false)) { seen().dialog }
        at("call", record = again(ended = true)) { assertEquals("stale" to null, answer(both, allow = true) to answer(seen().dialog, allow = true)) }
        // The same words again, asked in another turn or as another call: nobody has said yes to those.
        at("call", hc = { it.but("\"turn\":1", "\"turn\":2") }) { assertEquals("stale" to emptyList(), answer(shown, allow = true) to pressed) }
        at("call", record = { it.but("\"call_id\":\"call_", "\"call_id\":\"call_9") }) { assertEquals("stale" to emptyList(), answer(shown, allow = true) to pressed) }
    }

    @Test
    fun `the terminal's own choices come with it, in its words, and each presses its own key (D279)`() {
        if (!FakeHome.available) return
        val no = "No, and tell Codex what to do differently (esc)"
        val yes = "Yes, proceed (y)"
        fun again(what: String) = "Yes, and don't ask again for commands that start with `$what` (p)"
        val files = "Yes, and don't ask again for these files (a)"
        val offered = mapOf(
            "script" to listOf(yes, no), "call" to listOf(yes, again("echo made > short-made.txt"), no), "long-45x40" to listOf(yes, no), "own-words" to listOf(yes, no),
            "edit" to listOf(yes, files, no), "delete" to listOf(yes, files, no),
            "tool" to listOf(
                "Allow                   Run the tool and continue", "Allow for this session  Run the tool and remember this choice for this session",
                "Always allow            Run the tool and remember this choice for future tool calls", "Cancel                  Cancel this tool call",
            ),
            "aside" to listOf(yes, again("touch aside-made.txt"), no),
        )
        for ((name, choices) in offered) {
            val seen = at(name) { seen() }
            assertEquals(choices, seen.request?.choices, name)
            choices.forEachIndexed { i, choice ->
                val key = Regex("\\((\\S|esc)\\)$").find(choice)?.groupValues?.get(1) ?: "${i + 1}"
                at(name) { assertEquals(null to listOf(key), pick(seen.dialog, choice) to pressed, "$name: $choice") }
            }
        }
        for (name in cards.keys) assertTrue(at(name) { seen() }.request!!.choices.run { size >= 2 && first().startsWith(if (name == "tool") "Allow" else "Yes") }, name)
        val asked = at("call") { seen() }
        val choices = asked.request!!.choices
        // It offers something else by now, as another rule, or the phone has made the words up: nothing is pressed.
        at("call", screen = { it.but("start with `echo made > short-made.txt` (p)", "start with `echo` (p)") }) { assertEquals("changed" to emptyList(), pick(asked.dialog, choices[1]) to pressed) }
        at("call") { assertEquals(listOf("changed", "stale") to emptyList(), listOf(pick(asked.dialog, "Yes"), pick(asked.dialog.reversed(), yes)) to pressed) }
        // Its letter is another one now: that is what the row says too, and it is another row.
        at("call", screen = { it.but("short-made.txt` (p)", "short-made.txt` (w)") }) { assertEquals("changed" to emptyList(), pick(asked.dialog, choices[1]) to pressed) }
        // Half a row, or a list of which the rest cannot be told: Allow and Deny alone.
        for ((old, new) in listOf("  3. No, and tell Codex what to do differently (esc)" to "  4. No, and tell Codex what to do differently (esc)", "short-made.txt` (p)" to "short-\nmade.txt` (p)"))
            at("call", screen = { it.but(old, new) }) { assertEquals(emptyList(), seen().request?.choices, new) }
    }

    @Test
    fun `to change a line of a file and to delete the file look the same on the terminal, and are two requests`() {
        if (!FakeHome.available) return
        fun asks(name: String) = AgentScreens.REQUESTS.getValue(name).screen.substringAfter("Would you like")
        assertEquals(asks("edit"), asks("delete"))
        val changing = at("edit") { seen().dialog }
        at("delete", hc = { it.but("\"turn\":3", "\"turn\":1") }) {
            assertEquals("stale", answer(changing, allow = true))
            assertEquals("changed", press(changing, "enter"))
            assertEquals(emptyList(), pressed)
        }
    }

    @Test
    fun `where the record does not tell what is asked - a note, the pad, and nothing that says yes`() {
        if (!FakeHome.available) return
        fun end(call: String) = """{"type":"response_item","payload":{"type":"function_call_output","call_id":"$call","output":"done"}}"""
        val id = Regex("\"call_id\":\"(call_\\d+)\"").findAll(AgentScreens.REQUESTS.getValue("call").records.single()).last().groupValues[1]
        fun check(name: String, told: String, record: (String) -> String = { it }, screen: (String) -> String = { it }) = at(name, record = record, screen = screen) {
            val seen = seen()
            assertEquals(listOf(null, true, true), listOf(seen.request, seen.hidden, seen.menu), told)
            assertTrue("1. " in seen.text && AgentScreens.REQUESTS.getValue(name).screen.lines().last() in seen.text, "$told\n${seen.text}")
            for (key in listOf("enter", "space")) assertEquals("hidden", press(seen.dialog, key), told)
            assertEquals("stale", answer(seen.dialog, allow = true), told)
            assertEquals(emptyList(), pressed, told)
            assertEquals(null to listOf("esc"), press(seen.dialog, "esc") to pressed, told)
        }
        check("computed", "a script works the command out as it runs")
        check("form", "what a tool's server asks for is on no record")
        check("call", "no such call", record = { lines -> lines.lines().filterNot { id in it }.joinToString("\n") })
        check("call", "the call has ended", record = { it + "\n" + end(id) })
        check("call", "left behind by a Codex that was killed", record = { it + "\n" + """{"type":"event_msg","payload":{"type":"task_started"}}""" })
        check("call", "the terminal asks for something else", screen = { it.but("short-made", "other-made") })
        check("call", "the terminal asks for more", screen = { it.but("short-made.txt", "short-made.txt; ls") })
        check("call", "there is more to it than the terminal has", record = { it.but("short-made.txt", "short-made.txt; rm -rf build-output") })
        check("tool", "another tool", record = { it.but("create_event", "delete_event") })
        check("tool", "a tool that is given something else", record = { it.but("primary", "secondary") })
        check("call", "a yes to more than this once", screen = { it.but("1. Yes, proceed (y)", "1. Yes, and don't ask again") })
        check("call", "words parted otherwise", screen = { it.but("echo made", "echomade") })
        check("input", "for another terminal", screen = { it.but("to terminal 99026?", "to terminal 99027?") })
        // Which of a script's calls asks only shows on the terminal, and not all of it: the folder does not.
        check("script", "beside a call that it works out as it runs", record = { it.but("text(r);", "text(r); await tools.exec_command({cmd: next});") })
        check("call", "rights that the record does not have", screen = { it.but("  \$ echo", "  Permission rule: network\n\n  \$ echo") })
        check("call", "to be run on another machine", screen = { it.but("Environment: local", "Environment: build-box") })
    }

    @Test
    fun `what goes with a command or an edit is on the card too`() {
        if (!FakeHome.available) return
        fun with(name: String, more: String = "", screen: (String) -> String = { it }) =
            at(name, record = { if (more.isEmpty()) it else it.but("\\\"cmd\\\": ", more + "\\\"cmd\\\": ") }, screen = screen) { seen().request?.bare() }
        val rule = "network; read `/home/user/a`, `/home/user/b`; write `/home/user/c`"
        val rights = "\\\"additional_permissions\\\": {\\\"network\\\": {\\\"enabled\\\": true}, \\\"file_system\\\": {\\\"read\\\": [\\\"/home/user/a\\\", \\\"/home/user/b\\\"], \\\"write\\\": [\\\"/home/user/c\\\"]}}, "
        val asked = cards.getValue("call")
        assertEquals(asked.copy(rights = rule), with("call", rights) { it.but("  \$ echo", "  Permission rule: network; read `/home/user/a`,\n  `/home/user/b`; write `/home/user/c`\n\n  \$ echo") })
        assertEquals(null, with("call", rights), "rights that the terminal does not name")
        assertEquals(asked.copy(what = asked.what + "\n\n→ shell /tmp/bash"), with("call", "\\\"shell\\\": \\\"/tmp/bash\\\", "), "the terminal says nothing of another shell")
        // A reason of Codex's own takes the place of the model's.
        assertEquals(asked.copy(reason = "command failed; retry without sandbox?"), with("call") { it.but("Do you want to allow this command?", "command failed; retry without\n  sandbox?") })
        assertEquals(cards.getValue("edit").copy(reason = "command failed; retry without sandbox?"), with("edit") { it.but("Apply proposed file edits", "command failed; retry without\n  sandbox?") })
    }

    @Test
    fun `two requests at once - the one the terminal shows, whichever came first`() {
        if (!FakeHome.available) return
        at("two", screen = { it.but("both-two", "both-one").but("The second?", "The first?") }) {
            assertEquals(card(Act.RUN, "touch both-one.txt", reason = "The first?"), seen().request?.bare())
        }
    }

    /** A line on record: a call of the newer models, which is a script. */
    private fun script(text: String) = """{"type":"response_item","payload":{"type":"custom_tool_call","call_id":"call_77","name":"exec","input":${JsonPrimitive(text)}}}"""

    @Test
    fun `a request is certain only while no other call could be the one that asks`() {
        if (!FakeHome.available) return
        fun beside(name: String, other: String) = at(name, record = { it + "\n" + script(other) }) { seen().run { request?.what to hidden } }
        val alike = "await tools.exec_command({cmd: ${JsonPrimitive(long.but("rm -rf build-output", "ls"))}, justification: \"$ask\"});"
        val computed = "await tools.exec_command({cmd: parts.join(\" \"), justification: \"$ask\"});"
        val another = "const all = tools; await all.exec_command(commands[1]);"
        val outOfText = "await eval(${JsonPrimitive(computed)});"
        for (name in listOf("long-45x40", "long-80x14")) for (other in listOf(alike, computed, another, outOfText)) assertEquals(null to true, beside(name, other), "$name\n$other")
        assertEquals(null to true, beside("edit", "await tools.apply_patch(patches[0]);"), "of an edit the terminal shows only the files")
        // The script puts the end of it in as it runs.
        val filled = "await tools.exec_command({cmd: `" + long.but("rm -rf build-output", "\${rest}") + "`, justification: \"$ask\"});"
        for (name in listOf("long-45x40", "long-80x14")) {
            assertEquals(null to true, at(name, record = { lines -> lines.lines().filterNot { "\"custom_tool_call\"" in it }.joinToString("\n") + "\n" + script(filled) }) { seen().run { request?.what to hidden } }, name)
        }
        // With the whole command on the terminal the folder is still not there. Of 931 scripts that asked, one had such a call beside it.
        assertEquals(null to true, beside("call", computed))
        assertEquals(long to false, beside("long-45x40", "await tools.exec_command({cmd: \"ls\"}); await tools.apply_patch(patches[0]);"))
    }

    @Test
    fun `the scripts of the newer models are read as they write them, and never guessed at`() {
        if (!FakeHome.available) return
        val command = "echo made > short-made.txt"
        fun shown(text: String) = at("call", record = { lines -> lines.lines().filterNot { "\"function_call\"" in it }.joinToString("\n") + "\n" + script(text) }) { seen().run { request?.what to hidden } }
        val plain = listOf(
            """const r = await tools.exec_command({cmd: "$command", justification: "$ask"}); text(r);""",
            """// https://example.com says { so }
              |await tools.exec_command({"cmd":"$command","justification":"$ask",});""".trimMargin(),
            """const r = await tools.exec_command({ /* cmd: "ls" */ cmd: '$command', max_output_tokens: 1200, tty: false, justification: `$ask` })""",
            """await Promise.all([tools.exec_command({cmd: "ls"}), tools.exec_command({cmd: "echo made \x3e short-\u006dade.t\u{78}t", justification: "$ask"})])""",
            """text("tools are fine"); await tools.exec_command ( {cmd: "echo made > \
              |short-made.txt", justification: "$ask"} )""".trimMargin(),
        )
        for (text in plain) assertEquals(command to false, shown(text), text)
        val worked = listOf(
            """await tools.exec_command({cmd: "echo made > " + name, justification: "$ask"})""", """await tools.exec_command({cmd: `echo made > ${'$'}{name}`, justification: "$ask"})""",
            """await tools.exec_command({cmd, justification: "$ask"})""", """const run = tools.exec_command; await run({cmd: "$command", justification: "$ask"})""",
            """await tools["exec_command"]({cmd: "$command", justification: "$ask"})""", """await tools.exec_command(first ? {cmd: "$command"} : {cmd: "ls"})""",
            """await tools.exec_command({cmd: "$command", justification: "$ask"} && other)""", """await tools.exec_command({cmd: "$command", justification: "$ask", ...more})""",
        )
        for (text in worked) assertEquals(null to true, shown(text), text)
    }

    @Test
    fun `a question is answered with the pad, all of it over the choices where the terminal has no room for it`() {
        if (!FakeHome.available) return
        // The second of two, on a terminal of seven rows: one of its answers is to be seen.
        at("question-45x7") {
            val seen = seen()
            assertEquals(listOf(null, false, true), listOf(seen.request, seen.hidden, seen.menu))
            assertEquals("Which size?\nSmall  For phones.\nLarge  For desks.\n\n" + AgentScreens.REQUESTS.getValue("question-45x7").screen.trimStart('\n'), seen.text)
            assertEquals(null to listOf("enter"), press(seen.dialog, "enter") to pressed)
        }
    }

    @Test
    fun `a Codex that hides what it has open - its talks are known by the locks it holds on them`() {
        if (!FakeHome.available) return
        for ((name, own) in listOf("call" to ".codex", "sub-agent" to "work/codex", "long-45x40" to ".codex")) for (launcher in listOf(false, true)) {
            val moment = AgentScreens.REQUESTS.getValue(name)
            val home = FakeHome()
            val files = moment.records.map { lines ->
                val id = Regex("\"session_meta\",\"payload\":\\{\"id\":\"([0-9a-f-]{36})\"").find(lines)!!.groupValues[1]
                home.file("$own/sessions/2026/12/23/rollout-2026-12-23T05-39-00-$id.jsonl", lines + "\n")
            }
            home.hiding(files, home.dir.resolve(own), launcher) { pid ->
                // hc cannot see it either, and names no program for its terminal (0.1.23).
                home.recordingHc(mapOf("read" to """{"text":${JsonPrimitive(moment.screen)}}""", "get" to moment.hc.toString().but("\"foreground\":{\"name\":\"codex\",\"pid\":0}", "\"pid\":$pid")))
                assertEquals(cards.getValue(name), home.seen().request?.bare(), "$name in $own, launcher=$launcher")
            }
        }
    }

    @Test
    fun `a Codex that hides itself in a home that nobody near it names, or that has two names - its request has a card all the same`() {
        if (!FakeHome.available) return
        val moment = AgentScreens.REQUESTS.getValue("call")
        for ((what, link, around) in listOf(Triple("the usual home, and the login names another", null, "work"), Triple("a link leads to it", "another-home", ".codex"))) {
            val home = FakeHome()
            val file = home.file(".codex/sessions/2026/12/23/rollout-2026-12-23T05-39-00-01234567-89ab-7cde-8f01-23456789abcd.jsonl", moment.records.single() + "\n")
            link?.let { Files.createSymbolicLink(home.dir.resolve(it).toPath(), home.dir.resolve(".codex").toPath()) }
            home.hiding(listOf(file), around = home.dir.resolve(around)) { pid ->
                home.recordingHc(mapOf("read" to """{"text":${JsonPrimitive(moment.screen)}}""", "get" to moment.hc.toString().but("\"foreground\":{\"name\":\"codex\",\"pid\":0}", "\"pid\":$pid")))
                assertEquals(cards.getValue("call"), home.result("CODEX_HOME=${home.dir}/$around ${ActionCommands.look("t5")}").agent!!.request?.bare(), what)
            }
        }
        // Another home has a link to the locks of this one: its record is not found then, so a note and the pad.
        val home = FakeHome().apply { shareLocks() }
        val file = home.file(".codex/sessions/2026/12/23/rollout-2026-12-23T05-39-00-01234567-89ab-7cde-8f01-23456789abcd.jsonl", moment.records.single() + "\n")
        home.hiding(listOf(file)) { pid ->
            home.recordingHc(mapOf("read" to """{"text":${JsonPrimitive(moment.screen)}}""", "get" to moment.hc.toString().but("\"foreground\":{\"name\":\"codex\",\"pid\":0}", "\"pid\":$pid")))
            assertEquals(Triple(null, true, true), home.seen().let { Triple(it.request, it.hidden, it.menu) })
        }
    }

    @Test
    fun `another file that Codex holds open, or half a line, does no harm`() {
        if (!FakeHome.available) return
        val moment = AgentScreens.REQUESTS.getValue("call")
        val home = FakeHome()
        val files = listOf("rollout-a.jsonl" to "{\"half\":", "rollout-b.jsonl" to "", "notes.jsonl" to "x", "rollout-c.jsonl" to moment.records.single() + "\n{\"timestamp\":\"2026-12-2").map { (name, text) -> home.file(".codex/$name", text) }
        home.holding(files) { pid ->
            home.recordingHc(mapOf("read" to """{"text":${JsonPrimitive(moment.screen)}}""", "get" to moment.hc.toString().but("\"pid\":0", "\"pid\":$pid")))
            assertEquals("echo made > short-made.txt", home.seen().request?.what)
        }
        assertNotEquals(at("call") { seen().dialog }, at("rule") { seen().dialog })
    }
}
