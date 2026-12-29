package com.yorahm.watch

import com.yorahm.core.system.OwnCommands
import com.yorahm.core.system.OwnReply
import com.yorahm.watch.OwnSetupRule.There
import com.yorahm.watch.OwnSetupRule.View
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the settings say of Yorahm's own session system on a machine, and what they offer there (D254). This app's own is version 2. */
class OwnSetupRuleTest {
    private fun told(vararg fields: Pair<String, String>): OwnReply {
        val all = linkedMapOf("sct" to "\"done\"", "ok" to "true", "others" to "[]", "version" to "null", "free" to "true", "sessions" to "[]", "unreachable" to "[]") + fields
        return OwnReply.parse(all.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" })
    }

    private fun view(vararg fields: Pair<String, String>) = OwnSetupRule.view(told(*fields), own = "2")

    @Test
    fun `it is offered where nothing keeps the sessions, and never beside something that does`() {
        assertEquals(View(There.FREE, install = true), view())
        assertEquals(View(There.OTHER, others = listOf("hc")), view("others" to """["hc"]"""))
        assertEquals(View(There.OTHER, others = listOf("herdr")), view("others" to """["herdr"]"""))
    }

    @Test
    fun `where it cannot be, or nobody knows, there is nothing to tap`() {
        assertEquals(View(There.UNKNOWN), OwnSetupRule.view(null))
        assertEquals(View(There.UNKNOWN), OwnSetupRule.view(OwnReply.parse("no such file")))
        assertEquals(View(There.NO_PYTHON), OwnSetupRule.view(OwnReply.parse("""{"sct":"done","ok":false,"why":"python"}""")))
        assertEquals(View(There.TAKEN), view("free" to "false"))
    }

    @Test
    fun `an older one is brought up to date, a newer one is left as it is, and both can be taken away`() {
        val table = mapOf("2" to There.HERE, "1" to There.OLDER, "1.9" to There.OLDER, "2.0" to There.HERE, "3" to There.NEWER, "2.1" to There.NEWER, "10" to There.NEWER)
        for ((version, there) in table) assertEquals(View(there, version = version, update = there == There.OLDER, remove = true, showLimits = true), view("version" to "\"$version\""), version)
        // Also beside another system that has come since: what is ours there can still go.
        assertEquals(View(There.HERE, others = listOf("hc"), version = "2", remove = true, showLimits = true), view("version" to "\"2\"", "others" to """["hc"]"""))
    }

    @Test
    fun `sessions that run on without their program can be ended, and the program put back`() {
        assertEquals(View(There.LEFT_OVER, stray = 1, install = true, remove = true), view("unreachable" to """["y.aaaaaaaa"]"""))
        assertEquals(View(There.LEFT_OVER, others = listOf("hc"), stray = 1, remove = true), view("unreachable" to """["y.aaaaaaaa"]""", "others" to """["hc"]"""))
    }

    @Test
    fun `whether sessions outlive the login is asked once, and only where they would not`() {
        fun asks(ends: String, lingers: String, answer: String) = view("version" to "\"2\"", "ends" to ends, "lingers" to lingers, "answer" to answer).asksLinger
        assertEquals(true, asks("true", "false", "null"))
        for ((ends, lingers, answer) in listOf(Triple("false", "false", "null"), Triple("true", "true", "null"), Triple("true", "false", "\"no\""), Triple("null", "null", "null")))
            assertEquals(false, asks(ends, lingers, answer), "$ends $lingers $answer")
        assertEquals(false, view("ends" to "true", "lingers" to "false").asksLinger, "not before it is there")
    }

    @Test
    fun `before a removal all sessions that will end are named, and those that do not say their name are counted`() {
        val sessions = """[{"address":"y.aaaaaaaa","name":"site","state":"live"},{"address":"y.bbbbbbbb","name":null,"state":"live"},{"address":"y.cccccccc","name":"old","state":"finished"}]"""
        val all = OwnSetupRule.removal(told("version" to "\"2\"", "sessions" to sessions, "unreachable" to """["y.dddddddd"]""", "lingers" to "true", "answer" to "\"on\""))
        assertEquals(OwnSetupRule.Removal(OwnCommands.Removal("2", setOf("y.aaaaaaaa", "y.bbbbbbbb", "y.dddddddd")), listOf("site"), nameless = 2, lingers = true), all)
        assertEquals(false, OwnSetupRule.removal(told("lingers" to "true")).lingers, "somebody else has switched that on")
    }

    @Test
    fun `agent session limits switch shows only where Yorahm is installed and defaults to strict (D282)`() {
        assertEquals(false to false, view().let { it.showLimits to it.limitsRelaxed })
        assertEquals(false to false, view("others" to """["hc"]""", "limits_relaxed" to "true").let { it.showLimits to it.limitsRelaxed })
        assertEquals(true to false, view("version" to "\"2\"").let { it.showLimits to it.limitsRelaxed })
        assertEquals(true to true, view("version" to "\"2\"", "limits_relaxed" to "true").let { it.showLimits to it.limitsRelaxed })
    }
}
