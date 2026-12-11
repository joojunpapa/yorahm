package com.yorahm.core.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LayoutTest {
    private val empty = Layout.empty()

    /** Every pane's address, group by group (tree order), tab by tab, for short comparisons. */
    private fun shape(l: Layout): List<List<List<String?>>> =
        l.tree.leaves().map { g -> l.group(g).tabs.map { t -> t.tree.leaves().map { t.pane(it).address } } }

    private fun Layout.paneOf(address: String) = Layouts.find(this, address)!!.pane
    private fun Layout.groupOf(address: String) = Layouts.find(this, address)!!.group
    private fun Layout.focusedAddress() = focused.current.focused.address

    private fun ids(l: Layout) = l.groups.map { it.id } + l.groups.flatMap { g -> g.tabs.map { it.id } + g.tabs.flatMap { t -> t.panes.map { it.id } } }

    @Test
    fun `even sizes - three side by side get thirds, a split the other way counts as one (D155)`() {
        val h = Direction.HORIZONTAL
        val three = Node.Split(h, Node.Leaf(1), Node.Split(h, Node.Leaf(2), Node.Leaf(3), 0.8f), 0.2f).evened() as Node.Split
        assertEquals(1 / 3f, three.ratio, 1e-6f)
        assertEquals(0.5f, (three.second as Node.Split).ratio)
        val mixed = Node.Split(h, Node.Leaf(1), Node.Split(Direction.VERTICAL, Node.Leaf(2), Node.Leaf(3), 0.3f), 0.7f).evened() as Node.Split
        assertEquals(listOf(0.5f, 0.5f), mixed.ratios())

        // Groups and the panes of every tab, dragged off and evened again in one go.
        var l = Layouts.splitPane(Layouts.splitGroup(Layouts.splitGroup(twoGroups(), Side.RIGHT), Side.DOWN), Side.RIGHT)
        l = Layouts.resizeGroups(l, emptyList(), 0.8f)
        l = Layouts.resizePanes(l, l.focused.active, emptyList(), 0.2f)
        val even = Keymap.run(Workspaces().update { l }, Command.EvenSizes).shown
        assertEquals(1 / 3f, even.tree.ratios().first(), 1e-6f)
        assertEquals(0.5f, even.focused.current.tree.ratios().single())
        assertEquals(shape(l), shape(even))
    }

    /** Two groups side by side: a/t1 on the left, a/t2 on the right (focused). */
    private fun twoGroups(): Layout {
        val left = Layouts.direct(empty, "a/t1")!!
        return Layouts.direct(Layouts.splitGroup(left, Side.RIGHT), "a/t2")!!
    }

    @Test
    fun `one group - no picker, the empty pane is filled, then new tabs (D34)`() {
        val first = Layouts.direct(empty, "server/t5")!!
        assertEquals(listOf(listOf(listOf<String?>("server/t5"))), shape(first))
        val second = Layouts.direct(first, "nas/t8")!!
        assertEquals(listOf(listOf(listOf<String?>("server/t5"), listOf("nas/t8"))), shape(second))
        assertEquals("nas/t8", second.focusedAddress())
        assertEquals(listOf("nas/t8"), Layouts.visible(second)) // the hidden tab is not on screen
    }

    @Test
    fun `a session already shown anywhere is jumped to, never opened twice (D34)`() {
        val l = twoGroups()
        val back = Layouts.direct(l, "a/t1")!!
        assertEquals(l.groupOf("a/t1"), back.focus)
        assertEquals(shape(l), shape(back))
        assertEquals(shape(l), shape(Layouts.open(l, "a/t1", Place.In(l.groupOf("a/t2")))))
        assertEquals(shape(l), shape(Layouts.open(l, "a/t2", Place.Beside(l.groupOf("a/t1"), Side.DOWN))))
        // In a tab behind another: that tab comes to the front.
        val hidden = Layouts.newTab(back)
        val found = Layouts.direct(hidden, "a/t1")!!
        assertEquals(l.groupOf("a/t1"), found.focus)
        assertEquals("a/t1", found.focusedAddress())
    }

    @Test
    fun `two groups and the focused pane in use - the picker asks, an empty focused pane takes it at once`() {
        val l = twoGroups()
        assertNull(Layouts.direct(l, "a/t9"))
        val withEmpty = Layouts.splitPane(l, Side.DOWN)
        val filled = Layouts.direct(withEmpty, "a/t9")!!
        assertEquals(withEmpty.focusedPane, filled.paneOf("a/t9"))
    }

    @Test
    fun `into a chosen group - its empty focused pane, else a new tab, landing says which (hcl D45)`() {
        val l = Layouts.splitGroup(Layouts.direct(empty, "a/t1")!!, Side.RIGHT)
        val busy = l.groupOf("a/t1")
        val free = l.focus
        assertEquals(Landing.NewTab(busy), Layouts.landing(l, Place.In(busy)))
        assertEquals(Landing.Fill(free, l.focusedPane), Layouts.landing(l, Place.In(free)))
        assertEquals(Landing.NewGroup(busy, Side.LEFT), Layouts.landing(l, Place.Beside(busy, Side.LEFT)))
        val tab = Layouts.open(l, "a/t2", Place.In(busy))
        assertEquals(listOf(listOf(listOf<String?>("a/t1"), listOf("a/t2")), listOf(listOf(null))), shape(tab))
        assertEquals(busy, tab.focus)
        val fill = Layouts.open(l, "a/t2", Place.In(free))
        assertEquals(listOf(listOf(listOf<String?>("a/t1")), listOf(listOf("a/t2"))), shape(fill))
        val beside = Layouts.open(l, "a/t2", Place.Beside(busy, Side.UP))
        assertEquals(Direction.VERTICAL, ((beside.tree as Node.Split).first as Node.Split).direction)
        assertEquals(listOf(listOf(listOf<String?>("a/t2")), listOf(listOf("a/t1")), listOf(listOf(null))), shape(beside))
        assertEquals(beside.groupOf("a/t2"), beside.focus)
    }

    @Test
    fun `splitting groups and panes on every side - new and empty and focused, ids never repeat`() {
        var l = Layouts.direct(empty, "a/t1")!!
        for (side in Side.entries) l = Layouts.splitGroup(l, side, l.groupOf("a/t1"))
        assertEquals(5, l.groups.size)
        assertNull(l.focusedAddress())
        // a/t1's group ends up in the middle: something on each side of it.
        val at = l.tree.bounds()[l.groupOf("a/t1")]!!
        assertTrue(at.left > 0f && at.right < 1f && at.top > 0f && at.bottom < 1f)

        var p = Layouts.direct(empty, "a/t1")!!
        p = Layouts.splitPane(p, Side.RIGHT)
        p = Layouts.splitPane(p, Side.DOWN)
        val tab = p.focused.current
        assertEquals(3, tab.panes.size)
        assertEquals(Node.Split(Direction.HORIZONTAL, Node.Leaf(p.paneOf("a/t1")), Node.Split(Direction.VERTICAL, Node.Leaf(tab.panes[1].id), Node.Leaf(tab.panes[2].id))), tab.tree)
        assertEquals(tab.panes[2].id, tab.focus)
        for (layout in listOf(l, p)) assertEquals(ids(layout).toSet().size, ids(layout).size)
        assertTrue(ids(l).all { it < l.next })
    }

    @Test
    fun `limits - six groups, four panes a tab, beyond is refused unchanged, a side drop becomes the middle`() {
        var l = Layouts.direct(empty, "a/t1")!!
        repeat(Layouts.MAX_GROUPS - 1) { l = Layouts.splitGroup(l, Side.RIGHT) }
        assertEquals(Layouts.MAX_GROUPS, l.groups.size)
        assertFalse(Layouts.canSplitGroup(l))
        assertSame(l, Layouts.splitGroup(l, Side.DOWN))
        val g1 = l.groupOf("a/t1")
        assertEquals(Landing.NewTab(g1), Layouts.landing(l, Place.Beside(g1, Side.LEFT)))
        assertEquals(listOf(listOf<String?>("a/t1"), listOf("a/t9")), shape(Layouts.open(l, "a/t9", Place.Beside(g1, Side.LEFT)))[0])

        var p = empty
        repeat(Layouts.MAX_PANES - 1) { p = Layouts.splitPane(p, Side.DOWN) }
        assertFalse(Layouts.canSplitPane(p))
        assertSame(p, Layouts.splitPane(p, Side.RIGHT))
        assertTrue(Layouts.canSplitPane(Layouts.newTab(p))) // the limit is per tab
    }

    @Test
    fun `closing panes - the parent split collapses, focus goes to the one taking its place`() {
        var l = Layouts.direct(empty, "a/t1")!!
        l = Layouts.splitPane(l, Side.RIGHT)
        l = Layouts.direct(l, "a/t2")!!
        l = Layouts.splitPane(l, Side.DOWN)
        l = Layouts.direct(l, "a/t3")!!
        val closed = Layouts.closePane(l, l.paneOf("a/t3"))
        assertEquals(listOf(listOf(listOf<String?>("a/t1", "a/t2"))), shape(closed))
        assertEquals("a/t2", closed.focusedAddress())
        assertEquals(Direction.HORIZONTAL, (closed.focused.current.tree as Node.Split).direction)
        // Closing a pane that is not focused keeps the focus where it is.
        assertEquals("a/t2", Layouts.closePane(closed, closed.paneOf("a/t1")).focusedAddress())
    }

    @Test
    fun `closing the last pane closes the tab, an emptied group goes, the last group keeps one empty tab`() {
        val two = Layouts.newTab(Layouts.direct(empty, "a/t1")!!)
        val oneTab = Layouts.closePane(two, two.focusedPane)
        assertEquals(listOf(listOf(listOf<String?>("a/t1"))), shape(oneTab))
        val last = Layouts.closePane(oneTab, oneTab.focusedPane)
        assertEquals(listOf(listOf(listOf<String?>(null))), shape(last))
        assertEquals(oneTab.groups.single().id, last.groups.single().id)

        val l = twoGroups()
        val gone = Layouts.closePane(l, l.paneOf("a/t2"))
        assertEquals(listOf(listOf(listOf<String?>("a/t1"))), shape(gone))
        assertEquals(gone.groupOf("a/t1"), gone.focus) // the focused group went: its sibling has the keyboard
        assertEquals(Node.Leaf(gone.focus), gone.tree)
    }

    @Test
    fun `closing a tab shows its neighbour, and an emptied group collapses its split`() {
        var l = Layouts.direct(empty, "a/t1")!!
        l = Layouts.direct(l, "a/t2")!!
        l = Layouts.direct(l, "a/t3")!!
        val middle = Layouts.selectTabAt(l, 2)
        val closed = Layouts.closeTab(middle, middle.focused.active)
        assertEquals("a/t3", closed.focusedAddress()) // the one after it slides in
        val lastClosed = Layouts.closeTab(l, l.focused.active)
        assertEquals("a/t2", lastClosed.focusedAddress()) // the last one: the one before it
        val notActive = Layouts.closeTab(l, l.focused.tabs[0].id)
        assertEquals("a/t3", notActive.focusedAddress())

        val g = twoGroups()
        val left = Layouts.closeTab(g, g.group(g.groupOf("a/t2")).active)
        assertEquals(1, left.groups.size)
        assertEquals(Node.Leaf(left.groups.single().id), left.tree)
    }

    @Test
    fun `moving a tab - into another group, out beside one, the emptied group collapses, its own middle does nothing (D131)`() {
        val base = twoGroups()
        val g1 = base.groupOf("a/t1")
        val g2 = base.groupOf("a/t2")
        val l = Layouts.open(base, "a/t3", Place.In(g2))
        val t2 = l.group(g2).tabs.first().id
        assertSame(l, Layouts.moveTab(l, t2, Place.In(g2)))

        val into = Layouts.moveTab(l, t2, Place.In(g1))
        assertEquals(listOf(listOf(listOf<String?>("a/t1"), listOf("a/t2")), listOf(listOf("a/t3"))), shape(into))
        assertEquals(g1, into.focus)

        val out = Layouts.moveTab(l, t2, Place.Beside(g2, Side.DOWN))
        assertEquals(listOf(listOf(listOf<String?>("a/t1")), listOf(listOf("a/t3")), listOf(listOf("a/t2"))), shape(out))
        assertEquals(out.groupOf("a/t2"), out.focus)

        // a/t1 is its group's only tab: moving it into a/t2's group empties and removes its group.
        val t1 = l.group(g1).active
        val merged = Layouts.moveTab(l, t1, Place.In(g2))
        assertEquals(listOf(listOf(listOf<String?>("a/t2"), listOf("a/t3"), listOf("a/t1"))), shape(merged))
        assertEquals(Node.Leaf(g2), merged.tree)
        // Its only tab beside its own group: nothing to split off.
        assertSame(l, Layouts.moveTab(l, t1, Place.Beside(g1, Side.RIGHT)))
        // A tab moved out of a single-tab group may make a new group even at the limit: one goes as one comes.
        var full = l
        repeat(Layouts.MAX_GROUPS - 2) { full = Layouts.splitGroup(full, Side.RIGHT, g2) }
        val swapped = Layouts.moveTab(full, t1, Place.Beside(g2, Side.UP))
        assertEquals(Layouts.MAX_GROUPS, swapped.groups.size)
        assertEquals(swapped.groupOf("a/t1"), swapped.focus)
    }

    @Test
    fun `a tab moved into a group showing one empty pane takes that tab's place, not a second slot`() {
        val l = Layouts.splitGroup(Layouts.direct(Layouts.direct(empty, "a/t1")!!, "a/t2")!!, Side.RIGHT) // Ctrl+Alt+E
        val fresh = l.focus
        val t2 = l.group(l.groupOf("a/t2")).active
        val moved = Layouts.moveTab(l, t2, Place.In(fresh))
        assertEquals(listOf(listOf(listOf<String?>("a/t1")), listOf(listOf("a/t2"))), shape(moved))
        assertEquals(t2, moved.group(fresh).active)
        // The group's other tabs stay where they are; only the blank one shown is replaced.
        val behind = Layouts.newTab(Layouts.open(l, "a/t3", Place.In(fresh)))
        assertEquals(listOf(listOf<String?>("a/t3"), listOf("a/t2")), shape(Layouts.moveTab(behind, t2, Place.In(fresh)))[1])
        // An empty pane beside a session is not a blank tab: the moved tab goes last.
        val split = Layouts.splitPane(Layouts.open(l, "a/t3", Place.In(fresh)), Side.DOWN)
        assertEquals(listOf(listOf("a/t3", null), listOf<String?>("a/t2")), shape(Layouts.moveTab(split, t2, Place.In(fresh)))[1])
    }

    @Test
    fun `drop bands - the outer 18 percent splits off a group (left and right first), the middle opens there, no room means the middle`() {
        val l = twoGroups()
        val g = l.focus
        assertEquals(Place.Beside(g, Side.LEFT), Layouts.dropPlace(l, g, 0.1f, 0.5f))
        assertEquals(Place.Beside(g, Side.RIGHT), Layouts.dropPlace(l, g, 0.9f, 0.5f))
        assertEquals(Place.Beside(g, Side.UP), Layouts.dropPlace(l, g, 0.5f, 0.1f))
        assertEquals(Place.Beside(g, Side.DOWN), Layouts.dropPlace(l, g, 0.5f, 0.9f))
        assertEquals(Place.Beside(g, Side.LEFT), Layouts.dropPlace(l, g, 0.1f, 0.05f)) // a corner: the side band wins
        assertEquals(Place.In(g), Layouts.dropPlace(l, g, 0.5f, 0.5f))
        assertEquals(Place.In(g), Layouts.dropPlace(l, g, 0.19f, 0.81f))
        var full = l
        repeat(Layouts.MAX_GROUPS - 2) { full = Layouts.splitGroup(full, Side.RIGHT) }
        assertEquals(Place.In(g), Layouts.dropPlace(full, g, 0.05f, 0.5f))
    }

    @Test
    fun `zoom - one pane alone in its tab and back, splitting, closing or picking a hidden pane ends it`() {
        var l = Layouts.direct(empty, "a/t1")!!
        assertFalse(Layouts.canZoom(l))
        assertSame(l, Layouts.zoom(l)) // a lone pane has nothing to hide
        l = Layouts.direct(Layouts.splitPane(l, Side.RIGHT), "a/t2")!!
        val zoomed = Layouts.zoom(l)
        assertEquals(zoomed.focusedPane, zoomed.focused.current.zoom)
        assertEquals(listOf("a/t2"), Layouts.visible(zoomed))
        assertEquals(setOf(zoomed.focusedPane), Layouts.paneBounds(zoomed).keys)
        assertEquals(Bounds.FULL, Layouts.paneBounds(zoomed).values.single())
        assertNull(Layouts.zoom(zoomed).focused.current.zoom)
        assertNull(Layouts.splitPane(zoomed, Side.DOWN).focused.current.zoom)
        assertNull(Layouts.closePane(zoomed, zoomed.paneOf("a/t1")).focused.current.zoom)
        val picked = Layouts.direct(zoomed, "a/t1")!!
        assertNull(picked.focused.current.zoom)
        assertEquals(listOf("a/t1", "a/t2"), Layouts.visible(picked))
    }

    @Test
    fun `tabs - new empty tab, cycle round, select by number, a missing number does nothing`() {
        var l = Layouts.direct(empty, "a/t1")!!
        l = Layouts.newTab(l)
        assertNull(l.focusedAddress())
        l = Layouts.direct(l, "a/t2")!!
        assertEquals(listOf(listOf(listOf<String?>("a/t1"), listOf("a/t2"))), shape(l))
        assertEquals("a/t1", Layouts.cycleTab(l, 1).focusedAddress()) // round from the last to the first
        assertEquals("a/t1", Layouts.cycleTab(l, -1).focusedAddress())
        assertEquals("a/t1", Layouts.selectTabAt(l, 1).focusedAddress())
        assertSame(l, Layouts.selectTabAt(l, 3))
    }

    @Test
    fun `dividers - a drag sets the ratio, kept within 15 to 85 percent`() {
        var l = Layouts.splitGroup(empty, Side.RIGHT)
        l = Layouts.splitPane(l, Side.DOWN)
        assertEquals(0.3f, (Layouts.resizeGroups(l, emptyList(), 0.3f).tree as Node.Split).ratio)
        assertEquals(MIN_RATIO, (Layouts.resizeGroups(l, emptyList(), 0.01f).tree as Node.Split).ratio)
        val tab = l.focused.current.id
        assertEquals(MAX_RATIO, (Layouts.resizePanes(l, tab, emptyList(), 2f).focused.current.tree as Node.Split).ratio)
        // A path into a leaf changes nothing.
        assertEquals(l, Layouts.resizeGroups(l, listOf(0), 0.3f))
    }

    @Test
    fun `a group, tab or pane that is gone changes nothing`() {
        val l = twoGroups()
        val gone = 99
        assertSame(l, Layouts.open(l, "a/t9", Place.In(gone)))
        assertSame(l, Layouts.open(l, "a/t9", Place.Beside(gone, Side.UP)))
        assertSame(l, Layouts.newTab(l, gone))
        assertSame(l, Layouts.splitGroup(l, Side.DOWN, gone))
        assertSame(l, Layouts.moveTab(l, l.focused.active, Place.In(gone)))
        assertSame(l, Layouts.moveTab(l, gone, Place.In(l.focus)))
        assertSame(l, Layouts.closeTab(l, gone))
        assertSame(l, Layouts.closePane(l, gone))
        assertSame(l, Layouts.splitPane(l, Side.RIGHT, gone))
        assertSame(l, Layouts.focusPane(l, gone))
        assertSame(l, Layouts.swap(l, gone, "a/t9"))
    }

    @Test
    fun `a subagent view swaps the address in place and back (D22)`() {
        val l = twoGroups()
        val pane = l.paneOf("a/t2")
        val sub = Layouts.swap(l, pane, "a/t2#agent1")
        assertEquals(pane, sub.paneOf("a/t2#agent1"))
        assertEquals(l, Layouts.swap(sub, pane, "a/t2"))
        assertNull(Layouts.find(l, "a/t2#agent1")) // a subagent is not where its session is
    }

    @Test
    fun `a session whose subagent is shown is jumped to, so going back never shows it twice (D22, D34)`() {
        val l = twoGroups()
        val pane = l.paneOf("a/t2")
        val sub = Layouts.focusPane(Layouts.swap(l, pane, "a/t2#agent1"), l.paneOf("a/t1"))
        val opened = Layouts.direct(sub, "a/t2")!!
        assertEquals(shape(sub), shape(opened))
        assertEquals(pane, opened.focusedPane)
        assertEquals(shape(sub), shape(Layouts.open(sub, "a/t2", Place.Beside(sub.groupOf("a/t1"), Side.DOWN))))
        val back = Layouts.swap(opened, pane, "a/t2")
        assertEquals(listOf("a/t1", "a/t2"), Layouts.visible(back))
    }

    /** The owner's example (D138): left column two groups stacked, middle one group split top/bottom, right one group. */
    private fun ownersExample(): Layout {
        var l = Layouts.direct(empty, "server/t1")!!
        l = Layouts.splitGroup(l, Side.RIGHT)
        l = Layouts.direct(l, "server/t2")!!
        l = Layouts.splitGroup(l, Side.RIGHT)
        l = Layouts.direct(l, "nas/t3")!!
        l = Layouts.resizeGroups(l, emptyList(), 1f / 3)
        l = Layouts.splitGroup(l, Side.DOWN, l.groupOf("server/t1"))
        l = Layouts.direct(l, "desk/t4")!!
        l = Layouts.focusPane(l, l.paneOf("server/t2"))
        l = Layouts.splitPane(l, Side.DOWN)
        return Layouts.direct(l, "desk/t5")!!
    }

    @Test
    fun `the owner's example builds step by step with the operations (D138)`() {
        val l = ownersExample()
        assertEquals(
            listOf(listOf(listOf<String?>("server/t1")), listOf(listOf("desk/t4")), listOf(listOf("server/t2", "desk/t5")), listOf(listOf("nas/t3"))),
            shape(l),
        )
        val groups = l.tree.bounds()
        val third = 1f / 3
        assertEquals(Bounds(0f, 0f, third, 0.5f), groups[l.groupOf("server/t1")])
        assertEquals(Bounds(0f, 0.5f, third, 1f), groups[l.groupOf("desk/t4")])
        assertEquals(1f, groups[l.groupOf("nas/t3")]!!.right)
        val middle = groups[l.groupOf("server/t2")]!!
        assertEquals(1f / 3, middle.left, 1e-6f)
        assertEquals(2f / 3, middle.right, 1e-6f)
        val panes = Layouts.paneBounds(l)
        assertEquals(0.5f, panes[l.paneOf("server/t2")]!!.bottom)
        assertEquals(0.5f, panes[l.paneOf("desk/t5")]!!.top)
        assertEquals(setOf("server/t1", "desk/t4", "server/t2", "desk/t5", "nas/t3"), Layouts.visible(l).toSet())
        // The picker numbers them in reading order: the top row left to right, then the bottom-left group.
        assertEquals(listOf("server/t1", "server/t2", "nas/t3", "desk/t4").map { l.groupOf(it) }, Layouts.choices(l))
        assertEquals(l, Workspaces.decode(Workspaces(listOf(l)).encode()).shown)
    }

    @Test
    fun `picker arrows - the groups in reading order, stopping at the ends, starting over when the lit one is gone`() {
        val l = ownersExample()
        val c = Layouts.choices(l)
        assertEquals(c.first(), Layouts.stepChoice(l, null, 1))
        assertEquals(c.last(), Layouts.stepChoice(l, null, -1))
        assertEquals(c[2], Layouts.stepChoice(l, c[1], 1))
        assertEquals(c[0], Layouts.stepChoice(l, c[1], -1))
        assertEquals(c.last(), Layouts.stepChoice(l, c.last(), 1))
        assertEquals(c.first(), Layouts.stepChoice(l, c.first(), -1))
        // The lit group closed under the picker (Ctrl+Shift+W, a strip's ×): the arrows start over, never past the end.
        val gone = Layouts.closeTab(l, l.group(c.last()).active)
        assertEquals(c.dropLast(1), Layouts.choices(gone))
        assertEquals(c[2], Layouts.stepChoice(gone, c.last(), -1))
        assertEquals(c[0], Layouts.stepChoice(gone, c.last(), 1))
    }

    @Test
    fun `moving focus by direction crosses panes and groups, preferring what lines up`() {
        val l = ownersExample() // focus: desk/t5, the middle's bottom pane
        fun from(address: String, side: Side) = Layouts.moveFocus(Layouts.focusPane(l, l.paneOf(address)), side).focusedAddress()
        assertEquals("desk/t4", from("desk/t5", Side.LEFT))
        assertEquals("server/t1", from("server/t2", Side.LEFT))
        assertEquals("server/t2", from("desk/t5", Side.UP))
        assertEquals("nas/t3", from("desk/t5", Side.RIGHT))
        assertEquals("desk/t4", from("server/t1", Side.DOWN))
        assertEquals("server/t2", from("server/t1", Side.RIGHT))
        assertEquals("desk/t5", from("desk/t4", Side.RIGHT))
        // Both middle panes line up with the right group: the middle tab's own focused pane wins the tie.
        assertEquals("desk/t5", from("nas/t3", Side.LEFT))
        assertEquals("server/t2", Layouts.moveFocus(Layouts.focusPane(Layouts.focusPane(l, l.paneOf("server/t2")), l.paneOf("nas/t3")), Side.LEFT).focusedAddress())
        // Nothing beyond the edge: unchanged.
        assertEquals("nas/t3", from("nas/t3", Side.RIGHT))
        assertEquals("server/t1", from("server/t1", Side.UP))
    }

    @Test
    fun `workspaces - Ctrl+N grows to N, a round trip keeps everything (D33)`() {
        val w = Workspaces().update { ownersExample() }.switchTo(3)
        assertEquals(3, w.list.size)
        assertEquals(2, w.current)
        assertEquals(Layout.empty(), w.shown)
        val back = Workspaces.decode(w.encode())
        assertEquals(w, back)
        assertEquals("desk/t5", back.switchTo(1).shown.focusedAddress())
        assertEquals(w, w.switchTo(10))
        val zoomed = Workspaces().update { Layouts.zoom(ownersExample()) }
        assertEquals(zoomed, Workspaces.decode(zoomed.encode()))
    }

    @Test
    fun `the old one-level save, garbage or a broken structure start fresh and never throw (D138)`() {
        val old = """{"list":[{"panes":[{"tabs":["server/t5","nas/t8"],"active":1},{"tabs":["desk/t11"],"active":0}],"focus":1}],"current":0}"""
        assertEquals(Workspaces(), Workspaces.decode(old))
        assertEquals(Workspaces(), Workspaces.decode("""{"list":[{"panes":[],"focus":0}],"current":0}"""))
        assertEquals(Workspaces(), Workspaces.decode("{not json"))
        assertEquals(Workspaces(), Workspaces.decode(""))
        assertEquals(Workspaces(), Workspaces.decode(null))
        assertEquals(Workspaces(), Workspaces.decode("""{"list":[],"current":0}"""))

        val good = Workspaces(listOf(ownersExample())).encode()
        assertNotNull(Workspaces.decode(good).shown.groups.singleOrNull { it.tabs.single().panes.size == 2 })
        assertTrue("\"ratio\":0.33333334" in good)
        val broken = listOf(
            good.replace("\"ratio\":0.33333334", "\"ratio\":0.95"), // a ratio past the limit
            good.dropLast(1) + ",\"current\":4}", // a workspace that is not there
            good.replace("\"next\":", "\"next\":1,\"x\":"), // ids at or past the next free one
            good.replaceFirst("\"focus\":", "\"focus\":99,\"y\":"), // a focus on a pane that is not there
        )
        broken.forEach { assertEquals(Workspaces(), Workspaces.decode(it), it) }

        // Hand-made structures: a tree missing a group, a duplicate id, a zoom off the focus, too many panes.
        fun one(l: Layout) = Workspaces.decode(Workspaces(listOf(l)).encode())
        val l = ownersExample()
        assertEquals(Workspaces(), one(l.copy(tree = Node.Leaf(l.groups.first().id))))
        assertEquals(Workspaces(), one(l.copy(groups = l.groups.map { it.copy(id = l.groups.first().id) })))
        val zoomOff = l.copy(groups = l.groups.map { g -> g.copy(tabs = g.tabs.map { t -> if (t.panes.size == 2) t.copy(zoom = t.panes.first { it.id != t.focus }.id) else t }) })
        assertEquals(Workspaces(), one(zoomOff))
        var crowded = empty
        repeat(Layouts.MAX_PANES - 1) { crowded = Layouts.splitPane(crowded, Side.DOWN) }
        val tab = crowded.focused.current
        val extra = Pane(crowded.next)
        val over = crowded.copy(
            groups = listOf(crowded.focused.copy(tabs = listOf(tab.copy(panes = tab.panes + extra, tree = tab.tree.split(tab.focus, extra.id, Side.DOWN))))),
            next = crowded.next + 1,
        )
        assertEquals(Workspaces(), one(over))
        assertEquals(crowded, one(crowded).shown)
    }

    @Test
    fun `keys - one table for every desk shortcut (D132 to D138)`() {
        val expected = mapOf(
            "Ctrl+Shift+T" to Command.NewTab,
            "Ctrl+Shift+E" to Command.SplitPane(Side.RIGHT),
            "Ctrl+Shift+O" to Command.SplitPane(Side.DOWN),
            "Ctrl+Alt+E" to Command.SplitGroup(Side.RIGHT),
            "Ctrl+Alt+O" to Command.SplitGroup(Side.DOWN),
            "Alt+H" to Command.Focus(Side.LEFT),
            "Alt+J" to Command.Focus(Side.DOWN),
            "Alt+K" to Command.Focus(Side.UP),
            "Alt+L" to Command.Focus(Side.RIGHT),
            "Ctrl+Shift+W" to Command.ClosePane,
            "Ctrl+Shift+ENTER" to Command.Zoom,
            "Ctrl+TAB" to Command.CycleTab(1),
            "Ctrl+Shift+TAB" to Command.CycleTab(-1),
            "Ctrl+Shift+RIGHT_BRACKET" to Command.CycleTab(1),
            "Ctrl+Shift+LEFT_BRACKET" to Command.CycleTab(-1),
            "Alt+1" to Command.TabAt(1),
            "Alt+9" to Command.TabAt(9),
            "Ctrl+1" to Command.Workspace(1),
            "Ctrl+9" to Command.Workspace(9),
            "Ctrl+SLASH" to Command.ShowKeys,
            "Ctrl+Shift+EQUALS" to Command.EvenSizes,
        )
        expected.forEach { (chord, command) -> assertEquals(command, Keymap.chords[chord], chord) }
        assertEquals(17 + 2 * 9, Keymap.chords.size)
        assertNull(Keymap.chords["T"]) // a plain letter is typing

        var w = Workspaces().update { Layouts.direct(it, "a/t1")!! }
        w = Keymap.run(w, Command.SplitGroup(Side.RIGHT))
        assertEquals(2, w.shown.groups.size)
        w = Keymap.run(w, Command.Focus(Side.LEFT))
        assertEquals("a/t1", w.shown.focusedAddress())
        w = Keymap.run(w, Command.SplitPane(Side.DOWN))
        assertEquals(2, w.shown.focused.current.panes.size)
        w = Keymap.run(w, Command.Zoom)
        assertNotNull(w.shown.focused.current.zoom)
        w = Keymap.run(w, Command.ClosePane)
        assertEquals(1, w.shown.focused.current.panes.size)
        w = Keymap.run(w, Command.NewTab)
        assertEquals(2, w.shown.focused.tabs.size)
        assertEquals("a/t1", Keymap.run(w, Command.CycleTab(1)).shown.focusedAddress())
        assertEquals("a/t1", Keymap.run(w, Command.TabAt(1)).shown.focusedAddress())
        assertEquals(1, Keymap.run(w, Command.Workspace(2)).current)
    }
}
