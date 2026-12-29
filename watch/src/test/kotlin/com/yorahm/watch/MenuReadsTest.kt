package com.yorahm.watch

import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.AgentScreen
import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** When a session's terminal is looked at for the key pad, and what stands over the pad then. */
@OptIn(ExperimentalCoroutinesApi::class)
class MenuReadsTest {
    private val none = Menu(open = false, sideways = false)
    private val help = Menu(open = true, sideways = true, text = "Help", dialog = ID)
    private val config = Menu(open = true, sideways = false, text = "Config", dialog = ID)

    /** A terminal that takes [takesMs] to be read, and shows [there] as it is asked; null: it cannot be read. */
    private inner class Terminal(scope: TestScope, var there: Menu? = none, var takesMs: Long = 0) {
        val looks = mutableListOf<Long>()
        var picking = false
        val front = MutableStateFlow(true)
        val reads = MenuReads(scope.backgroundScope, look = { looks += scope.currentTime; there.also { delay(takesMs) } }, picking = { picking }, inFront = { front.first { it } })
        val menu get() = reads.state.value.menu
        val stale get() = reads.state.value.stale

        /** What the next so many ms bring: when it was looked at, counted from now. */
        fun TestScope.within(ms: Long): List<Long> {
            val start = currentTime
            looks.clear()
            advanceTimeBy(ms)
            runCurrent()
            return looks.map { it - start }
        }
    }
    private fun test(there: Menu? = none, takesMs: Long = 0, body: suspend Terminal.(TestScope) -> Unit) = runTest { Terminal(this, there, takesMs).body(this) }

    private fun refused(why: String, agent: AgentScreen? = null, text: String? = null) = ActionResult(false, why, null, emptyList(), text = text, dialog = ID.takeIf { text != null }, agent = agent)
    private val ok = ActionResult(true, null, null, emptyList())

    @Test
    fun `as a conversation is opened a menu is looked for, for 15 s or until there is one`() = test { scope ->
        val opening = scope.launch { reads.begin() }
        assertEquals(List(10) { it * 1_500L }, scope.within(60_000))
        assertEquals(true, opening.isCompleted)
        // A new session draws its first dialog some seconds after the app has opened it.
        scope.launch { reads.begin() }
        assertEquals(listOf(0L, 1_500), scope.within(2_000))
        there = help
        assertEquals(listOf(1_000L) to help, scope.within(20_000) to menu)
        // A request for Allow and Deny is one as well, a machine that cannot be reached is no answer.
        there = null
        scope.launch { reads.begin() }
        assertEquals(listOf(0L, 1_500, 3_000) to help, scope.within(4_000) to menu)
        val request = none.copy(request = Prompt.Request(4, ID, Prompt.Request.Act.RUN, "ls"))
        there = request
        assertEquals(listOf(500L) to request, scope.within(20_000) to menu)
    }

    @Test
    fun `the session moved on - looked at again where something shows or it waits, and nowhere else`() = test { scope ->
        for (state in listOf(DisplayState.WORKING, DisplayState.IDLE, DisplayState.DONE, null)) reads.moved(state)
        assertEquals(emptyList(), scope.within(5_000))
        there = config
        reads.moved(DisplayState.BLOCKED)
        assertEquals(listOf(900L) to config, scope.within(5_000) to menu)
        // Closed at the desk with Esc: nothing says so but the work that goes on.
        there = none
        reads.moved(DisplayState.WORKING)
        assertEquals(listOf(900L) to none, scope.within(5_000) to menu)
        reads.show(none.copy(request = Prompt.Request(4, ID, Prompt.Request.Act.RUN, "ls")))
        reads.moved(DisplayState.WORKING)
        assertEquals(listOf(900L) to none, scope.within(5_000) to menu, "answered at the desk: its card would come back with the next one")
        // Odd: where that one look fails there is no other. The keys stand there without a text until the session moves on or one is pressed.
        there = null
        reads.moved(DisplayState.BLOCKED)
        assertEquals(listOf(900L) to false, scope.within(20_000) to menu.open)
    }

    @Test
    fun `after a key the step before stays, marked as old, until the terminal has been read again`() = test(help) { scope ->
        reads.show(help)
        there = null
        reads.pressed()
        assertEquals(help to true, menu to stale)
        assertEquals(listOf(400L, 1_900, 3_400) to true, scope.within(4_000) to stale, "OK takes what shows, so it has to be there")
        there = config
        assertEquals(listOf(900L), scope.within(10_000))
        assertEquals(config to false, menu to stale)
        // An answer that Codex draws a new list for takes longer.
        reads.pressed(MenuReads.SOON_MS)
        assertEquals(listOf(900L), scope.within(5_000))
    }

