package com.yorahm.core.layout

import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.HcStreamParser
import com.yorahm.core.hc.TerminalChange
import com.yorahm.core.state.Session
import com.yorahm.core.state.StreamState
import com.yorahm.core.system.Can
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** D144: a session placed beside the session that started it, as its `yorahm.place` label asks. */
class SpawnTest {
    // The created event measured on desk 2026-12-03 (hc run --bg --rm --label sct.place=right -- true, from t11).
    private val created = """{"jsonrpc":"2.0","method":"event","params":{"data":{"address":"t1x","agent":"true","argv":["true"],""" +
        """"created_ms":1796275000000,"cwd":"/w","labels":{"sct.place":"right"},"name":"sct-label-probe","parent":"t11","state":"live","turn":0},""" +
        """"seq":40000,"terminal":"t1x","type":"created"}}"""

    @Test
    fun `the created event carries the label, the parent and the start time into the session`() {
        val change = (HcStreamParser.parse(created) as HcMessage.Event).change as TerminalChange.Created
        assertEquals(mapOf("sct.place" to "right"), change.terminal.labels)
        val s = StreamState("desk").apply(HcStreamParser.parse(created), nowMs = 0).sessions.getValue("desk/t1x")
        assertEquals("desk/t11", s.parent)
        assertEquals(1796275000000, s.createdMs)
        assertEquals(SpawnPlace.RIGHT, SpawnPlace.of(s.labels))
    }

    @Test
    fun `label words - the five places, anything else is no place`() {
        for (p in SpawnPlace.entries) assertEquals(p, SpawnPlace.of(mapOf("yorahm.place" to p.word)))
        assertEquals(SpawnPlace.TAB_DOWN, SpawnPlace.of(mapOf("yorahm.place" to " Tab-Down ")))
        assertNull(SpawnPlace.of(mapOf("yorahm.place" to "left")))
        // D249: a skill not updated yet still writes the old label; the new one wins when both are there.
        for (p in SpawnPlace.entries) assertEquals(p, SpawnPlace.of(mapOf("sct.place" to p.word)))
        assertEquals(SpawnPlace.DOWN, SpawnPlace.of(mapOf("yorahm.place" to "down", "sct.place" to "right")))
        assertNull(SpawnPlace.of(emptyMap()))
    }

    @Test
    fun `where the session system keeps no labels there is no place to ask for (D264)`() {
        val s = Session("desk/h.a", labels = mapOf("yorahm.place" to "right"))
        assertEquals(SpawnPlace.RIGHT, SpawnPlace.of(s))
        assertNull(SpawnPlace.of(s.copy(can = Can.ALL - Can.LABEL)))
        assertNull(SpawnPlace.of(s.copy(labels = emptyMap())))
    }

    /** One group, one tab, the parent in its only pane; the keyboard on it. */
    private fun withParent(): Layout = Layouts.open(Layout.empty(), "desk/t11", Place.In(Layout.empty().focus))

    @Test
    fun `right and down split the parent's pane, the keyboard stays with the parent`() {
        for ((place, side) in listOf(SpawnPlace.RIGHT to Side.RIGHT, SpawnPlace.DOWN to Side.DOWN)) {
            val l = withParent()
            val placed = Layouts.spawn(l, "desk/t11", "desk/t1x", place)!!
            val tab = placed.focused.current
            assertEquals(listOf("desk/t11", "desk/t1x"), tab.panes.map { it.address })
            assertEquals(Layouts.splitPane(l, side).focused.current.tree.leaves().size, tab.tree.leaves().size)
            assertEquals("desk/t11", tab.focused.address)
            assertEquals(l.focusedPane, placed.focusedPane)
            val bounds = tab.tree.bounds()
            val (parent, child) = tab.panes.map { bounds.getValue(it.id) }
            if (side == Side.RIGHT) assertTrue(child.left >= parent.right) else assertTrue(child.top >= parent.bottom)
        }
    }

