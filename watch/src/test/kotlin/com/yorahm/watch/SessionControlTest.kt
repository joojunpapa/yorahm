package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.state.Alert
import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.Prompt
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionControlTest {
    private val ssh = FakeSsh()
    private val server = ssh.Conn("server").apply { reply = { """{"sct":"done","ok":true,"address":"t1z"}""" } }
    private val control = SessionControl { host -> server.takeIf { host == "server" } }

    private fun args(cmd: String) = cmd.substringAfter("sys.argv[1]))' ").split(" ").drop(1)

    @Test
    fun `actions run on the owning machine, for the bare terminal`() = runTest {
        assertTrue(control.answer("server/t5", Prompt.Permission(7, "Bash: x"), listOf("1")).ok)
        assertEquals(listOf("answer", "t5", "7", "permission", "1"), args(server.execs.single()))
    }

    @Test
    fun `a machine that is not up - offline, nothing sent`() = runTest {
        assertEquals(ActionResult(false, "offline", null, emptyList()), control.send("nas/t8", "안녕"))
        assertTrue(server.execs.isEmpty())
    }

    @Test
    fun `skills - settings waits for a machine still reconnecting, then gives up`() = runTest {
        var up = false
        val late = SessionControl { host -> server.takeIf { host == "server" && up } }
        server.reply = { """{"sct":"done","ok":true,"installed":true,"current":false}""" }
        val asked = async { late.skill("server", "status") }
        advanceTimeBy(3_000)
        up = true
        assertEquals(SessionControl.SkillState(installed = true, current = false), asked.await())
        up = false
        assertEquals(null, late.skill("server", "status")) // never up: null once the wait runs out
    }

    @Test
    fun `new session comes back as a full address`() = runTest {
        assertEquals("server/t1z", control.create("server", "MyApp", null, "claude").address)
    }

    private val effortPicker = listOf(
        "  Effort", "", "             Faster                Smarter",
        "             ──────────▲───────────────────────────────      Ultracode  off",
        "             low     medium     high     xhigh      max      Tab to toggle",
        "  ←/→ to adjust · s to use this session only · Enter to save · Esc to cancel",
    ).joinToString("\n")

    /** The fake machine answers reads in turn, the last one again once they run out; everything else is ok. */
    private fun scripted(vararg reads: String): MutableList<String> {
        val queue = reads.toMutableList()
        server.reply = { cmd ->
            val words = args(cmd)
            if (words[0] == "read") {
                val text = if (queue.size > 1) queue.removeAt(0) else queue[0]
                val quoted = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
                """{"sct":"done","ok":true,"text":$quoted}"""
            } else """{"sct":"done","ok":true}"""
        }
        return queue
    }

    @Test
    fun `effort - arrows from where the caret stands, then s, confirmed by a new line (D103)`() = runTest {
        scripted("", effortPicker, "⎿  Set effort level to high (this session only): …")
        assertTrue(control.setEffort("server/t5", "high").ok)
        val sent = server.execs.map(::args).filter { it[0] != "read" }
        assertEquals(listOf(listOf("command", "t5", java.util.Base64.getEncoder().encodeToString("/effort".toByteArray())), listOf("keys", "t5", "right", "s")), sent)
    }

    @Test
    fun `effort - no fixed wait - keys go in as soon as the picker is drawn, the change as soon as it is confirmed`() = runTest {
        scripted("", "❯ /effort", effortPicker, "", "⎿  Set effort level to high (this session only): …")
        val start = testScheduler.currentTime
        assertTrue(control.setEffort("server/t5", "high").ok)
        assertEquals(2 * 150L, testScheduler.currentTime - start) // one extra read (150 ms poll) each, nothing more
    }

    @Test
    fun `effort - an old confirmation line does not pass for a new one`() = runTest {
        val old = "⎿  Set effort level to high (this session only): …"
        scripted(old, effortPicker, old)
        assertEquals("unconfirmed", control.setEffort("server/t5", "high").why)
    }

    @Test
    fun `no picker on screen - Esc, nothing else pressed`() = runTest {
        scripted("", "❯ ")
        assertEquals("picker", control.setEffort("server/t5", "high").why)
        assertEquals(listOf("keys", "t5", "esc"), server.execs.map(::args).last())
    }

    @Test
    fun `last answer - read on its own machine when linked, else through the watching machine by name (D124)`() = runTest {
        server.reply = { """{"sct":"last","text":"D86 넣었어"}""" }
        assertEquals("D86 넣었어", control.lastAnswer("server/t5", relay = "server"))
        assertTrue(server.execs.last().contains("sys.argv[1]))' ") && !server.execs.last().startsWith("ssh "))

        assertEquals("D86 넣었어", control.lastAnswer("desk/t11", relay = "server")) // desk not linked: via server
        assertTrue(server.execs.last().startsWith("ssh -o BatchMode=yes -o ConnectTimeout=5 -o StrictHostKeyChecking=yes desk '"))
        assertEquals(null, control.lastAnswer("desk/t11", relay = null))

        server.reply = { error("ssh: connect to host desk: timed out") }
        assertEquals(null, control.lastAnswer("desk/t11", relay = "server"))
    }

    private val modelPicker = listOf(
        "  Select model", "    1. Default (recommended)  Sonnet 5.5 · Efficient for routine tasks",
        "    2. Sonnet                 Sonnet 5.5 · Efficient for routine tasks",
        "  ❯ 3. Haiku ✔                Haiku 5.5 · Fastest for quick answers",
        "  ◐ Medium effort (default) ←/→ to adjust", "  s to use this session only · Enter to save · Esc to cancel",
    ).joinToString("\n")
    private val switchWarning = "  Switch model?\n  Your next response will be slower\n\n  ❯ 1. Yes, switch to Sonnet 5.5\n    2. No, go back\n  Enter to confirm · Esc to cancel"

    @Test
    fun `model - Claude Code's switch warning stops the change and is answered from the app (2026-12-03)`() = runTest {
        scripted("", modelPicker, switchWarning)
        val asked = control.setModel("server/t5", "Sonnet", "Sonnet 5.5")
        assertEquals("confirm" to "Your next response will be slower", asked.why to asked.text)

        scripted(switchWarning, "⎿  Set model to Sonnet 5.5 for this session only")
        assertTrue(control.confirmSwitch("server/t5", "Sonnet 5.5", yes = true).ok)
        assertEquals(listOf("keys", "t5", "1"), server.execs.map(::args).last { it[0] == "keys" })

        server.execs.clear()
        scripted(switchWarning, modelPicker)
        assertTrue(control.confirmSwitch("server/t5", "Sonnet 5.5", yes = false).ok)
        assertEquals(listOf(listOf("keys", "t5", "esc"), listOf("keys", "t5", "esc")), server.execs.map(::args).filter { it[0] == "keys" })

        scripted("❯ ") // the warning is gone meanwhile: nothing pressed
        server.execs.clear()
        assertEquals("changed", control.confirmSwitch("server/t5", "Sonnet 5.5", yes = true).why)
        assertTrue(server.execs.map(::args).none { it[0] == "keys" })
    }

    @Test
    fun `files go to ~ yorahm-files session, names kept but made path-safe (D14 D245)`() = runTest {
        val path = control.upload("server/t5", "chat/bot", "../사진 \"1\".jpg", "x".byteInputStream())!!
        // ../ cannot climb out: slashes become _, leading dots go
        assertTrue(Regex("/home/u/yorahm-files/chat_bot/\\d{8}-\\d{6}-_사진 _1_\\.jpg").matches(path), path)
        val out = java.io.ByteArrayOutputStream()
        assertEquals(1L, control.download("server/t5", path, out))
        assertEquals(null, control.upload("nas/t8", null, "a", "x".byteInputStream())) // waits, then gives up
    }

    @Test
    fun `the session on screen does not ring, others do (D99)`() {
        val alert = Alert("server/t5", DisplayState.DONE, 3)
        assertFalse(NotificationPlan.shouldAlert(alert, viewing = setOf("server/t5")))
        assertFalse(NotificationPlan.shouldAlert(alert, viewing = setOf("nas/t8", "server/t5"))) // two panes on a wide screen
        assertTrue(NotificationPlan.shouldAlert(alert, viewing = setOf("server/t6")))
        assertTrue(NotificationPlan.shouldAlert(alert, viewing = emptySet()))
    }
}
