package com.yorahm.core.transcript

import com.yorahm.core.transcript.AgyTranscript.AccountQuota
import com.yorahm.core.transcript.AgyTranscript.Bucket
import com.yorahm.core.transcript.AgyTranscript.QuotaGroup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** agy.py as the app runs it, what it does: as [CodexHelperTest] for codex.py. */
class AgyHelperTest {
    private val id = "01234567-89ab-4cde-8f01-23456789abcd"
    private val other = "01234567-89ab-4cde-8f01-aaaaaaaaaaaa"
    private val json = Json

    private fun FakeHome.talk(vararg lines: String, id: String = this@AgyHelperTest.id, home: String = "") =
        file("$home.gemini/antigravity-cli/brain/$id/.system_generated/logs/transcript.jsonl", lines.joinToString("") { it + "\n" })
    /** A file that Antigravity has open while it is in a conversation. */
    private fun FakeHome.open(name: String, home: String = "") = file("$home.gemini/antigravity-cli/$name", "")
    private fun FakeHome.db() = open("conversations/$id.db")

    private fun terminal(pid: Long, name: String = "agy") = """{"address":"t5","state":"live","pid":$pid,"foreground":{"name":"$name","pid":$pid},"status":{"app":"antigravity","state":"idle"}}"""
    private fun FakeHome.page(known: String? = null, start: Long = -1, end: Long = -1) = AgyTranscript.parse(run(AgyTranscript.page("t5", known, start, end)).single())!!
    private fun sideBySide(cases: MutableList<() -> Unit>.() -> Unit) = buildList(cases).parallelStream().forEach { it() }
    private fun user(text: String, step: Int = 0) = """{"step_index":$step,"type":"USER_INPUT","content":${JsonPrimitive("<USER_REQUEST>\n$text\n</USER_REQUEST>\n<ADDITIONAL_METADATA>\nThe time is 05:39.\n</ADDITIONAL_METADATA>")}}"""

