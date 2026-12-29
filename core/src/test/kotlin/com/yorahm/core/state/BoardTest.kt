package com.yorahm.core.state

import com.yorahm.core.state.Lines.feed
import kotlin.test.Test
import kotlin.test.assertEquals

class BoardTest {
    /**
     * The sample from `~/.local/share/hcl/test-hcl.sh` (2026-11-27), unchanged except `"state":"live"` (hc always
     * sends it; hcl's sample leaves it out) — received as a desk snapshot, so bare addresses become desk/tN.
     */
    private val hclSample = listOf(
        """{"address":"t6","name":"act","argv":["/bin/bash"],"foreground":{"name":"bash"},"status":null,"status_ms":1000}""",
        """{"address":"server/t5","name":"beta","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"done"},"status_ms":5000}""",
        """{"address":"t5","name":"myapp","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"working","msg":"Running\ttests"},"status_ms":7000,
          "records":{"a2":{"app":"claude-code","state":"done","title":"Review diff"},"a1":{"app":"claude-code","state":"working","title":"Emulator check"}}}""",
        """{"address":"nas/t9","name":"ha","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"done"},"status_ms":9000}""",
        """{"address":"server/t1f","name":"alpha","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"done"},"status_ms":4000}""",
        """{"address":"server/t1m","name":"planner","parent":"server/t1f","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"blocked"},"status_ms":2000}""",
        """{"address":"t4","name":"beta","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"working"},"status_ms":8000}""",
        """{"address":"t7","name":"helper","parent":"t4","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"working"},"status_ms":8500}""",
        """{"address":"t8","name":"tests","parent":"nas/t8","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"working"},"status_ms":8600}""",
        """{"address":"nas/t8","name":"beta","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"idle"},"status_ms":6000}""",
        """{"address":"t10","name":"gamma","argv":["/bin/bash"],"status":null}""",
        """{"address":"server/t14","name":"validator","foreground":{"name":"claude"},"status":{"app":"claude-code","state":"error"},"status_ms":3000}""",
    ).map { it.replace("{\"address\"", "{\"state\":\"live\",\"address\"") }

    /** hcl's expected rows with addresses read as <machine>/tN (D19). */
    private val hclExpected = listOf(
        "need|t|0|server/t1m|planner|blocked|2000||server/t1f",
        "work|t|0|desk/t4|beta|working|8000||",
        "work|t|1|desk/t7|helper|working|8500||",
        "work|t|0|desk/t5|myapp|working|7000|Running tests|",
        "work|s|1|desk/t5|Emulator check|working|0||",
        "work|s|1|desk/t5|Review diff|done|0||",
        "work|t|0|desk/t8|tests|working|8600||nas/t8",
        "top|t|0|server/t14|validator|error|3000||",
        "top|t|0|nas/t9|ha|done|9000||",
        "top|t|0|nas/t8|beta|idle|6000||",
        "top|t|0|server/t5|beta|done|5000||",
        "top|t|0|server/t1f|alpha|done|4000||",
        "top|t|0|desk/t6|act|bash|1000||",
        "top|t|0|desk/t10|gamma|bash|0||",
    )

    private fun BoardRow.line() = listOf(
        section.name.lowercase(), if (subtask) "s" else "t", depth, address, label, word, changedAtMs ?: 0, msg, parentElsewhere.orEmpty(),
    ).joinToString("|")

    private fun board(vararg terminals: String, host: String = "desk") =
        boardRows(StreamState(host).feed(Lines.snapshot(1, *terminals)).sessions.values)

    @Test
    fun `starts from hcl - same rows for hcl's own sample (D20)`() {
        assertEquals(hclExpected, board(*hclSample.toTypedArray()).map { it.line() })
    }

    @Test
    fun `sections - waiting, then working, then the rest (D145, hcl the same since 2026-12-04)`() {
        assertEquals(listOf("need", "work", "top"), board(*hclSample.toTypedArray()).map { it.section.name.lowercase() }.distinct())
    }

    @Test
    fun `a family sorts by its most urgent member`() {
        // Not covered by hcl's sample (its blocked child sits in another section). An error child keeps its old,
        // done parent above a newer done session.
        val rows = board(
            """{"state":"live","address":"t1","name":"parent","status":{"app":"claude-code","state":"done"},"status_ms":1}""",
            """{"state":"live","address":"t2","name":"child","parent":"t1","status":{"app":"claude-code","state":"error"},"status_ms":2}""",
            """{"state":"live","address":"t3","name":"newer","status":{"app":"claude-code","state":"done"},"status_ms":9}""",
        )
        assertEquals(listOf("desk/t1" to 0, "desk/t2" to 1, "desk/t3" to 0), rows.map { it.address to it.depth })
    }