    @Test
    fun `in the background nobody waits for the terminal`() = test(null) { scope ->
        reads.pressed()
        assertEquals(listOf(400L), scope.within(1_000))
        front.value = false
        assertEquals(emptyList(), scope.within(60_000))
        front.value = true
        assertEquals(listOf(0L, 1_500), scope.within(1_600), "it is looked at as soon as somebody is back")
    }

    @Test
    fun `a look begun before the last key does not bring back the step before it`() = test(help, takesMs = 600) { scope ->
        reads.again(0)
        assertEquals(listOf(0L) to none, scope.within(300) to menu)
        there = config
        reads.pressed() // the first look is still on its way
        assertEquals(listOf(400L), scope.within(500))
        assertEquals(none to true, menu to stale)
        scope.advanceTimeBy(501)
        assertEquals(config to false, menu to stale)
        // The one at the opening is not called back: what it brings does not count as read after the key.
        there = help
        val opening = scope.launch { reads.begin() }
        scope.advanceTimeBy(300)
        there = null
        reads.pressed()
        scope.advanceTimeBy(301)
        assertEquals(help to true, menu to stale)
        opening.cancel()
    }

    @Test
    fun `what the app itself has open there is no menu of the person's (D240)`() = test(help) { scope ->
        picking = true
        reads.again()
        assertEquals(emptyList<Long>() to none, scope.within(5_000) to menu)
        picking = false
        takesMs = 300
        reads.again()
        scope.advanceTimeBy(1_000)
        picking = true // opened while the terminal was being read
        assertEquals(Menu(open = false, sideways = true), scope.within(1_000).let { menu })
        picking = false
        reads.again()
        scope.advanceTimeBy(2_000)
        assertEquals(help, menu)
    }

    @Test
    fun `refused over a menu - the one that came along shows at once, and one that did not is open all the same (D127)`() = test(config) { scope ->
        val seen = AgentScreen("Switch Model", ID, menu = true)
        reads.sent("hello", refused("menu", agent = seen))
        assertEquals(emptyList<Long>() to Menu.of(seen), scope.within(5_000) to menu)
        val claude = "  Settings\n  ↓ to navigate · esc to go back"
        reads.sent("hello", refused("menu", text = claude))
        assertEquals(emptyList<Long>() to Triple(true, claude, ID), scope.within(5_000) to Triple(menu.open, menu.text, menu.dialog))
        // Its own words say nothing of a menu, but the machine has found one.
        reads.sent("hello", refused("menu", text = "an odd one"))
        assertEquals(true to "an odd one", menu.open to menu.text)
        reads.show(none)
        reads.sent("hello", refused("menu"))
        assertEquals(none.copy(open = true), menu, "keys, before there are words for them")
        assertEquals(listOf(900L) to config, scope.within(5_000) to menu)
    }

    @Test
    fun `sent - looked at again after a command, and after any words while a menu shows`() = test { scope ->
        for (quiet in listOf("hello" to ok, "/clear" to refused("input"), "hello" to refused("blocked"))) reads.sent(quiet.first, quiet.second)
        assertEquals(emptyList(), scope.within(5_000))
        there = config
        reads.sent(" /config", ok)
        assertEquals(listOf(900L) to config, scope.within(5_000) to menu)
        there = none
        reads.sent("hello", refused("timeout"))
        assertEquals(listOf(900L) to none, scope.within(5_000) to menu, "it may have been closed at the desk")
    }

    @Test
    fun `files refused over a menu - Claude Code's shows with the next look, not with what came along`() = test(config) { scope ->
        reads.sentFiles(ok)
        reads.sentFiles(refused("input"))
        assertEquals(emptyList<Long>() to none, scope.within(5_000) to menu)
        val seen = AgentScreen("Switch Model", ID, menu = true)
        reads.sentFiles(refused("menu", agent = seen))
        assertEquals(emptyList<Long>() to Menu.of(seen), scope.within(5_000) to menu)
        reads.show(none)
        reads.sentFiles(refused("menu", text = "  Settings\n  esc to go back"))
        assertEquals(none.copy(open = true), menu)
        assertEquals(listOf(900L) to config, scope.within(5_000) to menu)
    }

    @Test
    fun `what waits and is not drawn yet is looked for until it is there`() = test { scope ->
        reads.pressed()
        scope.advanceTimeBy(100)
        val looking = scope.launch { reads.untilDrawn() }
        there = null
        assertEquals(listOf(300L, 1_500, 1_800, 3_000, 3_300), scope.within(4_400), "beside the look that the key has asked for")
        there = help
        scope.advanceTimeBy(101)
        assertEquals(help to true, menu to stale, "shown, but only the key's own look says that it came after the key")
        scope.advanceTimeBy(300)
        assertEquals(help to false, menu to stale)
        looking.cancel()
        assertEquals(emptyList(), scope.within(10_000))
    }

    private companion object {
        const val ID = "0123456789abcdef.fedcba9876543210"
    }
}