    /** What the phone gets of each line of a record: one row or several, in this order. */
    private fun rows(lines: List<String>): List<List<String>> {
        val home = FakeHome()
        home.talk(*lines.toTypedArray())
        return home.holding(listOf(home.db())) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            val rows = json.parseToJsonElement(home.run(AgyTranscript.page("t5", null, -1)).single()).jsonObject.getValue("rows").jsonArray.map { it.jsonObject }.groupBy { it.getValue("offset").jsonPrimitive.long }
            for (each in rows.values) assertEquals(each.indices.map { "$it" }, each.map { it["part"].toString() })
            var at = 0L
            lines.map { line -> rows[at].orEmpty().map { JsonObject(it - "offset" - "part").toString() }.also { at += line.encodeToByteArray().size + 1 } }
                .also { assertEquals(rows.values.sumOf { it.size }, it.sumOf { each -> each.size }) }
        }
    }

    @Test
    fun `every kind of line in a record - what the phone gets of it, and nothing of all others`() {
        if (!FakeHome.available) return
        val at = "\"at\":\"2026-12-23T05:39:00Z\""
        val by = "\"model\":\"gemini-4-neon-medium\",\"effort\":\"medium\",\"tokens\":175,$at"
        fun line(step: Int?, type: String, more: String) = """{${step?.let { "\"step_index\":$it," }.orEmpty()}"source":"MODEL","type":"$type","status":"DONE","created_at":"2026-12-23T05:39:00Z",$more}"""
        fun plan(step: Int?, more: String) = line(step, "PLANNER_RESPONSE", """"model":"gemini-4-neon-medium","input_tokens":100,"cache_read_tokens":50,"output_tokens":25,$more""")
        fun tool(args: String, text: String) = plan(7, """"tool_calls":[{"name":"run_command","args":$args}]""") to listOf("""{"kind":"tool","id":"7:0","name":"run_command","text":${JsonPrimitive(text)},$by}""")
        val cases = listOf(
            line(0, "USER_INPUT", """"content":"<USER_REQUEST>\nHello\n\nthere\n</USER_REQUEST>\n<ADDITIONAL_METADATA>\nThe time is 05:39.\n</ADDITIONAL_METADATA>"""") to listOf("""{"kind":"user","id":"0","text":"Hello\n\nthere",$at}"""),
            // Without the marks around it, what is known not to be the person's goes.
            line(1, "USER_INPUT", """"content":"Hello <ADDITIONAL_METADATA>05:39</ADDITIONAL_METADATA>\n<USER_SETTINGS_CHANGE>model</USER_SETTINGS_CHANGE>"""") to listOf("""{"kind":"user","id":"1","text":"Hello",$at}"""),
            line(2, "USER_INPUT", """"content":["Hello"]""") to emptyList(),
            line(3, "USER_INPUT", """"content":"<USER_REQUEST>\n</USER_REQUEST>","media":[{"mime_type":"image/png","uri":"/h/a.png"},{"mime_type":"image/png"},"x",{"mime_type":"application/pdf","uri":"/h/b.pdf"}]""") to
                listOf("""{"kind":"user","id":"3","text":"",$at,"pictures":["/h/a.png"]}"""),
            plan(4, """"thinking":" Look first. ","tool_calls":[{"name":"view_file","args":{"Path":"/home/user/demo/notes.txt"}},"x",{"args":{"Query":"\"todo\""}}],"content":"Looking."""") to listOf(
                """{"kind":"thinking","id":"4","text":"Look first.",$by}""", """{"kind":"tool","id":"4:0","name":"view_file","text":"/home/user/demo/notes.txt",$by}""",
                """{"kind":"tool","id":"4:2","name":"tool","text":"todo",$by}""", """{"kind":"assistant","id":"4","text":"Looking.",$by}""",
            ),
            // Nothing to show but how full it is, and by which model.
            plan(5, """"thinking":" ","content":"  """") to listOf("""{"kind":"settings","id":"5",$by}"""),
            line(6, "PLANNER_RESPONSE", """"content":"No model named."""") to listOf("""{"kind":"assistant","id":"6","text":"No model named.","model":null,"effort":null,"tokens":null,$at}"""),
            line(6, "PLANNER_RESPONSE", """"model":"claude-opus-5-5","content":"x"""") to listOf("""{"kind":"assistant","id":"6","text":"x","model":"claude-opus-5-5","effort":null,"tokens":null,$at}"""),
            line(6, "PLANNER_RESPONSE", """"content":null""") to emptyList(),
            // What a tool was given: the first of the names known, else all that is short enough to say.
            tool("""{"Cwd":"/home/user/demo","CommandLine":"\"go test ./...\""}""", "go test ./..."),
            tool("""{"CommandLine":" ","toolSummary":"Waiting"}""", "Waiting"),
            tool("""{"Lines":12,"Whole":true,"Name":"\"a\"","List":[1]}""", "Lines=12 Whole=True Name=a"),
            tool("\"as a text\"", "as a text"), tool("[1]", ""), tool("null", ""),
            plan(null, """"tool_calls":[{"name":"a","args":"b"}]""") to listOf("""{"kind":"tool","id":"t:0","name":"a","text":"b",$by}"""),
            line(8, "GENERIC", """"content":" nothing to commit\n","exit_code":0""") to listOf("""{"kind":"result","id":"8","text":"nothing to commit","error":false,$at}"""),
            line(9, "GENERIC", """"content":"boom","exit_code":1""") to listOf("""{"kind":"result","id":"9","text":"boom","error":true,$at}"""),
            line(null, "GENERIC", """"content":"no code"""") to listOf("""{"kind":"result","id":null,"text":"no code","error":false,$at}"""),
            // Odd: a command that failed without a word shows nothing of that.
            line(9, "GENERIC", """"content":"","exit_code":1""") to emptyList(),
            // A tool that failed on its own has no exit code, but a word for it.
            line(9, "GENERIC", """"content":"file does not exist","error":"file does not exist"""").replace("DONE", "ERROR") to listOf("""{"kind":"result","id":"9","text":"file does not exist","error":true,$at}"""),
            // No answer from the model.
            line(10, "ERROR_MESSAGE", """"content":"","error":" You have no quota left. It resets in 2h. """") to listOf("""{"kind":"failed","id":"10","text":"You have no quota left. It resets in 2h.",$at}"""),
            line(10, "ERROR_MESSAGE", """"content":"The model is overloaded."""") to listOf("""{"kind":"failed","id":"10","text":"The model is overloaded.",$at}"""),
            line(10, "ERROR_MESSAGE", """"error":{"code":3,"message":"No network"}""") to listOf("""{"kind":"failed","id":"10","text":"No network",$at}"""),
            line(10, "ERROR_MESSAGE", """"error":{"code":3}""") to emptyList(),
            // Kinds it does not know are left out without a word.
            line(10, "CHECKPOINT", """"content":"Before the change."""") to emptyList(),
            """{"content":"no type"}""" to emptyList(), "not json" to emptyList(), "[1]" to emptyList(),
            user("again", 11) to listOf("""{"kind":"user","id":"11","text":"again","at":null}"""),
        )
        fun told(rows: List<List<String>>) = rows.zip(cases) { row, (line, _) -> "$row  <-  ${line.take(200)}" }.joinToString("\n")
        assertEquals(told(cases.map { it.second }), told(rows(cases.map { it.first })))
        // Nothing marks a text that was cut.
        fun long(letter: String) = letter.repeat(20_100)
        val cut = rows(listOf(plan(1, """"thinking":"${long("a")}","tool_calls":[{"name":"n","args":{"Path":"${long("b")}"}},{"name":"n","args":{"k":"${long("c")}"}},{"name":"n","args":"${long("d")}"}],"content":"${long("e")}""""), line(2, "GENERIC", """"content":"${long("f")}""""), user(long("g"))))
        assertEquals(listOf(4_000, 1_500, 1_500, 1_500, 20_000, 1_500, 20_000), cut.flatten().map { json.parseToJsonElement(it).jsonObject.getValue("text").jsonPrimitive.content.length })
    }

    @Test
    fun `pages - the newest first, older ones back to the beginning, then what is added - every line once, past one longer than a page`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val file = home.talk(*(1..300).map { user("message $it " + "말 ".repeat(if (it == 150) 150_000 else 500), it) }.toTypedArray())
        home.holding(listOf(home.db())) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            val newest = home.page()
            assertEquals(listOf("ready", id, true, file.length()), listOf(newest.state, newest.id, newest.reset, newest.to))
            val seen = newest.rows.map { it.offset }.toMutableList()
            var from = newest.from
            assertEquals(from, seen.first(), "it begins with a whole line")
            var pages = 1
            while (from > 0) {
                val older = home.page(id, -1, from)
                assertEquals(Triple("ready", id, false), Triple(older.state, older.id, older.reset))
                assertTrue(older.from < from, "$older")
                seen.addAll(0, older.rows.map { it.offset })
                from = older.from
                check(++pages < 50) { "no progress" }
            }
            assertEquals(file.readText().dropLast(1).split("\n").runningFold(0L) { at, line -> at + line.encodeToByteArray().size + 1 }.dropLast(1), seen)
            assertTrue(pages > 5, "$pages")

            file.appendText(user("one more", 301) + "\n")
            assertEquals(AgyTranscript.Page("ready", id, from = newest.to, to = file.length(), rows = listOf(AgyTranscript.Row(newest.to, 0, "user", "301", text = "one more"))), home.page(id, newest.to))
            assertEquals(AgyTranscript.Page("ready", id, from = file.length(), to = file.length()), home.page(id, file.length()), "nothing new")
            val behind = home.page(id, 0)
            assertTrue(behind.to < 262_144 + 3_000 && !behind.reset, "${behind.to}")
            assertEquals(behind.to, home.page(id, behind.to).rows.first().offset)
        }
        val wide = FakeHome().apply { talk(user("z".repeat(700_000))) }
        wide.holding(listOf(wide.db())) { pid ->
            wide.recordingHc(mapOf("get" to terminal(pid)))
            assertEquals(AgyTranscript.Page("ready", id, from = 337_856, to = 600_000), wide.page(id, -1, 600_000), "inside one line: no rows, and where to go on")
        }
    }

    @Test
    fun `another conversation in front, or a record shorter than what the phone has - it starts over, and half a line waits`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val file = home.talk(user("hello"))
        home.holding(listOf(home.db())) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            for ((known, start) in listOf(null to 0L, other to 0L, id to file.length() + 1)) {
                val page = home.page(known, start)
                assertEquals(listOf(id, 0L, true, 1), listOf(page.id, page.from, page.reset, page.rows.size), "$known $start")
            }
            val page = home.page(other, -1, 20)
            assertEquals(listOf(id, 0L, file.length(), false, 1), listOf(page.id, page.from, page.to, page.reset, page.rows.size))
            val (whole, next) = file.length() to user("more", 1)
            file.appendText(next.take(30))
            assertEquals(AgyTranscript.Page("ready", id, from = whole, to = whole), home.page(id, whole))
            file.appendText(next.drop(30) + "\n")
            assertEquals(listOf("more"), home.page(id, whole).rows.map { it.text })
        }
    }

    @Test
    fun `the conversation in front is the one Antigravity has open, by its database or its lock - of two the one that the phone knows`() {
        if (!FakeHome.available) return
        val names = listOf("conversations/$id.db", "conversations/$id.db-wal", "conversations/$id.db-shm", "presence/$id.lock")
        val begun = "01234567-89ab-4cde-8f01-bbbbbbbbbbbb"
        val cases = names.map { listOf(it) to id } + listOf(
            names to id, (names + "conversations/$other.txt" + "logs/$other.db") to id, listOf("presence/$other.lock") to other,
            listOf("conversations/$begun.db") to null, emptyList<String>() to null, // nothing said in it yet, and none open
        )
        sideBySide {
            for ((open, found) in cases) add {
                val home = FakeHome().apply { talk(user("hello")); talk(user("hello"), id = other) }
                home.holding(open.map { home.open(it) }) { pid ->
                    home.recordingHc(mapOf("get" to terminal(pid)))
                    assertEquals((if (found == null) "empty" else "ready") to found, home.page().let { it.state to it.id }, "$open")
                }
            }
            // A second one is open, a helper's for one: what the phone shows goes on. Where it shows neither, nobody can tell, and it keeps that.
            add {
                val home = FakeHome().apply { talk(user("hello")); talk(user("a helper's"), id = other) }
                home.holding((names + "conversations/$other.db").map { home.open(it) }) { pid ->
                    home.recordingHc(mapOf("get" to terminal(pid)))
                    assertEquals(listOf("ready" to id, "ready" to other, "unavailable" to null, "unavailable" to null), listOf(id, other, null, begun).map { known -> home.page(known).let { it.state to it.id } })
                }
            }
            // Its home is the process's own, not the one of whoever asks.
            add {
                val home = FakeHome().apply { talk(user("not this")); talk(user("hello"), home = "work/") }
                home.holding(listOf(home.open("conversations/$id.db", home = "work/")), mapOf("HOME" to "${home.dir}/work")) { pid ->
                    home.recordingHc(mapOf("get" to terminal(pid)))
                    assertEquals(listOf("hello"), home.page().rows.map { it.text })
                }
                home.holding(listOf(home.open("conversations/$id.db", home = "work/"))) { pid ->
                    home.recordingHc(mapOf("get" to terminal(pid)))
                    assertEquals("empty", home.page().state, "one of another home's")
                }
            }
            // Another program in front. One that hc cannot name is no reason to take the conversation away.
            add {
                val home = FakeHome().apply { talk(user("hello")) }
                home.holding(listOf(home.db())) { pid ->
                    for ((get, state) in listOf(terminal(pid, name = "bash") to "empty", """{"state":"finished"}""" to "empty", """{"state":"live","pid":$pid}""" to "unavailable", "{}" to "unavailable")) {
                        home.recordingHc(mapOf("get" to get))
                        assertEquals(AgyTranscript.Page(state), home.page(), get)
                    }
                }
            }
        }
    }

    /** Antigravity's own program: says what agy.json in its home has, and notes how it was asked. */
    private val program = """
        #!/usr/bin/env python3
        import json, os, sys
        with open(os.path.expanduser("~/asked.jsonl"), "a") as note:
            note.write(json.dumps({"argv": sys.argv[1:], "cwd": os.getcwd(), "ssh": [name for name in ("SSH_CLIENT", "SSH_CONNECTION", "SSH_TTY") if name in os.environ]}) + "\n")
        said = json.load(open(os.path.expanduser("~/agy.json")))
        sys.stdout.write(said["out"])
        sys.stderr.write(said["err"])
        sys.exit(said["code"])
    """.trimIndent() + "\n"
    private fun FakeHome.agy(out: String, code: Int = 0, err: String = "", home: String = "") = file("${home}agy.json", """{"out":${JsonPrimitive(out)},"err":${JsonPrimitive(err)},"code":$code}""")
    private val FakeHome.asked get() = File(dir, "asked.jsonl").takeIf { it.exists() }?.readLines().orEmpty()
    private fun FakeHome.usage(vararg terminals: String) = AgyTranscript.parseAccountUsage(run(AgyTranscript.accountUsage(terminals.toList())).single())!!
    private fun groups(vararg buckets: String, name: String = "\"Gemini Models\"") = """{"status":"SUCCESS","command":{"name":"usage","data":{"groups":[{"name":$name,"buckets":[${buckets.joinToString(",")}]}]}}}"""
    private fun bucket(left: String, reset: String? = null) = """{"id":"gemini-5h","name":"Five Hour Limit Remaining","window":"5h","remaining_fraction":$left${reset?.let { ",\"reset_time\":\"$it\"" }.orEmpty()}}"""
    private fun ready(vararg buckets: Bucket) = AccountQuota("ready", listOf(QuotaGroup("Gemini Models", buckets.toList())))
    private fun hours(used: Double, resets: Long? = null) = Bucket("gemini-5h", "Five Hour Limit Remaining", "5h", used, resets)

    @Test
    fun `how much room is left - as it notes it beside its record, and nothing where it notes nothing that can be read`() {
        if (!FakeHome.available) return
        // The numbers of an answer lie three messages deep: field 1 used, field 4 the most. Before them stands what the phone does not want.
        fun noted(vararg rows: String) = """python3 - <<'E'
import sqlite3, os
def num(v):
    out = b""
    while True:
        v, low = v >> 7, v & 127
        out += bytes([low | (128 if v else 0)])
        if not v: return out
msg = lambda n, body: num(n << 3 | 2) + num(len(body)) + body
def answer(used, most): return msg(3, b"words" * 90000) + msg(1, num(2 << 3) + num(7) + msg(9, num(5 << 3 | 5) + b"1234" + msg(10, num(1 << 3) + num(used) + num(4 << 3) + num(most))))
os.makedirs(os.path.expanduser("~/.gemini/antigravity-cli/conversations"), exist_ok=True)
db = sqlite3.connect(os.path.expanduser("~/.gemini/antigravity-cli/conversations/$id.db"))
db.execute("PRAGMA journal_mode=WAL"); db.execute("CREATE TABLE gen_metadata (idx integer, data blob, size integer NOT NULL DEFAULT 0, PRIMARY KEY (idx))")
for n, row in enumerate([${rows.joinToString()}]): db.execute("INSERT INTO gen_metadata (idx, data) VALUES (?, ?)", (n, row))
db.commit()
E"""
        val cases = listOf(
            listOf("answer(20000, 512000)", "answer(302594, 512000)") to 41, listOf("answer(600000, 512000)") to 0,
            listOf("answer(218766, 512000)", "b''") to 57, // one that has only begun
            listOf("answer(218766, 512000)", "b'no such thing'") to null, listOf("answer(100, 5)") to null, listOf("b''", "None", "'text'", "b'\\xff' * 30") to null, emptyList<String>() to null,
        )
        sideBySide {
            for ((rows, left) in cases) add {
                val home = FakeHome().apply { talk(user("hello")); run(noted(*rows.toTypedArray())) }
                home.holding(listOf(java.io.File(home.dir, ".gemini/antigravity-cli/conversations/$id.db"))) { pid ->
                    home.recordingHc(mapOf("get" to terminal(pid)))
                    val (newest, older) = home.page() to home.page(id, -1, 5)
                    assertEquals(listOf("ready", left, null), listOf(newest.state, newest.left, older.left), "$rows")
                    assertEquals(1, newest.rows.size)
                }
            }
        }
    }

    @Test
    fun `the quota of an account - what Antigravity's own program says, and what each answer comes to`() {
        if (!FakeHome.available) return
        val (retry, unsupported, out) = listOf("retry", "unsupported", "unauthenticated").map { AccountQuota(it) }
        data class Says(val out: String, val expected: AccountQuota, val code: Int = 0, val err: String = "")
        val plain = groups(bucket("0.96", "2026-12-23T22:00:00Z"))
        val quarter = hours(4.0, 1798063200)
        val cases = listOf(
            Says(plain, ready(quarter)),
            Says("\r⠋ Fetching usage...\r\u001b[2KI1223 log\n$plain\n", ready(quarter)),
            // On several lines, behind something else.
            Says("log\n" + plain.replace("[{\"name\"", "[\n{\"name\""), ready(quarter)),
            Says(groups(bucket("0.96", "2026-12-23T22:00:00"), bucket("1.0"), bucket("0.5", "soon"), bucket("-1"), bucket("7")), ready(quarter, hours(0.0), hours(50.0), hours(100.0), hours(0.0))),
            Says(groups("""{"window":"weekly","remaining_fraction":0.123456}"""), ready(Bucket("weekly", "weekly", "weekly", 87.65))),
            // One that says too little is left out, and a group without any with it.
            Says(groups("""{"window":"5h"}""", """{"remaining_fraction":1}""", "7", bucket("0.96", "2026-12-23T22:00:00Z")), ready(quarter)),
            Says(groups("""{"window":"5h"}"""), unsupported),
            Says(groups(bucket("1"), name = "7"), unsupported),
            Says("""{"status":"SUCCESS","command":null}""", unsupported),
            Says("""{"status":"ERROR"}""", retry),
            Says("{\"status\":}", retry), Says("no json", retry), Says("", retry),
            Says("", out, code = 1, err = "Error: Please SIGN IN first"), Says("not logged in", out, code = 1), Says("", out, code = 2, err = "Unauthorized"), Says("", out, code = 1, err = "status 401"),
            Says("", unsupported, code = 1, err = "unknown command \"usage\""), Says("", unsupported, code = 1, err = "unknown flag: --json"),
            Says(plain, retry, code = 1),
        )
        sideBySide {
            for (case in cases) add {
                val home = FakeHome().apply { program("agy", program); agy(case.out, case.code, case.err) }
                val batch = home.usage()
                assertEquals(AgyTranscript.AccountUsageBatch(batch.defaultProfile, mapOf(batch.defaultProfile to case.expected)), batch, "$case")
                assertEquals(listOf("""{"argv": ["usage", "--json"], "cwd": "${home.dir}", "ssh": []}"""), home.asked)
            }
            add { assertEquals(listOf(AccountQuota("missing")), FakeHome().usage().profiles.values.toList(), "no Antigravity on this machine") }
            add { assertEquals(listOf(retry), FakeHome().apply { program("agy", "#!/nowhere\n") }.usage().profiles.values.toList(), "one that cannot be started") }
        }
    }

    @Test
    fun `each session's account - the default one asked once for all, another home's with its own program`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply {
            program("agy", program); agy(groups(bucket("0.9")))
            // What the process in front was started from is asked for its account (here python3, which then runs this file).
            file("usage", program); agy(groups(bucket("0.5")), home = "work/")
        }
        home.holding(emptyList()) { pid -> home.holding(emptyList(), mapOf("HOME" to "${home.dir}/work")) { there -> home.holding(emptyList(), mapOf("GEMINI_API_KEY" to "k")) { key ->
            val gets = listOf(terminal(pid), terminal(there), terminal(pid), terminal(pid, name = "bash"), "{}", terminal(key))
            home.recordingHc(mapOf("get" to gets.first()), later = mapOf("get" to gets.drop(1)))
            val batch = home.usage("t1", "t2", "t3", "t4", "t5", "t6")
            assertEquals(setOf("t1", "t2", "t3", "t6"), batch.terminals.keys)
            assertEquals(listOf(true, false, true, false), listOf("t1", "t2", "t3", "t6").map { batch.terminals[it] == batch.defaultProfile })
            assertEquals(listOf(ready(hours(10.0)), ready(hours(50.0)), ready(hours(10.0))), listOf("t1", "t2", "t6").map { batch.profiles.getValue(batch.terminals.getValue(it)) })
            assertEquals(3 to 2, batch.profiles.size to home.asked.size)
            assertEquals(1, File(home.dir, "work/asked.jsonl").readLines().size)
            // Without an Antigravity where programs are looked for, the one that runs is asked for the default account too.
            File(home.dir, ".local/bin/agy").delete()
            home.hc(terminal(pid))
            assertEquals(listOf(ready(hours(10.0))), home.usage("t1").profiles.values.toList())
        } } }
    }

    @Test
    fun `asked over ssh it still answers as at home - for the models and for the quota (D236)`() {
        if (!FakeHome.available) return
        val ssh = "SSH_CONNECTION='192.0.2.1 1 192.0.2.2 22' SSH_CLIENT='192.0.2.1 1 22' SSH_TTY=/dev/pts/9 "
        val home = FakeHome().apply { program("agy", program); agy("gemini-4-neon-medium\tGemini 4 Neon (Medium)\ngemini-4-neon-medium\ttwice\nError: x\tnot this\nno label\n") }
        assertEquals("""[{"id":"gemini-4-neon-medium","label":"Gemini 4 Neon (Medium)"}]""", home.run(ssh + AgyTranscript.models()).single())
        home.agy(groups(bucket("1")))
        home.run(ssh + AgyTranscript.accountUsage(emptyList()))
        assertEquals(listOf("models" to "[]", "usage" to "[]"), home.asked.map { json.parseToJsonElement(it).jsonObject.let { q -> q.getValue("argv").jsonArray.first().jsonPrimitive.content to q["ssh"].toString() } })
        // No list where it fails, is not there or cannot be started.
        home.agy("gemini-4-neon-medium\tGemini 4 Neon (Medium)", code = 1)
        assertEquals("[]", home.run(AgyTranscript.models()).single())
        assertEquals("[]", FakeHome().run(AgyTranscript.models()).single())
        assertEquals("[]", FakeHome().apply { program("agy", "#!/nowhere\n") }.run(AgyTranscript.models()).single())
    }
}
