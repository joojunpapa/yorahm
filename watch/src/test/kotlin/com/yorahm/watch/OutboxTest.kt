package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.input.Attachments
import com.yorahm.core.input.Attachments.Stage
import com.yorahm.ssh.SshConnection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class OutboxTest {
    private val a = Attachments.Pending("/phone/1-a.jpg", "a.jpg")
    private val b = Attachments.Pending("/phone/2-b.jpg", "b.jpg")
    private val c = Attachments.Pending("/phone/3-c.jpg", "c.jpg")
    private val done = ActionResult(true, null, null, emptyList())
    private val refused = ActionResult(false, "menu", null, emptyList())

    /** The phone's storage: what it was told, and what stands there. */
    private class Storage : Outbox.Kept {
        val told = mutableListOf<String>()
        val drafts = mutableMapOf<String, DraftTransfer>()
        override fun going(address: String, name: String?, words: String, delivering: Boolean): Boolean {
            told += if (delivering) "delivering" else "going"
            val before = drafts[address] ?: DraftTransfer("", null)
            if (delivering && before.outgoing == null) return false
            drafts[address] = if (delivering) before.delivering() else before.begin(Outbox.Left(address, name, words, false))
            return true
        }
        override fun sent(address: String, files: List<Attachments.Pending>) {
            told += "sent ${files.map { it.name }}"
            drafts[address] = drafts.getValue(address).sent()
        }
        override fun taken(address: String, draft: String?): String {
            told += "taken"
            val before = drafts.getValue(address)
            return before.failed(draft ?: before.draft).also { drafts[address] = it }.draft
        }
        override fun left() = drafts.values.mapNotNull { it.outgoing }
    }

    /** Three machines, of which only "server" stays linked in the background (D47). A photo takes two seconds, and breaks off with the connection. */
    private inner class Rig(scope: TestScope) {
        val ssh = FakeSsh()
        val storage = Storage()
        val outbox = Outbox(scope.backgroundScope, storage)
        val sup = Supervisor(ssh, FakeSsh.credentials, WatchConfig(FakeSsh.hosts, backgroundHost = "server"), scope.backgroundScope, clock = { scope.testScheduler.currentTime })
        val desk get() = ssh.live.getValue("desk")
        val control = SessionControl({ host -> sup.connection(host)?.let(::Slow) })
        val got = mutableListOf<Pair<List<String>, String>>()
        var answer = done

        init { sup.start(Mode.FOREGROUND); scope.runCurrent() }

        inner class Slow(val at: SshConnection) : SshConnection by at {
            override suspend fun upload(remotePath: String, input: java.io.InputStream): String {
                repeat(4) { delay(500); if (desk.closed) throw java.io.IOException("connection closed") }
                return at.upload(remotePath, input)
            }
        }

        fun send(vararg files: Attachments.Pending, words: String = "look") = outbox.send(
            "desk/t5", "site", files.toList(), words, linked = { sup.holding("desk", it) },
            upload = { file -> control.upload("desk/t5", null, file.name, file.name.byteInputStream())?.substringAfterLast('-') },
            deliver = { paths -> if (desk.closed) ActionResult(false, "offline", null, emptyList()) else answer.also { got += paths to words } },
        )
        val message get() = outbox.messages.value["desk/t5"]
    }

    @Test
    fun `photos on their way arrive with their words, though the app leaves the screen after the first - then the machine is let go`() = runTest {
        val r = Rig(this)
        r.send(a, b, c)
        advanceTimeBy(1_000)
        r.sup.setMode(Mode.BACKGROUND)
        advanceTimeBy(4_500); runCurrent()
        assertEquals(Triple(false, true, 0), Triple(r.desk.closed, r.outbox.isGoing, r.got.size))
        assertEquals(mapOf(a.local to Stage.SENT, b.local to Stage.SENT, c.local to Stage.UPLOADING), r.message?.stages)
        assertTrue(r.ssh.live.getValue("nas").closed, "nothing is on its way there")
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(listOf("a.jpg", "b.jpg", "c.jpg") to "look"), r.got)
        assertEquals(Outbox.End.Sent to false, r.message?.end to r.outbox.isGoing)
        assertEquals(listOf("going", "delivering", "sent [a.jpg, b.jpg, c.jpg]"), r.storage.told)
        assertTrue(r.storage.left().isEmpty())
        assertTrue(r.desk.closed, "and then it is let go")
        assertEquals(Link.CLOSED, r.sup.state.value.links["desk"])
        assertEquals(1, r.ssh.connects["desk"])
        r.outbox.seen("desk/t5")
        assertNull(r.message)
    }

    @Test
    fun `back in front before it is through - the machine stays linked, on the same connection`() = runTest {
        val r = Rig(this)
        r.send(a); runCurrent()
        r.sup.setMode(Mode.BACKGROUND); advanceTimeBy(1_000)
        r.sup.setMode(Mode.FOREGROUND); advanceTimeBy(5_000); runCurrent()
        assertEquals(Outbox.End.Sent, r.message?.end)
        assertEquals(Triple(false, Link.UP, 1), Triple(r.desk.closed, r.sup.state.value.links["desk"], r.ssh.connects["desk"]))
    }

    @Test
    fun `the app was away before the first photo began - the machine is linked once more for it, and let go again`() = runTest {
        val r = Rig(this)
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        assertTrue(r.desk.closed)
        r.send(a)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(Outbox.End.Sent to 2, r.message?.end to r.ssh.connects["desk"])
        assertTrue(r.desk.closed)
        assertEquals(Link.CLOSED, r.sup.state.value.links["desk"])
    }

    @Test
    fun `an answer that is waited for is not cut off either`() = runTest {
        val r = Rig(this)
        r.desk.answerMs = 3_000
        var answered = false
        backgroundScope.launch { r.control.send("desk/t5", "hello"); answered = !r.desk.closed }
        runCurrent()
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        assertFalse(r.desk.closed)
        advanceTimeBy(3_001); runCurrent()
        assertEquals(true to true, answered to r.desk.closed)
    }

    @Test
    fun `nothing holds a machine for longer than a quarter of an hour, each thing by its own clock`() = runTest {
        val r = Rig(this)
        fun hold(host: String) = backgroundScope.launch { r.sup.holding(host) { awaitCancellation() } }
        hold("desk"); runCurrent()
        r.sup.setMode(Mode.BACKGROUND); runCurrent()
        advanceTimeBy(60_000)
        hold("nas"); runCurrent() // begun when the app was away already
        assertEquals(listOf(false, false, true), listOf(r.desk.closed, r.ssh.live.getValue("nas").closed, r.sup.busy.value))
        advanceTimeBy(14 * 60_000 + 1L); runCurrent()
        assertEquals(listOf(true, false), listOf(r.desk.closed, r.ssh.live.getValue("nas").closed))
        advanceTimeBy(60_000); runCurrent()
        assertEquals(listOf(true, true, false), listOf(r.desk.closed, r.ssh.live.getValue("nas").closed, r.sup.busy.value))
    }

    @Test
    fun `once another one watches, with other settings perhaps, nothing links a machine by the old ones any more`() = runTest {
        val r = Rig(this)
        r.sup.stop()
        val held = backgroundScope.launch { r.sup.holding("desk") { delay(1_000) } }
        r.sup.setMode(Mode.FOREGROUND)
        advanceTimeBy(5_000); runCurrent()
        assertTrue(held.isCompleted)
        assertEquals(true to 1, r.desk.closed to r.ssh.connects["desk"])
        assertFalse(r.sup.busy.value)
    }

    @Test
    fun `one that does not go up says so, gives the words back and says nothing to the session - the next try does not send the others twice`() = runTest {
        val r = Rig(this)
        r.send(a, b, c)
        advanceTimeBy(3_000)
        r.desk.closed = true
        advanceTimeBy(3_000); runCurrent()
        assertEquals(mapOf(a.local to Stage.SENT, b.local to Stage.FAILED), r.message?.stages)
        assertEquals(Outbox.End.Failed(null) to 0, r.message?.end to r.got.size)
        assertEquals(listOf("going", "site"), r.storage.told + r.message?.name)
        assertEquals(false, r.message?.unknown)
        assertFalse(r.outbox.send("desk/t5", null, listOf(c), "another", linked = { it() }, upload = { null }, deliver = { done }), "the words of this one stand nowhere else yet")
        r.outbox.seen("desk/t5")
        assertEquals(listOf("going", "taken"), r.storage.told)
        assertEquals(true, r.message?.seen, "its stages stay for the cards")

        r.desk.closed = false
        r.outbox.forget("desk/t5", b)
        val before = r.desk.files.size
        r.send(a, c)
        assertEquals(mapOf(a.local to Stage.SENT), r.message?.stages)
        advanceTimeBy(3_000); runCurrent()
        assertEquals(listOf(listOf("a.jpg", "c.jpg") to "look"), r.got)
        assertEquals(1, r.desk.files.size - before)
    }

    @Test
    fun `a session that does not take it says why, and one message of a conversation goes at a time`() = runTest {
        val r = Rig(this)
        r.answer = refused
        r.send(a)
        r.send(b, words = "another")
        assertEquals(listOf(a), r.message?.files)
        assertTrue(r.outbox.isGoing("desk/t5"))
        assertFalse(r.outbox.isGoing("desk/t6"))
        advanceTimeBy(3_000); runCurrent()
        assertEquals(Outbox.End.Failed(refused), r.message?.end)
        assertEquals(listOf("going", "delivering"), r.storage.told)
        r.outbox.seen("desk/t5")
        r.send(b, words = "another")
        assertEquals(listOf(b) to null, r.message?.files to r.message?.end)
    }

    @Test
    fun `the connection goes as the session is being told - nobody says that it has not arrived`() = runTest {
        val r = Rig(this)
        r.answer = ActionResult(false, "unconfirmed", null, emptyList())
        r.send(a); advanceTimeBy(3_000); runCurrent()
        assertEquals(true, r.message?.unknown)
        assertTrue(r.storage.left().single().delivering)
        r.outbox.seen("desk/t5")
        r.outbox.send("desk/t5", null, listOf(b), "look", linked = { it() }, upload = { "/b" }, deliver = { error("gone") })
        runCurrent()
        assertEquals(true, r.message?.unknown)
    }

    @Test
    fun `the app is ended in the middle - the next one says so and gives the words back, and sends nothing by itself`() = runTest {
        val storage = Storage()
        storage.going("desk/t5", "site", "look", delivering = false)
        storage.going("desk/t6", null, "and here", delivering = false)
        storage.going("desk/t6", null, "and here", delivering = true)
        val outbox = Outbox(backgroundScope, storage)
        runCurrent()
        assertFalse(outbox.isGoing)
        assertEquals(listOf(Triple("look", "site", false), Triple("and here", null, true)), listOf("desk/t5", "desk/t6").map { outbox.messages.value.getValue(it) }.map { Triple(it.words, it.name, it.unknown) })
        outbox.seen("desk/t5")
        assertEquals(listOf("desk/t6"), storage.left().map { it.address })
    }

    @Test
    fun `words that failed and what was written since both stay`() {
        assertEquals(listOf("look", "since", "look\n\nsince", ""), listOf(Outbox.back("look", " "), Outbox.back("", "since"), Outbox.back("look", "since"), Outbox.back("", "")))
    }

    @Test
    fun `the settings are applied in the middle - it has not been sent, and the app goes on`() = runTest {
        val r = Rig(this)
        r.outbox.send("desk/t5", null, listOf(a), "look", linked = { error("gone") }, upload = { null }, deliver = { done })
        runCurrent()
        assertEquals(Outbox.End.Failed(null), r.message?.end)
    }

    @Test
    fun `text-only send survives leaving the screen, keeps words on failure and merges with a newer draft`() = runTest {
        val r = Rig(this)
        val draftRefused = ActionResult(false, "draft", null, emptyList())
        assertTrue(r.outbox.send(
            "desk/t5", "site", emptyList(), "first message",
            linked = { r.sup.holding("desk", it) },
            upload = { error("no upload for text-only") },
            deliver = { delay(1_000); draftRefused },
        ))
        runCurrent()
        // Leave the conversation / app goes to background while sending.
        r.sup.setMode(Mode.BACKGROUND)
        advanceTimeBy(1_000); runCurrent()
        val msg = checkNotNull(r.outbox.messages.value["desk/t5"])
        assertEquals(Outbox.End.Failed(draftRefused), msg.end)
        assertFalse(msg.seen)
        assertEquals("first message", msg.words)
        // User started typing a new draft meanwhile; returning restores both without losing either.
        assertEquals("first message\n\nnew draft", r.outbox.seen("desk/t5", "new draft"))
        assertTrue(r.storage.left().isEmpty())
        assertTrue(r.desk.closed, "connection released after delivery ended")
    }

    @Test
    fun `text-only send killed mid-flight restores as unconfirmed without auto-resending`() = runTest {
        val storage = Storage()
        val first = Outbox(backgroundScope, storage)
        first.send("desk/t5", "site", emptyList(), "check build", linked = { it() }, upload = { null }, deliver = { awaitCancellation() })
        runCurrent()
        assertEquals(listOf(Outbox.Left("desk/t5", "site", "check build", delivering = true)), storage.left())
        // App restarts with the persisted storage.
        val restarted = Outbox(backgroundScope, storage)
        runCurrent()
        val msg = checkNotNull(restarted.messages.value["desk/t5"])
        assertEquals(true, msg.unknown)
        assertEquals("check build", msg.words)
        assertFalse(restarted.isGoing)
        assertEquals("check build", restarted.seen("desk/t5", ""))
        assertTrue(storage.left().isEmpty())
    }

    @Test
    fun `text-only sends to two sessions run concurrently without interfering`() = runTest {
        val r = Rig(this)
        val delivered = mutableListOf<String>()
        assertTrue(r.outbox.send("desk/t5", "one", emptyList(), "hello one", linked = { r.sup.holding("desk", it) }, upload = { null }, deliver = { delay(500); delivered += "t5"; done }))
        assertTrue(r.outbox.send("nas/t9", "two", emptyList(), "hello two", linked = { r.sup.holding("nas", it) }, upload = { null }, deliver = { delay(500); delivered += "t9"; refused }))
        runCurrent()
        assertTrue(r.outbox.isGoing("desk/t5") && r.outbox.isGoing("nas/t9"))
        advanceTimeBy(500); runCurrent()
        assertEquals(setOf("t5", "t9"), delivered.toSet())
        assertEquals(Outbox.End.Sent, r.outbox.messages.value["desk/t5"]?.end)
        assertEquals(Outbox.End.Failed(refused), r.outbox.messages.value["nas/t9"]?.end)
        r.outbox.seen("desk/t5")
        r.outbox.seen("nas/t9")
        assertNull(r.outbox.messages.value["desk/t5"])
        assertEquals("hello two", r.outbox.messages.value["nas/t9"]?.words)
    }
    @Test
    fun `each persisted stage can be recovered once and preserves identical new typing`() = runTest {
        val address = "desk/t5"
        val storage = Storage()
        storage.drafts[address] = DraftTransfer("same", null)
        assertTrue(Outbox(backgroundScope, storage).messages.value.isEmpty())
        assertEquals("same", storage.drafts.getValue(address).draft)

        storage.going(address, null, "same", delivering = false)
        assertEquals("", storage.drafts.getValue(address).draft)
        assertEquals(false, Outbox(backgroundScope, storage).messages.value.getValue(address).unknown)

        storage.going(address, null, "same", delivering = true)
        val restarted = Outbox(backgroundScope, storage)
        assertTrue(restarted.messages.value.getValue(address).unknown)
        assertEquals("same\n\nsame", restarted.seen(address, "same"))
        assertNull(restarted.seen(address, "same"))
        assertTrue(Outbox(backgroundScope, storage).messages.value.isEmpty())
        assertEquals("same\n\nsame", storage.drafts.getValue(address).draft)

        storage.going(address, null, "same\n\nsame", delivering = false)
        storage.going(address, null, "same\n\nsame", delivering = true)
        storage.drafts[address] = storage.drafts.getValue(address).copy(draft = "new draft")
        storage.sent(address, emptyList())
        assertTrue(Outbox(backgroundScope, storage).messages.value.isEmpty())
        assertEquals("new draft", storage.drafts.getValue(address).draft)
    }

}
