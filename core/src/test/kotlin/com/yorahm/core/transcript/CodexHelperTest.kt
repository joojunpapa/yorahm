package com.yorahm.core.transcript

import com.yorahm.core.transcript.CodexTranscript.AccountQuota
import com.yorahm.core.transcript.CodexTranscript.Limit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * codex.py as the app runs it: real python3, a fake hc, a process that holds its record open. This is what it does, also
 * where that is odd (a comment says so): written down before the helpers came to share their code, which nobody was to notice.
 */
class CodexHelperTest {
    private val id = "01234567-89ab-7cde-8f01-23456789abcd"
    private val other = "01234567-89ab-7cde-8f01-aaaaaaaaaaaa"
    private val json = Json

    private fun meta(id: String = this.id, more: String = "", source: String = "\"cli\"", from: String = "\"user\"") =
        """{"timestamp":"2026-12-23T05:38:04.484Z","type":"session_meta","payload":{"id":"$id","cwd":"/home/user/demo","source":$source,"thread_source":$from$more}}"""
    private fun line(type: String, payload: String) = """{"timestamp":"2026-12-23T05:39:00.202Z","type":"$type","payload":$payload}"""
    private fun event(payload: String) = line("event_msg", payload)
    private fun item(payload: String) = line("response_item", payload)
    private fun user(text: String) = item("""{"type":"message","role":"user","id":"m","content":[{"type":"input_text","text":${JsonPrimitive(text)}}]}""")
    private fun limits(used: Double, at: String = "2026-12-23T05:39:00.202Z") =
        """{"timestamp":"$at","type":"event_msg","payload":{"type":"token_count","info":null,"rate_limits":{"limit_id":"codex","primary":{"used_percent":$used,"window_minutes":300,"resets_at":1798010000},"secondary":null}}}"""

    private fun FakeHome.record(vararg lines: String, id: String = this@CodexHelperTest.id, home: String = ".codex", folder: String = "sessions/2026/12/23", name: String = "rollout-2026-12-23T05-38-04-$id.jsonl") =
        file("$home/$folder/$name", lines.joinToString("") { it + "\n" })

    /** hc's record of the terminal in which the process [pid] runs. */
    private fun terminal(pid: Long, name: String = "codex", argv: List<String> = listOf("codex"), labels: String = "{}", state: String = "idle") =
        """{"address":"t5","state":"live","pid":$pid,"foreground":{"name":"$name","pid":$pid,"argv":${JsonArray(argv.map(::JsonPrimitive))}},"status":{"app":"codex","state":"$state"},"labels":$labels}"""
    private fun FakeHome.page(known: String? = null, start: Long = -1, end: Long = -1) = CodexTranscript.parse(run(CodexTranscript.page("t5", known, start, end)).single())!!
    private val FakeHome.argvs get() = hcCalls.map { call -> json.parseToJsonElement(call).jsonArray.map { it.jsonPrimitive.content } }
    private fun sideBySide(cases: MutableList<() -> Unit>.() -> Unit) = buildList(cases).parallelStream().forEach { it() }