    @Test
    fun `a split in another group's tab leaves that tab focused on the parent, the keyboard where it was`() {
        // Parent in group A, the keyboard in group B (an emulator test: the tab label followed the child).
        val a = withParent()
        val two = Layouts.open(Layouts.splitGroup(a, Side.RIGHT), "server/t5", Place.In(Layouts.splitGroup(a, Side.RIGHT).focus))
        val placed = Layouts.spawn(two, "desk/t11", "desk/t1x", SpawnPlace.RIGHT)!!
        assertEquals(two.focus, placed.focus)
        val parentTab = placed.group(Layouts.find(placed, "desk/t11")!!.group).current
        assertEquals("desk/t11", parentTab.focused.address)
    }

    @Test
    fun `tab adds a tab to the parent's group without bringing it to the front`() {
        val l = withParent()
        val placed = Layouts.spawn(l, "desk/t11", "desk/t1x", SpawnPlace.TAB)!!
        val g = placed.focused
        assertEquals(2, g.tabs.size)
        assertEquals("desk/t11", g.current.focused.address)
        assertEquals("desk/t1x", g.tabs.last().panes.single().address)
    }

    @Test
    fun `tab-right and tab-down make a new group beside the parent's, the keyboard staying`() {
        for ((place, side) in listOf(SpawnPlace.TAB_RIGHT to Side.RIGHT, SpawnPlace.TAB_DOWN to Side.DOWN)) {
            val l = withParent()
            val placed = Layouts.spawn(l, "desk/t11", "desk/t1x", place)!!
            assertEquals(2, placed.groups.size)
            assertEquals(l.focus, placed.focus)
            val bounds = placed.tree.bounds()
            val newGroup = placed.groups.single { it.id != l.focus }
            assertEquals("desk/t1x", newGroup.current.focused.address)
            val (a, b) = bounds.getValue(l.focus) to bounds.getValue(newGroup.id)
            if (side == Side.RIGHT) assertTrue(b.left >= a.right) else assertTrue(b.top >= a.bottom)
        }
    }

    @Test
    fun `full - a fifth pane or a seventh group becomes a tab in the parent's group`() {
        var l = withParent()
        repeat(Layouts.MAX_PANES - 1) { l = Layouts.splitPane(l, Side.RIGHT, l.focusedPane) }
        l = Layouts.focusPane(l, Layouts.find(l, "desk/t11")!!.pane)
        val panes = Layouts.spawn(l, "desk/t11", "desk/t1x", SpawnPlace.RIGHT)!!
        assertEquals(Layouts.MAX_PANES, panes.focused.current.panes.size)
        assertEquals("desk/t1x", panes.focused.tabs.last().panes.single().address)

        var g = withParent()
        repeat(Layouts.MAX_GROUPS - 1) { g = Layouts.splitGroup(g, Side.RIGHT, g.groups.first().id) }
        val groups = Layouts.spawn(g, "desk/t11", "desk/t1x", SpawnPlace.TAB_DOWN)!!
        assertEquals(Layouts.MAX_GROUPS, groups.groups.size)
        assertEquals("desk/t1x", groups.group(Layouts.find(groups, "desk/t11")!!.group).tabs.last().panes.single().address)
    }

    @Test
    fun `nothing when the parent is not on screen or the child already is`() {
        val l = withParent()
        assertNull(Layouts.spawn(l, "server/t5", "desk/t1x", SpawnPlace.RIGHT))
        val once = Layouts.spawn(l, "desk/t11", "desk/t1x", SpawnPlace.RIGHT)!!
        assertNull(Layouts.spawn(once, "desk/t11", "desk/t1x", SpawnPlace.TAB))
    }

    @Test
    fun `the skill names the label and every place word, and keeps the parent`() {
        val text = SpawnSkill.TEXT
        assertTrue(text.startsWith("---\nname: yorahm-window\n"), text.take(40))
        assertTrue("--label yorahm.place=<place>" in text)
        for (p in SpawnPlace.entries) assertTrue("`${p.word}`" in text, p.word)
        assertTrue("never pass `--no-parent`" in text)
        assertTrue("\"\$SHELL\" -lic '<agent>" in text) // the person's own shell's setup, or the child is not logged in
        assertTrue("hc send <your address>" in text) // the parent's address written out, not the child's variable
    }
}
