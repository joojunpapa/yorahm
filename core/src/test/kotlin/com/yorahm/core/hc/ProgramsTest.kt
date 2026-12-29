package com.yorahm.core.hc

import com.yorahm.core.transcript.FakeHome
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which agent runs in a terminal, as every helper asks for it: by the record of the terminal (programs.py agent_of). */
class ProgramsTest {
    /**
     * Down: the program in front, - for none. Across: who has reported a state there, - for nobody, ? for one without a name. An agent in front
     * is that one. With anything else in front it is who has reported: that program has a terminal of its own for it, or brings it here from
     * another machine, and a script may have started that. A record has no state of one that has ended. Names that only look like one are none.
     */
    private val table = """
        in-front     -       claude-code  codex   antigravity  opencode  ?
        -            -       claude       codex   agy          -         -
        claude       claude  claude       claude  claude       claude    claude
        codex        codex   codex        codex   codex        codex     codex
        agy          agy     agy          agy     agy          agy       agy
        bash         -       claude       codex   agy          -         -
        zsh          -       claude       codex   agy          -         -
        sh           -       claude       codex   agy          -         -
        node         -       claude       codex   agy          -         -
        ssh          -       claude       codex   agy          -         -
        vim          -       claude       codex   agy          -         -
        Codex        -       claude       codex   agy          -         -
        antigravity  -       claude       codex   agy          -         -
        claude-code  -       claude       codex   agy          -         -
    """.trimIndent().lines().map { it.trim().split(Regex("\\s+")) }

    @Test
    fun `an agent is told by the program in front, and where that is none by who has reported`() {
        if (!FakeHome.available) return
        val cases = table.drop(1).flatMap { row -> table.first().drop(1).zip(row.drop(1)).map { (app, expected) -> Triple(row.first(), app, expected) } }
        fun json(value: String) = if (value == "-") "null" else "\"$value\""
        val asked = cases.joinToString(",") { (front, app, _) ->
            val status = when (app) { "-" -> "null"; "?" -> """{"state":"working"}"""; else -> """{"app":"$app","state":"working"}""" }
            """{"state":"live","foreground":${if (front == "-") "null" else """{"name":${json(front)},"pid":1}"""},"status":$status}"""
        }
        val home = FakeHome()
        val script = home.file("ask.py", javaClass.getResource("programs.py")!!.readText() + "\nimport json, sys\nfor each in json.load(open(sys.argv[1])):\n    print(agent_of(each) or '-')\nprint(agent_of({}) or '-')\n")
        val said = home.run("python3 $script ${home.file("cases.json", "[$asked]")}")
        assertEquals(cases.map { (front, app, expected) -> "$front, $app: $expected" } + "nothing is known: -", cases.zip(said).map { (case, it) -> "${case.first}, ${case.second}: $it" } + "nothing is known: ${said.last()}")
    }

    /** hc names the script then, and goes on telling what the agent says. All that the phone does goes by [agent_of] and by that state. */
    @Test
    fun `an agent that a script has in another terminal gets the phone's answer, and no words where they would run as a command`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val commands = JsonObject(mapOf("allow" to ActionCommands.permit("t1", 0, "approve Bash: ls", allow = true), "send" to ActionCommands.send("t1", "touch a.txt")).mapValues { JsonPrimitive(it.value) })
        val helpers = File(javaClass.getResource("programs.py")!!.toURI()).parentFile.parentFile
        val phone = File(javaClass.getResource("/contract/phone.py")!!.toURI())
        assertEquals(
            listOf(
                """{"command": "allow", "ok": true, "why": null, "came": [1]}""",
                """{"command": "send", "ok": false, "why": "input", "came": []}""",
                """{"command": "send", "ok": true, "why": null, "came": ["touch a.txt"]}""",
            ),
            home.run("python3 -SEB $phone $helpers ${home.file("commands.json", commands.toString())}"),
        )
    }

    /** hc's adapter where hc says something else than it does today. What it is asked, and what it answers, is given in the script itself. */
    @Test
    fun `hc's adapter - what is known stays known, and a look is read however it is written`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val parts = listOf("../hc/common.py", "system.py", "hc.py", "../hc/programs.py", "hc_records.py", "hc_acts.py", "hc_window.py")
        val script = home.file("adapter.py", parts.joinToString("\n") { javaClass.getResource("/com/yorahm/core/system/$it")!!.readText() } + "\n" + """
            class Told(Hc):
                def __init__(self, *answers): self.answers = list(answers)
                def ask(self, *args, limit=None):
                    answer = self.answers.pop(0)
                    if isinstance(answer, Exception): raise answer
                    return answer
            def end(call, *args):
                try: reply, ok = call(*args)
                except NoAnswer as trouble: return "nobody knows: " + trouble.args[0]
                return "done" if ok else "no: %s %s" % (reply["error"]["kind"], reply["error"].get("address"))
            live = {"state": "live", "address": "t5"}, True
            taken = no("exists")
            print(end(Told(taken, (dict(live[0]), True)).start, "demo", "/"))
            print(end(Told(no("exists"), NoAnswer("timeout")).start, "demo", "/"))
            print(end(Told(live, live, no("gone")).kill, "t5"))
            print(end(Told(live, live, no("cannot")).kill, "t5"))
            print(end(Told(({"state": "live", "records": ["odd"]}, True)).get, "t5"))
            def painted(rows):
                class Window:
                    typing = 0
                    def __init__(self, *_): pass
                    def __enter__(self): return self
                    def __exit__(self, *_): pass
                    def ask(self, id, observe=False): return b'{"result": {}}'
                    def paint(self, reply): return "\x1b[H" + rows
                return type("Painted", (Hc,), {"Window": Window})().read("t5")[0]["solid"].split("\n")
            print(painted("\x1b[0m\x1b[2mgrey\x1b[0m word\r\n\x1b[2mgrey\x1b[22m word\r\n\x1b[0;2mgrey\x1b[m word\r\n\x1b[38;2;7;2;1mred\x1b[38;5;2m green\x1b[1m bold\r\n\x1b[0m\x1b[7mg\x1b[27m\x1b[2mrey\x1b[0m."))
        """.trimIndent())
        assertEquals(
            listOf("no: exists t5", "no: exists None", "done", "no: cannot None", "nobody knows: output", "['     word', '     word', '     word', 'red green bold', '    .']"),
            home.run("python3 $script"),
        )
    }
}