    /** What the phone gets of each line of a record, null where it gets nothing. */
    private fun rows(meta: String, lines: List<String>): List<String?> {
        val home = FakeHome()
        return home.holding(listOf(home.record(meta, *lines.toTypedArray()))) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            val rows = json.parseToJsonElement(home.run(CodexTranscript.page("t5", null, -1)).single()).jsonObject.getValue("rows").jsonArray.associate { row ->
                row.jsonObject.getValue("offset").jsonPrimitive.long to JsonObject(row.jsonObject - "offset").toString()
            }
            var at = meta.encodeToByteArray().size + 1L
            lines.map { line -> rows[at].also { at += line.encodeToByteArray().size + 1 } }.also { assertEquals(rows.size, it.count { row -> row != null }, "no row that begins elsewhere") }
        }
    }

    /** Each line of a record with what comes of it. Where that differs the lines show beside their rows. */
    private fun told(meta: String, vararg expected: Pair<String, String?>) {
        val lines = expected.map { it.first }
        fun beside(rows: List<String?>) = rows.zip(lines) { row, line -> "$row  <-  ${line.take(150)}" }.joinToString("\n")
        assertEquals(beside(expected.map { it.second }), beside(rows(meta, lines)))
    }

    @Test
    fun `every kind of line in a record - what the phone gets of it, and nothing of all others`() {
        if (!FakeHome.available) return
        told(
            meta(),
            line("turn_context", """{"cwd":"/home/user/demo","model":"gpt-6.3-astra","effort":"high"}""") to """{"kind":"settings","model":"gpt-6.3-astra","effort":"high"}""",
            // Without an effort of its own the talk goes by its model's: nothing tells which that is.
            line("turn_context", """{"cwd":"/home/user/demo","model":"gpt-6.3-astra"}""") to """{"kind":"settings","model":"gpt-6.3-astra","effort":null}""",
            event("""{"type":"thread_settings_applied","thread_settings":{"model":"gpt-6.3-astra","reasoning_effort":"low","collaboration_mode":{"mode":"default","settings":{"model":"gpt-6.3","reasoning_effort":"medium"}}}}""") to
                """{"kind":"settings","model":"gpt-6.3-astra","effort":"medium"}""",
            event("""{"type":"thread_settings_applied","thread_settings":{"collaboration_mode":{"settings":{"model":"gpt-6.3"}}}}""") to """{"kind":"settings","model":"gpt-6.3","effort":null}""",
            user("hello there") to """{"kind":"user","id":"m","text":"hello there"}""",
            item("""{"type":"message","role":"developer","content":[{"type":"input_text","text":"rules"}]}""") to null,
            item("""{"type":"reasoning","id":"r","summary":[{"type":"summary_text","text":"Compare both."},{"type":"summary_text","text":"Then tell."}],"encrypted_content":"xx"}""") to """{"kind":"thinking","text":"Compare both.\nThen tell."}""",
            item("""{"type":"function_call","id":"fc","name":"exec_command","arguments":"{\"cmd\":\"ls\"}","call_id":"call_1"}""") to """{"kind":"tool","id":"call_1","name":"exec_command","text":"ls"}""",
            item("""{"type":"function_call","id":"fc","name":"wait","arguments":"{\"cell_id\":\"7\"}","call_id":"call_0"}""") to """{"kind":"tool","id":"call_0","name":"wait","text":"{\"cell_id\":\"7\"}"}""",
            item("""{"type":"function_call_output","call_id":"call_1","output":"notes.txt"}""") to """{"kind":"result","id":"call_1","text":"notes.txt"}""",
            item("""{"type":"custom_tool_call","call_id":"call_2","name":"exec","input":"text(1)"}""") to """{"kind":"tool","id":"call_2","name":"exec","text":"text(1)"}""",
            item("""{"type":"custom_tool_call_output","call_id":"call_2","output":[{"type":"input_text","text":"Script completed"},{"type":"input_image","image_url":"data:"},{"type":"input_text","text":"1"}]}""") to
                """{"kind":"result","id":"call_2","text":"Script completed\n1"}""",
            item("""{"type":"message","role":"assistant","id":"a","content":[{"type":"output_text","text":"One file."}]}""") to """{"kind":"assistant","id":"a","text":"One file."}""",
            event("""{"type":"token_count","info":{"total_token_usage":{"total_tokens":9000},"last_token_usage":{"total_tokens":1200},"model_context_window":258400},"rate_limits":{"primary":{"used_percent":31.5,"window_minutes":300,"resets_at":1798010000},"secondary":{"used_percent":4,"window_minutes":null,"resets_at":1798400000}}}""") to
                """{"kind":"usage","tokens":1200,"window":258400,"at":"2026-12-23T05:39:00.202Z","limits":[{"used_percent":31.5,"window_minutes":300,"resets_at":1798010000},{"used_percent":4,"resets_at":1798400000}]}""",
            limits(18.0) to """{"kind":"usage","tokens":null,"window":null,"at":"2026-12-23T05:39:00.202Z","limits":[{"used_percent":18.0,"window_minutes":300,"resets_at":1798010000}]}""",
            event("""{"type":"task_complete","turn_id":"t","duration_ms":5900}""") to """{"kind":"took","ms":5900,"at":"2026-12-23T05:39:00.202Z"}""",
            event("""{"type":"task_complete","turn_id":"t"}""") to null,
            event("""{"type":"turn_aborted","reason":"interrupted"}""") to """{"kind":"interrupted"}""",
            line("compacted", """{"message":""}""") to """{"kind":"compacted"}""",
            // Kinds it does not know are left out without a word: the phone cannot say that something is missing, as it does for Claude Code.
            event("""{"type":"agent_message","message":"the same once more"}""") to null,
            event("""{"type":"item_completed","item":{"type":"AgentMessage","id":"i","content":[{"type":"Text","text":"One file."}]}}""") to null,
            item("""{"type":"web_search_call","id":"ws","action":{"type":"search","query":"weather"}}""") to null,
            line("inter_agent_communication_metadata", """{"trigger_turn":true}""") to null,
        )
        // A tool's text ends after 1500 letters, a person's after 20000, and nothing marks that.
        val long = rows(meta(), listOf(item("""{"type":"function_call","name":"exec_command","arguments":"${"x".repeat(1600)}","call_id":"c"}"""), user("y".repeat(20100)), item("""{"type":"message","role":"assistant","content":[{"type":"output_text","text":"${"z".repeat(20100)}"}]}""")))
        assertEquals(listOf(1500 to 'x', 20000 to 'y', 20000 to 'z'), long.map { row -> json.parseToJsonElement(row!!).jsonObject.getValue("text").jsonPrimitive.content.let { it.length to it.last() } })
    }

    @Test
    fun `a paginated record - its finished items, and nothing of the raw ones beside them`() {
        if (!FakeHome.available) return
        fun done(item: String) = event("""{"type":"item_completed","thread_id":"$id","turn_id":"t","item":$item}""")
        told(
            meta(more = ""","history_mode":"paginated""""),
            done("""{"type":"UserMessage","id":"1","content":[{"type":"local_image","path":"/tmp/codex-clipboard-A.jpg"},{"type":"text","text":"this one","text_elements":[]}]}""") to
                """{"kind":"user","id":"1","text":"this one","pictures":["/tmp/codex-clipboard-A.jpg"]}""",
            done("""{"type":"AgentMessage","id":"2","content":[{"type":"Text","text":"A picture."}]}""") to """{"kind":"assistant","id":"2","text":"A picture."}""",
            done("""{"type":"Reasoning","id":"3","summary_text":["Compare both."],"raw_content":[]}""") to """{"kind":"thinking","text":"Compare both."}""",
            // A command is a list there: until 2026-12-24 it came as one word a line, and the two that the phone shows were the shell's.
            done("""{"type":"CommandExecution","id":"4","command":["/bin/bash","-lc","ls"],"cwd":"/home/user/demo","status":"completed","aggregated_output":"notes.txt\n","exit_code":0}""") to
                """{"kind":"tool","id":"4","name":"Bash","text":"ls","result":"notes.txt\n","error":false}""",
            done("""{"type":"CommandExecution","id":"4b","command":["git","commit","-m","two words"],"exit_code":0}""") to
                """{"kind":"tool","id":"4b","name":"Bash","text":"git commit -m 'two words'","result":"","error":false}""",
            done("""{"type":"CommandExecution","id":"5","command":["false"],"status":"failed","exit_code":1}""") to """{"kind":"tool","id":"5","name":"Bash","text":"false","result":"","error":true}""",
            // Refused by the person: it never ran and has no exit code.
            done("""{"type":"CommandExecution","id":"6","command":["false"],"status":"declined"}""") to """{"kind":"tool","id":"6","name":"Bash","text":"false","result":"","error":true}""",
            done("""{"type":"McpToolCall","id":"7","server":"calendar","tool":"create_event","arguments":{"title":"Review"}}""") to """{"kind":"tool","id":"7","name":"create_event","text":"calendar"}""",
            done("""{"type":"WebSearch","id":"8","query":"weather","action":{"type":"search"}}""") to """{"kind":"tool","id":"8","name":"WebSearch","text":"weather"}""",
            done("""{"type":"FileChange","id":"9","changes":{"/home/user/demo/notes.txt":{"type":"delete","content":""},"/home/user/demo/new.txt":{"type":"add","content":"x"}}}""") to
                """{"kind":"tool","id":"9","name":"FileChange","text":"/home/user/demo/notes.txt\n/home/user/demo/new.txt"}""",
            done("""{"type":"Plan","id":"10","text":"1. Look"}""") to null,
            user("this one") to null,
            item("""{"type":"message","role":"assistant","content":[{"type":"output_text","text":"A picture."}]}""") to null,
            // Those come as they do in any other record.
            line("turn_context", """{"model":"gpt-6.3-astra","effort":"high"}""") to """{"kind":"settings","model":"gpt-6.3-astra","effort":"high"}""",
            event("""{"type":"turn_aborted"}""") to """{"kind":"interrupted"}""",
        )
    }

    @Test
    fun `a turn that an error has ended says why, in both forms of the record`() {
        if (!FakeHome.available) return
        val at = "\"at\":\"2026-12-23T05:39:00.202Z\""
        val limit = "You’ve hit your usage limit. Upgrade to Pro (https://chatgpt.com/explore/pro) or try again at 11:33 AM."
        fun complete(error: String, more: String = ""","duration_ms":5900""") = event("""{"type":"task_complete","turn_id":"t","last_agent_message":null,"error":$error$more}""")
        val ends = arrayOf<Pair<String, String?>>(
            complete("""{"message":"$limit","codex_error_info":"usage_limit_exceeded"}""") to """{"kind":"took","ms":5900,$at,"text":"$limit"}""",
            complete("""{"message":"stream disconnected before completion: error sending request","codex_error_info":{"response_stream_disconnected":{"http_status_code":null}}}""", more = "") to
                """{"kind":"took","text":"stream disconnected before completion: error sending request"}""",
            // A request turned down comes with the service's whole answer.
            complete("""{"message":"{\"error\":{\"message\":\"The model does not take pictures.\",\"type\":\"invalid_request_error\"}}","codex_error_info":"bad_request"}""") to
                """{"kind":"took","ms":5900,$at,"text":"The model does not take pictures."}""",
            // In any other form it is told as it came.
            complete("""{"message":"{\"detail\":\"Unsupported\"}"}""") to """{"kind":"took","ms":5900,$at,"text":"{\"detail\":\"Unsupported\"}"}""",
            complete("""{"message":"{\"error\":{\"message\":null}}"}""") to """{"kind":"took","ms":5900,$at,"text":"{\"error\":{\"message\":null}}"}""",
            complete("""{"message":""}""") to """{"kind":"took","ms":5900,$at}""",
            complete("null") to """{"kind":"took","ms":5900,$at}""",
            complete("null", more = "") to null,
            event("""{"type":"turn_aborted","reason":"budget_limited","error":{"message":"budget reached"}}""") to """{"kind":"interrupted","text":"budget reached"}""",
            event("""{"type":"error","message":"$limit","codex_error_info":"usage_limit_exceeded"}""") to """{"kind":"failed","text":"$limit"}""",
        )
        told(meta(), *ends)
        told(meta(more = ""","history_mode":"paginated""""), *ends)
    }

    /** Where each line begins, but the first one's. */
    private fun starts(text: String) = text.dropLast(1).split("\n").runningFold(0L) { at, line -> at + line.encodeToByteArray().size + 1 }.drop(1).dropLast(1)

    @Test
    fun `pages - the newest first, older ones back to the beginning, then what is added - every line once, past one longer than a page`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val lines = (1..300).map { user("message $it " + "말 ".repeat(if (it == 150) 150_000 else 500)) }
        val file = home.record(meta(), *lines.toTypedArray())
        home.holding(listOf(file)) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            val newest = home.page()
            assertEquals(Triple("ready", id, true), Triple(newest.state, newest.id, newest.reset))
            assertEquals(file.length(), newest.to)
            val seen = newest.rows.map { it.offset }.toMutableList()
            var from = newest.from
            assertEquals(from, seen.first(), "it begins with a whole line")
            var pages = 1
            while (from > 0) {
                val older = home.page(id, -1, from)
                assertEquals(Triple("ready", id, false), Triple(older.state, older.id, older.reset))
                assertTrue(older.to - older.from <= 262_144 + 610_000 && older.from < from, "$older")
                seen.addAll(0, older.rows.map { it.offset })
                from = older.from
                check(++pages < 50) { "no progress" }
            }
            assertEquals(starts(file.readText()), seen)
            assertTrue(pages > 5, "$pages")

            // From where the phone stands: what has been added, once.
            val next = user("one more")
            file.appendText("$next\n")
            val added = home.page(id, newest.to)
            assertEquals(CodexTranscript.Page("ready", id, from = newest.to, to = file.length(), rows = listOf(CodexTranscript.Row(newest.to, "user", id = "m", text = "one more"))), added)
            assertEquals(CodexTranscript.Page("ready", id, from = file.length(), to = file.length()), home.page(id, file.length()), "nothing new")
            // Far behind, a page at a time: a long turn does not come in one piece.
            val behind = home.page(id, 0)
            assertTrue(behind.to < 262_144 + 3_000 && !behind.reset, "${behind.to}")
            assertEquals(behind.to, home.page(id, behind.to).rows.first().offset)
        }
    }

    @Test
    fun `a page inside one line longer than it has no rows, and says where to go on`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        home.holding(listOf(home.record(meta(), user("z".repeat(700_000))))) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            assertEquals(CodexTranscript.Page("ready", id, from = 337_856, to = 600_000), home.page(id, -1, 600_000))
        }
    }

    @Test
    fun `another conversation in front, or a record shorter than what the phone has - it starts over`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val file = home.record(meta(), user("hello"))
        home.holding(listOf(file)) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            for ((known, start) in listOf(null to 0L, other to 0L, id to file.length() + 1)) {
                val page = home.page(known, start)
                assertEquals(listOf(id, 0L, true, 1), listOf(page.id, page.from, page.reset, page.rows.size), "$known $start")
            }
            // An older page of the one before: this one's newest comes, with its own id and nothing else to tell.
            val page = home.page(other, -1, 20)
            assertEquals(listOf(id, 0L, file.length(), false, 1), listOf(page.id, page.from, page.to, page.reset, page.rows.size))
        }
    }

    @Test
    fun `half a line waits until it is whole, one that cannot be read is left out without a word`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        val file = home.record(meta(), user("one"), "not json", "[1]", "{\"type\":\"response_item\"}", "{\"type\":\"response_item\",\"payload\":$deep}", user("two"))
        val whole = file.length()
        val next = user("three")
        file.appendText(next.take(30))
        home.holding(listOf(file)) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            val page = home.page()
            assertEquals(listOf("one", "two") to whole, page.rows.map { it.text } to page.to)
            assertEquals(CodexTranscript.Page("ready", id, from = whole, to = whole), home.page(id, whole))
            file.appendText(next.drop(30) + "\n")
            assertEquals(listOf("three"), home.page(id, whole).rows.map { it.text })
        }
    }

    @Test
    fun `the conversation in front is the one talk of a person's that Codex has open, not a helper's, a stray file or one of two`() {
        if (!FakeHome.available) return
        val own: FakeHome.() -> File = { record(meta(), user("hello")) }
        fun beside(meta: String, folder: String = "sessions/2026/12/23", name: String = "rollout-2026-12-23T05-40-00-$other.jsonl"): FakeHome.() -> File = { record(meta, user("not this"), folder = folder, name = name) }
        val helper = beside(meta(other, source = """{"subagent":{"thread_spawn":{"parent_thread_id":"$id"}}}"""))
        val cases: List<Triple<String, List<FakeHome.() -> File>, Pair<String, String?>>> = listOf(
            Triple("alone", listOf(own), "ready" to id),
            Triple("a helper's beside it", listOf(own, helper), "ready" to id),
            Triple("one that no person began", listOf(own, beside(meta(other, from = "\"automation\""))), "ready" to id),
            Triple("one that does not say who began it is a person's", listOf(beside(meta(other, from = "null"))), "ready" to other),
            Triple("outside its sessions", listOf(own, beside(meta(other), folder = "archived_sessions")), "ready" to id),
            Triple("under another name", listOf(own, beside(meta(other), name = "rollout-2026-12-23T05-40-00-$id-copy.jsonl"), beside(meta(other), name = "talk-$other.jsonl")), "ready" to id),
            Triple("without a first line that can be read", listOf(own, beside("{\"type\":")), "ready" to id),
            Triple("two of a person's", listOf(own, beside(meta(other))), "unlinked" to null),
            Triple("only a helper's", listOf(helper), "unlinked" to null),
            Triple("none", emptyList(), "unlinked" to null),
        )
        sideBySide {
            for ((name, files, expected) in cases) add {
                val home = FakeHome()
                home.holding(files.map { home.it() }) { pid ->
                    home.recordingHc(mapOf("get" to terminal(pid)))
                    val page = home.page()
                    assertEquals(expected to false, (page.state to page.id) to page.linked, name)
                    // Started without the shared server it needs no link: there is nothing yet.
                    if (expected.first == "unlinked") {
                        home.recordingHc(mapOf("get" to terminal(pid, argv = listOf("codex", "--no-daemon"))))
                        assertEquals("empty", home.page().state, name)
                    }
                }
            }
            // Another program in front, or none.
            add {
                val home = FakeHome()
                home.holding(listOf(home.own())) { pid ->
                    for (get in listOf(terminal(pid, name = "bash"), """{"state":"finished","pid":$pid}""")) {
                        home.recordingHc(mapOf("get" to get))
                        assertEquals(CodexTranscript.Page("empty"), home.page(), get)
                    }
                    // hc cannot tell who it is, as between two programs or of one that hides: that is no reason to take the conversation away.
                    for (get in listOf("""{"state":"live","pid":$pid,"foreground":null}""", """{"state":"live","pid":$pid}""", """{"state":"live","foreground":{"name":"codex"}}""")) {
                        home.recordingHc(mapOf("get" to get))
                        assertEquals(CodexTranscript.Page("unavailable"), home.page(), get)
                    }
                    // What is no record says nothing of who is there.
                    home.recordingHc(mapOf("get" to "{}"))
                    assertEquals(CodexTranscript.Page("unavailable"), home.page())
                }
            }
        }
    }

    /** The label that links the process [pid], begun at [start], with a conversation. */
    private fun stamp(pid: Long, start: String = FakeHome.startTime(pid)) = "{\"sct.codex-thread\":\"$pid-$start:$id\"}"

    @Test
    fun `a conversation of the shared server - the one it was linked to, for that very process and while its record is there`() {
        if (!FakeHome.available) return
        /** The page of a Codex that has nothing open, linked as [labels] say. */
        fun linked(labels: (pid: Long) -> String, prepare: FakeHome.() -> Unit) = FakeHome().run {
            prepare()
            holding(emptyList()) { pid -> recordingHc(mapOf("get" to terminal(pid, labels = labels(pid)))); page().let { Triple(it.state, it.linked, it.rows.map { row -> row.text }) } }
        }
        val found = Triple("ready", true, listOf("hello"))
        val none = Triple("unlinked", false, emptyList<String>())
        val own: FakeHome.() -> Unit = { record(meta(), user("hello")) }
        val twice: FakeHome.() -> Unit = { own(); record(meta(), user("a copy"), folder = "sessions/2026/12/24") }
        /** Codex's own index of its talks: it says that the record is at [path]. */
        fun FakeHome.index(path: String) = check(ProcessBuilder("python3", "-c", "import sqlite3,sys; d=sqlite3.connect(sys.argv[1]); d.execute('create table threads (id text, rollout_path text)'); d.execute('insert into threads values (?,?)', sys.argv[2:]); d.commit()",
            "$dir/.codex/state_5.sqlite", this@CodexHelperTest.id, path).start().waitFor() == 0)
        sideBySide {
            add { assertEquals(found, linked({ stamp(it) }, own)) }
            add { assertEquals(none, linked({ stamp(it, start = "1") }, own), "the pid is another process's by now") }
            add { assertEquals(none, linked({ stamp(it).replace("\"$it-", "\"1-") }, own), "another Codex was linked at this terminal") }
            add { assertEquals(none, linked({ "{\"sct.codex-thread\":\"$it-${FakeHome.startTime(it)}\"}" }, own), "no conversation named") }
            add { assertEquals(none, linked({ stamp(it) }) { }, "its record is gone") }
            add { assertEquals(none, linked({ stamp(it) }) { record(meta(other), user("hello"), name = "rollout-2026-12-23T05-38-04-$id.jsonl") }, "a record that names another") }
            // Two files of that name: only the index tells which one Codex goes on with. Without it, or where it is wrong, there is none.
            add { assertEquals(none, linked({ stamp(it) }, twice)) }
            add { assertEquals(found, linked({ stamp(it) }) { twice(); index("$dir/.codex/sessions/2026/12/23/rollout-2026-12-23T05-38-04-$id.jsonl") }) }
            add { assertEquals(none, linked({ stamp(it) }) { twice(); index("$dir/.codex/sessions/2026/12/22/gone-$id.jsonl") }) }
            add { assertEquals(found, linked({ stamp(it) }) { own(); index("/tmp/elsewhere-$id.jsonl") }, "the index is wrong, the name is enough") }
            add { assertEquals(found, linked({ stamp(it) }) { own(); file(".codex/state_5.sqlite", "no database") }) }
        }
    }

    // Codex's status page as its own tests have it (0.179), a session's id on the last of its three tabs.
    private fun status(tab: String) = "• Done.\n\n  >_ Session status                                                     v0.179.0\n\n   Overview   Configuration   Session\n\n$tab\n\n  ←/→ tabs · ↑/↓/j/k select · c copy all · u usage settings · esc close"
    private val overview = status("  Model:        GPT-6.3-Astra (reasoning medium, summaries auto)\n  Token usage:  0 total  (0 input + 0 output)")
    private val session = status("  Thread name:         Investigate request status\n  Session:             $id")
    private val idle = "• Done.\n\n› Ask Codex to do anything\n\n  gpt-6.3-astra default · ~/demo\n  ? for shortcuts"

    // The same in 45 columns, as it stood on a real terminal: another foot, and an id in two pieces.
    private fun narrow(tab: String) = "• Done.\n\n  >_ Session status                v0.179.0\n\n   Overview   Configuration   Session\n\n$tab\n\n  ←→  ↑/↓/j/k  c all  esc"
    private val narrowOverview = narrow("  Model:          GPT-6.3-Astra (reasoning\n                  low, summaries auto)\n  Limits:         not available for this\n                  account")
    private val narrowSession = narrow("  Thread name:    Tell me about the tabs of\n                  the page\n  Collaboration mode:  Default\n  Session:\n                  ${id.take(25)}\n                  ${id.drop(25)}")

    /** What came of linking a Codex whose terminal shows the first of [screens], once words are typed there those, and after each further key the next; and what was
     *  typed. [late] = after how many looks. [gets] = hc's record from the second call on. */
    private fun link(vararg screens: String, first: (Long) -> String = { terminal(it) }, gets: (Long) -> List<String> = { listOf(terminal(it, labels = stamp(it))) }, codes: Map<String, Int> = emptyMap(), record: Boolean = true, late: Int = 0,
        written: String = screens.first().replace("Ask Codex to do anything", "/status")): Pair<String, List<String>> {
        val home = FakeHome()
        if (record) listOf(id, other).forEach { home.record(meta(it), user("hello"), id = it) }
        fun read(text: String) = "{\"text\":${JsonPrimitive(text)}}"
        return home.holding(emptyList()) { pid ->
            home.recordingHc(mapOf("get" to first(pid), "read" to read(screens.first())), codes, later = mapOf("get" to gets(pid)),
                afterKeys = mapOf("read" to (listOfNotNull(written.takeIf { it != screens.first() }) + screens.drop(1)).map(::read)), late = late)
            val said = json.parseToJsonElement(home.run(CodexTranscript.link("t5")).single()).jsonObject
            check(said.getValue("ok").jsonPrimitive.content == "${"why" !in said}")
            (said["why"]?.jsonPrimitive?.content ?: "ok") to home.argvs.filter { it[0] in setOf("keys", "label") }.map { it.subList(2, it.size - 1).joinToString(" ") }.map { it.replace("$pid-${FakeHome.startTime(pid)}", "STAMP") }
        }
    }

    @Test
    fun `linking - the status page is opened, the session's id read off it and kept with the process, the page closed again (D201)`() {
        if (!FakeHome.available) return
        val (words, enter) = "/ s t a t u s" to "enter"
        val kept = "sct.codex-thread=STAMP:$id"
        val failed = "codex-link-failed"
        sideBySide {
            // The page begins on its first tab, the id is on another one.
            add { assertEquals("ok" to listOf(words, enter, "right", "right", kept, "esc"), link(idle, overview, overview, session)) }
            add { assertEquals("ok" to listOf(words, enter, kept, "esc"), link(idle, session, late = 2), "it takes a moment to open") }
            add { assertEquals("ok" to listOf(kept, "esc"), link(session), "open already: someone looks at it, and it is closed all the same") }
            add { assertEquals("ok" to listOf(words, enter, "right", "right", kept, "esc"), link(idle, narrowOverview, narrowOverview, narrowSession), "in a narrow terminal") }
            add { assertEquals("ok" to listOf(words, enter, kept, "esc"), link(idle, session, late = 12), "it takes more than a moment") }
            // Someone at the desk has picked a row of it.
            for (picked in listOf(session.replace("  Session:  ", "› Session:  "), narrowSession.replace("  Session:", "› Session:"), narrowSession.replace("  Thread name:", "› Thread name:")))
                add { assertEquals("ok" to listOf(kept, "esc"), link(picked), picked) }
            // In the talk it is a text like any other, whose conversation is another one: what stands under it is the input box, or a later message.
            for (page in listOf(session, narrowSession)) for (sent in listOf("", "› and where is the id?\n\n• At its end.\n\n")) {
                val quoted = page.replace(id.take(25), other.take(25)).replace(id.drop(25), other.drop(25)) + "\n\n" + sent + idle.substringAfter("\n\n")
                add { assertEquals("ok" to listOf(words, enter, kept, "esc"), link(quoted, session), quoted) }
                add { assertEquals(failed to listOf(words, enter), link(quoted, quoted), "it never opens under that") }
            }
            // It never opens: what was typed stays, nothing closes it.
            add { assertEquals(failed to listOf(words, enter), link(idle, idle)) }
            // Its Enter goes to nothing but these words: someone else's stand there, or a question has come.
            for (other in listOf(idle.replace("Ask Codex to do anything", "and /status"), "Enable full access?\n\n  › 1. Yes\n    2. No")) add { assertEquals(failed to listOf(words), link(idle, session, written = other), other) }
            add { assertEquals(failed to listOf("right", "right", "right", "right", "esc"), link(overview), "no id on any tab") }
            add { assertEquals(failed to listOf("esc"), link(session, record = false), "no record of that id") }
            // hc did not keep it.
            add { assertEquals(failed to listOf(kept, "esc"), link(session, gets = { listOf(terminal(it)) })) }
            add { assertEquals(failed to listOf(kept, "esc"), link(session, gets = { listOf(terminal(it)) }, codes = mapOf("label" to 1))) }
            // Codex has ended in the meantime and something else runs there: no key goes to that.
            add { assertEquals(failed to emptyList(), link(session, gets = { listOf(terminal(it, name = "bash")) })) }
            // At work, waiting for an answer, or no Codex at all: nothing is read, nothing typed.
            for (state in listOf("working", "blocked")) add { assertEquals("codex-link-busy" to emptyList(), link(idle, first = { terminal(it, state = state) }), state) }
            add { assertEquals("codex-link-busy" to emptyList(), link(idle, first = { terminal(it, name = "bash") })) }
            add { assertEquals("ok" to listOf(kept, "esc"), link(session, first = { terminal(it, state = "done") })) }
        }
    }

    /**
     * Codex's app-server: it answers from quota.json in its home, a list of what it says to each request of a kind, one after the
     * other, and notes how it was started and what it was asked.
     */
    private val server = """
        #!/usr/bin/env python3
        import json, os, sys
        note = open(os.path.expanduser("~/asked.jsonl"), "a", buffering=1)
        home = os.environ.get("CODEX_HOME")
        note.write(json.dumps({"argv": sys.argv[1:], "home": home, "cwd": os.getcwd()}) + "\n")
        answers = json.load(open((home or os.path.expanduser("~/.codex")) + "/quota.json"))
        for line in sys.stdin:
            asked = json.loads(line)
            note.write(line)
            for said in answers[asked["method"]].pop(0) if answers.get(asked["method"]) else []:
                if said == "end":
                    sys.exit()
                own = isinstance(said, dict) and not {"id", "method"} & set(said)
                print(said if isinstance(said, str) else json.dumps(dict(said, id=asked["id"]) if own else said), flush=True)
    """.trimIndent() + "\n"
    private fun FakeHome.quota(answers: String, home: String = ".codex") = file("$home/quota.json", answers)
    /** The app-server's answers: to its start, and to each time it is asked for the limits. */
    private fun answers(vararg read: String, start: String = """{"result":{}}""") = """{"initialize":[[$start]],"account/rateLimits/read":[${read.joinToString(",") { "[$it]" }}]}"""
    private val FakeHome.asked get() = File(dir, "asked.jsonl").takeIf { it.exists() }?.readLines().orEmpty().map { json.parseToJsonElement(it).jsonObject }
    private fun FakeHome.usage(vararg terminals: String) = CodexTranscript.parseAccountUsage(run(CodexTranscript.accountUsage(terminals.toList())).single())!!
    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun window(used: Int, minutes: Int, resets: Long) = """{"usedPercent":$used,"windowDurationMins":$minutes,"resetsAt":$resets}"""
    private fun bucket(used: Int) = """{"limitId":"codex","primary":${window(used, 300, 1798010000)},"secondary":${window(used + 20, 10080, 1798400000)}}"""
    private fun ready(used: Int, account: String? = null) = AccountQuota("ready", account?.let { digest("\"$it\"") }, listOf(Limit(used.toDouble(), 300, 1798010000), Limit(used + 20.0, 10080, 1798400000)))
    private val unsupported = AccountQuota("unsupported")
    private val retry = AccountQuota("retry")

    @Test
    fun `the quota of an account - asked of Codex's own app-server, and what each of its answers comes to`() {
        if (!FakeHome.available) return
        fun result(limits: String, more: String = "") = """{"result":{$more$limits}}"""
        fun error(code: Int, message: String) = """{"error":{"code":$code,"message":"$message"}}"""
        val old = result("\"rateLimits\":${bucket(12)}")
        val refused = error(-32602, "unknown field")
        val cases = listOf(
            answers(result("\"rateLimitsByLimitId\":{\"other\":${bucket(70)},\"codex\":${bucket(12)}},\"rateLimits\":${bucket(50)}", "\"accountId\":\"acct\",")) to ready(12, "acct"),
            // An older Codex has one bucket only, and names no account.
            answers(old) to ready(12),
            answers(result("\"rateLimits\":{\"limitId\":null,\"primary\":${window(12, 300, 1798010000)},\"secondary\":null}", "\"accountId\":\"\",")) to ready(12).let { it.copy(limits = it.limits.take(1)) },
            answers(result("\"rateLimits\":{\"limitId\":\"other\",\"primary\":${window(12, 300, 1798010000)}}")) to unsupported,
            // A window that does not say how long it is, or when it begins again, is left out. Ready all the same.
            answers(result("\"rateLimits\":{\"primary\":{\"usedPercent\":5,\"windowDurationMins\":null,\"resetsAt\":1},\"secondary\":{\"usedPercent\":5,\"windowDurationMins\":300,\"resetsAt\":null}}")) to AccountQuota("ready"),
            answers("{\"result\":null}") to AccountQuota("ready"),
            // It says other things in between.
            answers("""{"method":"account/updated","params":{}},{"id":9,"result":{}},$old""", start = """{"method":"hello"},{"result":{}}""") to ready(12),
            // One that does not know the parameter is asked once more, without it.
            answers(refused, old) to ready(12),
            answers(refused, refused) to retry,
            answers(error(-32600, "chatgpt authentication required")) to unsupported,
            answers(error(-32601, "no such method")) to unsupported,
            answers(error(-32603, "backend said 401")) to unsupported,
            answers(error(-32603, "Unauthorized")) to unsupported,
            answers(error(-32603, "timed out")) to retry,
            answers(start = error(-32603, "timed out")) to unsupported,
            answers("\"end\"") to retry,
            answers("\"no json\"") to retry,
            answers("[1]") to retry,
            answers("\"${"x".repeat(1_100_000)}\"") to retry,
        )
        sideBySide {
            for ((answers, expected) in cases) add {
                val home = FakeHome().apply { program("codex", server); quota(answers) }
                val batch = home.usage()
                assertEquals(CodexTranscript.AccountUsageBatch(batch.defaultProfile, mapOf(batch.defaultProfile to expected), emptyMap()), batch, answers.take(400))
                assertEquals("""{"argv":["app-server","--listen","stdio://"],"home":null,"cwd":"${home.dir}"}""", home.asked[0].toString())
                assertEquals(listOf("initialize", """{"clientInfo":{"name":"yorahm","version":"0.1"}}"""), home.asked[1].let { listOf(it.getValue("method").jsonPrimitive.content, it["params"].toString()) })
                // Said hello to, it hears that it was heard, then it is asked.
                val (heard, reads) = home.asked.drop(2).map { it.getValue("method").jsonPrimitive.content to it["params"].toString() }.partition { it.first == "initialized" }
                val begun = "initialize\":[[{\"error" !in answers
                assertEquals(if (begun) 1 else 0, heard.size)
                assertEquals((if (begun) listOf("""{"excludeResetCreditDetails":true}""") else emptyList()) + listOf("null").filter { "-32602" in answers }, reads.map { it.second }, answers.take(400))
            }
            add { assertEquals(listOf(unsupported), FakeHome().usage().profiles.values.toList(), "no Codex on this machine") }
            add { assertEquals(listOf(retry), FakeHome().apply { program("codex", "#!/nowhere\n") }.usage().profiles.values.toList(), "one that cannot be started") }
        }
    }

    @Test
    fun `each session's account - the default one asked once for all, another home's with its own program, none for another provider's`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply {
            program("codex", server); quota(answers("""{"result":{"rateLimits":${bucket(12)}}}"""))
            // What the process in front was started from is asked for its account (here python3, which then runs this file).
            file("app-server", server); quota(answers("""{"result":{"rateLimits":${bucket(50)}}}"""), home = "work")
        }
        val (own, work) = listOf(".codex", "work").map { home.record(meta(), limits(3.0), home = it) }
        home.holding(listOf(own)) { pid -> home.holding(listOf(work), mapOf("CODEX_HOME" to "${home.dir}/work")) { there ->
            val gets = listOf(
                terminal(pid), terminal(pid, argv = listOf("codex", "--no-daemon", "-c", "model_reasoning_effort=high")), terminal(there),
                terminal(pid, argv = listOf("codex", "--oss")), terminal(pid, name = "bash"), "{}",
            )
            home.recordingHc(mapOf("get" to gets.first()), later = mapOf("get" to gets.drop(1)))
            val batch = home.usage("t1", "t2", "t3", "t4", "t5", "t6")
            val other = batch.terminals.getValue("t3")
            assertEquals(mapOf("t1" to batch.defaultProfile, "t2" to batch.defaultProfile, "t3" to other), batch.terminals)
            assertEquals(mapOf(batch.defaultProfile to ready(12), other to ready(50)), batch.profiles)
            assertEquals(setOf("null", "\"${home.dir}/work\""), home.asked.filter { "argv" in it }.map { it["home"].toString() }.also { assertEquals(2, it.size, "each account once") }.toSet())
            // Its provider has no quota here: the last that its own record tells stands in.
            assertEquals(mapOf("t4" to CodexTranscript.UsageReport("2026-12-23T05:39:00.202Z", listOf(Limit(3.0, 300, 1798010000)))), batch.recent)
            // Without a Codex where programs are looked for, the one that runs is asked for the default account too.
            File(home.dir, ".local/bin/codex").delete()
            home.hc(terminal(pid))
            assertEquals(listOf(ready(12)), home.usage("t1").profiles.values.toList())
        } }
    }

    @Test
    fun `a Codex that ends at once takes no other account's quota with it`() {
        if (!FakeHome.available) return
        val home = FakeHome().apply {
            program("codex", "#!/bin/sh\nexit 1\n")
            file("app-server", server); quota(answers("""{"result":{"rateLimits":${bucket(50)}}}"""), home = "work")
            // It is gone before a first word is written to it, which on a machine at rest is rare and on a busy one the rule.
            file("late/sitecustomize.py", """
                import os, subprocess
                start = subprocess.Popen.__init__

                def started(self, args, *more, **how):
                    start(self, args, *more, **how)
                    if os.path.basename(args[0]) == "codex":
                        os.waitid(os.P_PID, self.pid, os.WEXITED | os.WNOWAIT)

                subprocess.Popen.__init__ = started
            """.trimIndent())
        }
        home.holding(emptyList(), mapOf("CODEX_HOME" to "${home.dir}/work")) { pid ->
            home.recordingHc(mapOf("get" to terminal(pid)))
            val said = home.run("PYTHONPATH=${home.dir}/late\${PYTHONPATH:+:\$PYTHONPATH} ${home.letIn(CodexTranscript.accountUsage(listOf("t1")))}").single()
            val batch = CodexTranscript.parseAccountUsage(said)
            assertEquals(listOf(retry, ready(50)), batch?.run { listOf(defaultProfile, terminals.getValue("t1")).map(profiles::get) }, said)
        }
    }

    @Test
    fun `which command lines keep the default account`() {
        if (!FakeHome.available) return
        val default = listOf("", "-c model_reasoning_effort=high", "--config model_reasoning_effort=high", "--no-daemon --model gpt-6.3-astra", "resume --last")
        val others = listOf(
            "-c model_provider=lab", "-c", "--config model_provider=lab", "-cmodel_provider=lab", "-c=model_provider=lab", "--config=model_provider=lab", "-p work", "-pwork", "--profile work", "--profile=work",
            "--oss", "--local-provider ollama", "--local-provider=ollama", "--remote ws://localhost:1", "--remote=ws://localhost:1",
            // Odd: the effort alone, but written in one word. Such a session shows no quota.
            "-cmodel_reasoning_effort=high", "--config=model_reasoning_effort=high",
        )
        val home = FakeHome()
        home.holding(emptyList()) { pid ->
            val gets = (default + others).map { line -> terminal(pid, argv = listOf("codex") + line.split(" ").filter { it.isNotEmpty() }) }
            home.recordingHc(mapOf("get" to gets.first()), later = mapOf("get" to gets.drop(1)))
            assertEquals(List(default.size) { "t${it + 1}" }, home.usage(*Array(gets.size) { "t${it + 1}" }).terminals.keys.toList())
        }
    }

    @Test
    fun `without a quota from the account - the last limits a session's own record tells, looked for near its end alone`() {
        if (!FakeHome.available) return
        fun recent(vararg lines: String, half: String = "") = FakeHome().run {
            val file = record(meta(), *lines).also { it.appendText(half) }
            holding(listOf(file)) { pid -> recordingHc(mapOf("get" to terminal(pid))); usage("t5").also { assertEquals(listOf(retry), it.profiles.values.toList()) }.recent["t5"]?.let { it.at to it.limits.single().used } }
        }
        val none = event("""{"type":"token_count","info":null,"rate_limits":null}""")
        val filler = user("y".repeat(300_000))
        sideBySide {
            add { assertEquals("2026-12-23T06:00:00.000Z" to 7.0, recent(limits(5.0), limits(7.0, "2026-12-23T06:00:00.000Z"), none, user("hello"), "not json", "[1]")) }
            add { assertEquals("2026-12-23T05:39:00.202Z" to 5.0, recent(filler, limits(5.0), half = limits(9.0)), "the last line may not be whole yet") }
            add { assertEquals(null, recent(limits(5.0), filler), "too far back") }
            add { assertEquals(null, recent(user("hello"))) }
        }
    }

    @Test
    fun `a Codex that hides itself - its account is asked with the usual program and the home it writes in`() {
        if (!FakeHome.available) return
        for (folder in listOf(".codex", "work/codex")) {
            val home = FakeHome().apply { program("codex", server); for (each in setOf(".codex", folder)) quota(answers("""{"result":{"rateLimits":${bucket(if (each == ".codex") 12 else 50)}}}"""), home = each) }
            home.hiding(listOf(home.record(meta(), limits(3.0), home = folder)), home.dir.resolve(folder)) { pid ->
                home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
                val batch = home.usage("t5")
                assertEquals(if (folder == ".codex") ready(12) else ready(50), batch.profiles[batch.terminals["t5"]], folder)
                assertEquals(folder == ".codex", batch.terminals["t5"] == batch.defaultProfile)
            }
        }
    }

    @Test
    fun `two that hide themselves in one home - each terminal shows its own conversation`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val (one, two) = listOf(id, other).map { home.record(meta(it), user("hello"), id = it) }
        home.hiding(listOf(one)) { first -> home.hiding(listOf(two)) { second ->
            for ((pid, own) in listOf(first to id, second to other)) {
                home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
                assertEquals("ready" to own, home.page().let { it.state to it.id })
            }
            // A terminal that has finished keeps the number of its process, which can be another one's by now.
            home.recordingHc(mapOf("get" to """{"state":"finished","pid":$first}"""))
            assertEquals("empty", home.page().state)
        } }
    }

    @Test
    fun `a Codex that hides itself in the usual home is found there, though the login and all that runs near it name another`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        val work = File(home.dir, "work")
        fun page() = CodexTranscript.parse(home.run("CODEX_HOME=$work ${CodexTranscript.page("t5", null, -1)}").single())!!.let { it.state to it.id }
        fun hiding(own: File, id: String) = home.hiding(listOf(home.record(meta(id), user("hello"), id = id, home = own.name)), own, around = work) { pid ->
            home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
            page()
        }
        assertEquals("ready" to id, hiding(File(home.dir, ".codex"), id))
        assertEquals("ready" to other, hiding(work, other), "one beside it, in the home that they name")
    }

    @Test
    fun `the locks of a process whose number only begins like that of a Codex that hides itself are not its own`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        home.hiding(listOf(home.record(meta(), user("hello")))) { pid ->
            home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
            // Two numbers like that cannot be had for the asking. So the system's list says it: another process holds a talk that is not this Codex's.
            home.file("late/sitecustomize.py", """
                import builtins, glob, io, os
                real = builtins.open

                def opened(path, *more, **how):
                    f = real(path, *more, **how)
                    if path != "/proc/locks":
                        return f
                    own, held = f.read(), {str(os.stat(lock).st_ino) for lock in glob.glob(os.path.expanduser("~/.codex/thread-writer-locks/*.lock"))}
                    mine = [line.split() for line in own.splitlines() if "->" not in line and line.split()[5].rsplit(":", 1)[1] in held]  # -> one that waits
                    other = (held - {line[5].rsplit(":", 1)[1] for line in mine}).pop()
                    return io.StringIO(own + "999: FLOCK  ADVISORY  WRITE %s7 08:02:%s 0 EOF\n" % (mine[0][4], other))

                builtins.open = opened
            """.trimIndent())
            val page = CodexTranscript.parse(home.run("PYTHONPATH=${home.dir}/late\${PYTHONPATH:+:\$PYTHONPATH} ${home.letIn(CodexTranscript.page("t5", null, -1))}").single())!!
            assertEquals("ready" to id, page.state to page.id)
        }
    }

    @Test
    fun `one home under two names is one - a Codex that hides itself keeps its conversation`() {
        if (!FakeHome.available) return
        // Someone who keeps it elsewhere has a link to it in the usual place, or the other way round.
        for ((own, link) in listOf(".codex" to "another-home", "work" to ".codex")) {
            val home = FakeHome()
            val file = home.record(meta(), user("hello"), home = own)
            java.nio.file.Files.createSymbolicLink(File(home.dir, link).toPath(), File(home.dir, own).toPath())
            home.hiding(listOf(file), File(home.dir, own)) { pid ->
                home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
                assertEquals("ready" to id, home.page().let { it.state to it.id }, own)
            }
        }
        // Two homes that share the locks are two: which of them it writes in is not to be told.
        val home = FakeHome().apply { shareLocks() }
        home.hiding(listOf(home.record(meta(), user("hello")))) { pid ->
            home.recordingHc(mapOf("get" to """{"state":"live","pid":$pid,"status":{"app":"codex","state":"idle"}}"""))
            assertEquals("unavailable", home.page().state)
        }
    }

    @Test
    fun `the models - those Codex would list, out of its own cache`() {
        if (!FakeHome.available) return
        val home = FakeHome()
        fun models() = home.run(CodexTranscript.models()).single()
        assertEquals("[]", models())
        home.file(".codex/models_cache.json", """{"models":[{"slug":"gpt-6.3-astra","visibility":"list","supported_reasoning_levels":[{"effort":"low"},{"effort":"high"}]},{"slug":"gpt-6.3","visibility":"list"},{"slug":"inner","visibility":"hide"},{"slug":7,"visibility":"list"}]}""")
        assertEquals("""[{"id":"gpt-6.3-astra","efforts":["low","high"]},{"id":"gpt-6.3","efforts":[]}]""", models())
        for (broken in listOf("no json", "[]", """{"models":[{"slug":"a","visibility":"list","supported_reasoning_levels":["low"]}]}""")) {
            home.file(".codex/models_cache.json", broken)
            assertEquals("[]", models(), broken)
        }
        // Where CODEX_HOME says, but for one that is no whole path.
        home.file("work/models_cache.json", """{"models":[{"slug":"work","visibility":"list"}]}""")
        assertEquals("""[{"id":"work","efforts":[]}]""", home.run("CODEX_HOME=${home.dir}/work ${CodexTranscript.models()}").single())
        assertEquals("[]", home.run("cd ${home.dir}; CODEX_HOME=work ${CodexTranscript.models()}").single())
    }
}
