package com.yorahm.core.system

import com.yorahm.core.hc.AgentStatus
import com.yorahm.core.hc.ForegroundInfo
import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcStreamParser
import com.yorahm.core.hc.TerminalInfo
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.CutOff
import com.yorahm.core.state.SessionConversation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SessionLinesTest {
    private fun told(record: String) = assertIs<HcMessage.Told>(SessionLines.parse("""{"session":$record}"""), record).terminal
    private fun told(vararg fields: Pair<String, String>) = told("""{"address":"y.k3f9x2ab","state":"live"${fields.joinToString("") { (name, value) -> ""","$name":$value""" }}}""")

    @Test
    fun `the lines and the record of the contract, as they stand there`() {
        assertEquals(
            HcMessage.Listed(SystemInfo("herdr", "0.9.5", setOf("read", "type", "start", "kill"), running = true), emptyList()),
            SessionLines.parse("""{"system": "herdr", "version": "0.9.5", "can": ["read", "type", "start", "kill"], "running": true, "terminals": []}"""),
        )
        assertEquals(
            HcMessage.Told(TerminalInfo("h.term_66346a82108602", state = "live", untold = true)),
            SessionLines.parse("""{"session": {"address": "h.term_66346a82108602", "state": "live"}}"""),
        )
        assertEquals(HcMessage.Gone("h.term_66346a82108602"), SessionLines.parse("""{"removed": "h.term_66346a82108602"}"""))
        val record = """
            {"address": "h.term_66346a82108602", "show": "w2:p1", "name": "login page", "state": "live",
             "cwd": "/home/me/site", "title": "Fix the login page", "rows": 40, "cols": 120,
             "foreground": {"name": "claude", "pid": 4720, "argv": ["claude"]},
             "status": {"app": "claude-code", "state": "blocked", "kind": "question"},
             "turn": 1798004901100, "status_ms": 1798004901100, "created_ms": 1798004871612}
        """
        val expected = TerminalInfo(
            "h.term_66346a82108602", name = "login page", cwd = "/home/me/site", state = "live", status = AgentStatus("claude-code", "blocked", kind = "question"),
            statusMs = 1798004901100, title = "Fix the login page", turn = 1798004901100, foreground = ForegroundInfo("claude", listOf("claude"), pid = 4720),
            createdMs = 1798004871612, show = "w2:p1",
        )
        assertEquals(expected, told(record))
        val list = """{"system":"herdr","can":["read"],"running":true,"terminals":[$record,{"address":"h.term_2","state":"finished"}]}"""
        assertEquals(listOf(expected, TerminalInfo("h.term_2", state = "finished", untold = true)), assertIs<HcMessage.Listed>(SessionLines.parse(list)).terminals)
    }

    @Test
    fun `what is left out nobody knows, and null says that there is none`() {
        assertEquals(true to null, told().let { it.untold to it.status })
        assertEquals(false to null, told("status" to "null").let { it.untold to it.status })
        assertEquals(false to AgentStatus(null, "unknown"), told("status" to """{"state":"unknown"}""").let { it.untold to it.status })
        for (none in listOf(told("foreground" to "null", "turn" to "null", "status_ms" to "null", "show" to "null"), told("show" to "\" \""))) {
            assertEquals(listOf(null, null, null, null), listOf(none.foreground, none.turn, none.statusMs, none.show))
        }
    }

    @Test
    fun `a system that has more to tell tells it as hc does`() {
        val more = told(
            "status" to """{"app":"claude-code","state":"background","msg":"1 shell still running"}""", "parent" to "\"y.a\"",
            "labels" to """{"yorahm.place":"right"}""", "records" to """{"b1":{"app":"claude-code","state":"working","title":"Wait"}}""",
        )
        assertEquals(AgentStatus("claude-code", "background", "1 shell still running"), more.status)
        assertEquals(listOf("y.a", mapOf("yorahm.place" to "right"), mapOf("b1" to AgentStatus("claude-code", "working", title = "Wait"))), listOf(more.parent, more.labels, more.records))
    }

    @Test
    fun `a record can say that less is possible with this one`() {
        val said = mapOf("""["read","kill"]""" to setOf("read", "kill"), "[]" to emptySet(), """"read"""" to null, """["read",7]""" to setOf("read"))
        assertEquals(said, said.mapValues { told("can" to it.key).can })
        assertEquals(null, told().can)
    }

    @Test
    fun `how one was cut off and which conversation it was in is told of one that has ended, and only in words that are known`() {
        val claude = """{"agent":"claude-code","id":"01234567-89ab-7cde-8f01-23456789abcd"}"""
        val over = arrayOf("state" to "\"finished\"")
        assertEquals(mapOf("restart" to CutOff.RESTART, "outside" to CutOff.OUTSIDE, "storm" to null), listOf("restart", "outside", "storm").associateWith { told(*over, "cut_off" to "\"$it\"").cutOff })
        assertEquals(null, told("cut_off" to "\"restart\"").cutOff, "it runs")
        assertEquals(SessionConversation(AgentKind.CLAUDE, "01234567-89ab-7cde-8f01-23456789abcd"), told(*over, "conversation" to claude).conversation)
        for (bad in listOf("null", "7", "{}", claude.replace("claude-code", "other"), claude.replace("0123", "0;23"), """{"agent":"codex","id":""}""")) assertEquals(null, told(*over, "conversation" to bad).conversation, bad)
    }

    @Test
    fun `one that does not run says so, with no sessions, and without a version where nobody knows it`() {
        val still = HcMessage.Listed(SystemInfo("herdr", null, setOf("read"), running = false), emptyList())
        for (version in listOf("", ""","version":null""")) assertEquals(still, SessionLines.parse("""{"system":"herdr"$version,"can":["read"],"running":false,"terminals":[]}"""))
    }

    @Test
    fun `an odd field counts as left out, and an odd record takes none of the others along`() {
        val odd = told(
            "status" to "\"unknown\"", "turn" to "\"7\"", "status_ms" to "1.5", "created_ms" to "true", "name" to "5", "cwd" to "[]", "foreground" to "\"claude\"",
            "labels" to """{"a":1,"b":"c"}""", "records" to """{"b1":{"title":"no state"},"b2":{"state":"working"},"b3":7}""", "new" to "{}",
        )
        assertEquals(TerminalInfo("y.k3f9x2ab", state = "live", labels = mapOf("b" to "c"), records = mapOf("b2" to AgentStatus(null, "working")), untold = true), odd)
        assertEquals(true, told("status" to """{"app":"claude-code"}""").untold)
        assertEquals(ForegroundInfo("claude", listOf("a")), told("foreground" to """{"name":"claude","argv":["a",1]}""").foreground)
        val bad = listOf("""{"state":"live"}""", """{"address":"y.b"}""", """{"address":"y.b","state":"paused"}""", """{"address":7,"state":"live"}""", "null", "7")
        val list = SessionLines.parse("""{"system":"yorahm","can":[],"running":true,"terminals":[${bad.joinToString(",")},{"address":"y.a","state":"live"}]}""")
        assertEquals(HcMessage.Listed(SystemInfo("yorahm", null, emptySet(), true), listOf(TerminalInfo("y.a", state = "live", untold = true)), unread = bad.size, named = setOf("y.b")), list)
        for (record in bad) assertIs<HcMessage.Unread>(SessionLines.parse("""{"session":$record}"""), record)
    }

    @Test
    fun `nothing else is a line of these, and none of these is a line of hc`() {
        val others = listOf(
            "", "not json", "[1]", "7", "{}", """{"removed":7}""", """{"session":null}""",
            """{"can":[],"running":true,"terminals":[]}""", """{"system":"herdr","running":true,"terminals":[]}""", """{"system":"herdr","can":[],"terminals":[]}""",
            """{"system":"herdr","can":[],"running":true,"terminals":{}}""",
            """{"channel":null,"seq":1,"terminals":[]}""", """{"jsonrpc":"2.0","method":"heartbeat","params":{"seq":1}}""",
        )
        for (line in others) assertIs<HcMessage.Unread>(SessionLines.parse(line), line)
        for (line in listOf("""{"system":"herdr","can":[],"running":true,"terminals":[]}""", """{"session":{"address":"h.a","state":"live"}}""", """{"removed":"h.a"}""")) {
            assertEquals(false, HcStreamParser.parse(line) is HcMessage.Snapshot || HcStreamParser.parse(line) is HcMessage.Event, line)
        }
        // hc adds fields over time. One of these names would mean something else there, and must not cost the whole list.
        val hc = HcStreamParser.parse("""{"seq":1,"terminals":[{"address":"t5","state":"live","show":{"a":1},"untold":"x"}]}""")
        assertEquals(HcMessage.Snapshot(1, listOf(TerminalInfo("t5", state = "live"))), hc)
    }
}