    @Test
    fun `answered with background work left sits with the done ones, newest first (D139)`() {
        val rows = board(
            """{"state":"live","address":"t1","name":"old","status":{"app":"claude-code","state":"done"},"status_ms":1}""",
            """{"state":"live","address":"t2","name":"bg","status":{"app":"claude-code","msg":"1 shell still running","state":"working"},"status_ms":5}""",
            """{"state":"live","address":"t3","name":"busy","status":{"app":"claude-code","state":"working"},"status_ms":3}""",
        )
        assertEquals(
            listOf("work|t|0|desk/t3|busy|working|3||", "top|t|0|desk/t2|bg|background|5|1 shell still running|", "top|t|0|desk/t1|old|done|1||"),
            rows.map { it.line() },
        )
    }

    @Test
    fun `a row and the parent that it names go by the names that a person knows (D264)`() {
        val herdr = Lines.Whole("herdr", "h")
        val records = listOf(
            """{"address":"h.a","show":"w1:p1","name":"login","state":"live","status":{"state":"blocked"}}""",
            """{"address":"h.b","show":"w1:p2","state":"live","parent":"h.a","status":{"state":"working"},"records":{"x1":{"state":"working","title":"Look"}}}""",
            """{"address":"h.c","state":"live","parent":"h.gone","status":{"state":"idle"}}""",
        )
        val list = """{"system":"herdr","can":["read"],"running":true,"terminals":[${records.joinToString(",")}]}"""
        val rows = boardRows(StreamState("desk", from = herdr).apply(herdr.parse(list), nowMs = 0).sessions.values)
        assertEquals(
            listOf(listOf("desk/h.a", "desk/w1:p1", null), listOf("desk/h.b", "desk/w1:p2", "desk/w1:p1"), listOf("desk/h.b", "desk/w1:p2", null), listOf("desk/h.c", "desk/h.c", "desk/h.gone")),
            rows.map { listOf(it.address, it.shown, it.parentElsewhere) },
        )
        for (row in board(*hclSample.toTypedArray())) assertEquals(row.address, row.shown, "hc's go by their address")
    }

    @Test
    fun `finished sessions are not listed`() {
        val rows = board(
            """{"state":"live","address":"t1","name":"a","status":{"app":"claude-code","state":"done"},"status_ms":1}""",
            """{"state":"finished","address":"t2","name":"b","status":null}""",
        )
        assertEquals(listOf("desk/t1"), rows.map { it.address })
    }

    @Test
    fun `a state change re-dates the session, a progress message does not`() {
        val start = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("t5", "working")), nowMs = 100)
        val progressed = start.feed(Lines.status(2, "t5", "working", msg = "reading"), nowMs = 200)
        assertEquals(null, progressed.sessions.getValue("server/t5").changedAtMs) // terminal() sends no status_ms
        val done = progressed.feed(Lines.status(3, "t5", "done"), nowMs = 300)
        assertEquals(300, done.sessions.getValue("server/t5").changedAtMs)
    }

    @Test
    fun `newest change wins once events re-date sessions`() {
        val stream = StreamState("server").feed(Lines.snapshot(1, Lines.terminal("t1", "working"), Lines.terminal("t2", "working")))
            .feed(Lines.status(2, "t1", "done"), nowMs = 1_000)
            .feed(Lines.status(3, "t2", "done"), nowMs = 2_000)
        assertEquals(listOf("server/t2", "server/t1"), boardRows(stream.sessions.values).map { it.address })
    }

    @Test
    fun `background work comes from status events and clears when done`() {
        // Shape observed 2026-11-28 on desk/t11 (id → app, state, title); the title here is replaced.
        val withTask = """{"jsonrpc":"2.0","method":"event","params":{"data":{"records":{"b2d2lj5mg":{"app":"claude-code","state":"working","title":"Background task"}},"reported":true,"status":{"app":"claude-code","state":"working"}},"seq":2,"terminal":"t11","type":"status"}}"""
        val running = StreamState("desk").feed(Lines.snapshot(1, Lines.terminal("t11", "working")), withTask)
        assertEquals(listOf(Subtask("b2d2lj5mg", "working", "Background task")), running.sessions.getValue("desk/t11").subtasks)
        val cleared = running.feed(Lines.status(3, "t11", "working"))
        assertEquals(emptyList(), cleared.sessions.getValue("desk/t11").subtasks)
    }

    @Test
    fun `snapshot records become subtasks`() {
        // Observed 2026-11-28: the connect snapshot carries records too, so a reconnect keeps running work visible.
        val rows = board(
            """{"state":"live","address":"t11","name":"sct","status":{"app":"claude-code","state":"working"},"records":{"x1":{"app":"claude-code","state":"working","title":"Background task"}}}""",
        )
        assertEquals(listOf(false, true), rows.map { it.subtask })
    }

    @Test
    fun `done preview strips markdown punctuation into a clean single line (D239)`() {
        assertEquals(
            "Updated README.md with build instructions",
            cleanPreview("## Updated [README.md](file:///tmp/README.md) with **`build`** __instructions__"),
        )
        assertEquals("plain text", cleanPreview("  plain   text  "))
    }
}
