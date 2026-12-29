package com.yorahm.core.layout

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Wide-screen window management in two levels (D138, the shape Orca uses): tab groups — rectangles, each with its own
 * tab strip — tile the screen in a split tree; inside a tab, panes tile it in a second split tree, one session per
 * pane. A pane holds a session address (`host/tN`, or `host/tN#agentId` for a subagent, D22) or null — empty, it
 * says where to pick one from. Pure data and moves, so the rules are tested here and the screen only draws them.
 *
 * Groups, tabs and panes share one id counter per layout ([Layout.next]), so the screen can key state by id.
 */
@Serializable
data class Pane(val id: Int, val address: String? = null)

/** Panes in [tree]; [focus] has the keyboard; [zoom], when set, is the one pane drawn (always the focused one). */
@Serializable
data class Tab(val id: Int, val panes: List<Pane>, val tree: Node, val focus: Int, val zoom: Int? = null) {
    val focused: Pane get() = pane(focus)
    val shown: List<Pane> get() = zoom?.let { listOf(pane(it)) } ?: panes

    fun pane(id: Int): Pane = panes.first { it.id == id }
}

/** One rectangle with a tab strip; [active] = the tab id shown. */
@Serializable
data class Group(val id: Int, val tabs: List<Tab>, val active: Int) {
    val current: Tab get() = tab(active)

    fun tab(id: Int): Tab = tabs.first { it.id == id }
}

/** One workspace (D33): the groups in [tree], the one with the keyboard ([focus]), and the next free id. */
@Serializable
data class Layout(val groups: List<Group>, val tree: Node, val focus: Int, val next: Int) {
    val focused: Group get() = group(focus)
    val focusedPane: Int get() = focused.current.focus

    fun group(id: Int): Group = groups.first { it.id == id }

    companion object {
        /** One group with one empty tab. */
        fun empty(): Layout = Layout(listOf(groupOf(1, Layouts.tabOf(2, null))), Node.Leaf(1), focus = 1, next = 4)
    }
}

private fun groupOf(id: Int, tab: Tab) = Group(id, listOf(tab), tab.id)

/** Where a pane is: its group, tab and own id. */
data class Spot(val group: Int, val tab: Int, val pane: Int)

/** Where a session or a dragged tab goes. */
sealed interface Place {
    val group: Int

    /** Into that group: its empty focused pane, else a new tab. */
    data class In(override val group: Int) : Place

    /** A new group on [side] of [group]. */
    data class Beside(override val group: Int, val side: Side) : Place
}

/** What a [Place] does, so the screen can light up where it will really land (hcl, D45 → D34). */
sealed interface Landing {
    /** Fills the group's empty focused pane (light that pane only). */
    data class Fill(val group: Int, val pane: Int) : Landing

    /** A new tab in the group (light the whole group). */
    data class NewTab(val group: Int) : Landing

    /** A new group on [side] of [group]. */
    data class NewGroup(val group: Int, val side: Side) : Landing
}

object Layouts {
    const val MAX_GROUPS = 6
    const val MAX_PANES = 4
    const val DROP_BAND = 0.18f

    /**
     * Where [address] is shown, if anywhere in this workspace — a session also where one of its subagents is (D22):
     * opening it elsewhere would put it in two panes as soon as that one goes back from the subagent.
     */
    fun find(layout: Layout, address: String): Spot? =
        spots(layout).firstOrNull { (_, p) -> p.address == address || p.address?.substringBefore('#') == address }?.first

    /** Where the pane [pane] is. */
    fun spotOf(layout: Layout, pane: Int): Spot? = spots(layout).firstOrNull { (s, _) -> s.pane == pane }?.first

    /**
     * D34·D138: a session already shown is jumped to, never opened twice; an empty focused pane takes it; with one
     * group there is nothing to choose, so it becomes a tab there. Null = ask the picker.
     */
    fun direct(layout: Layout, address: String): Layout? {
        find(layout, address)?.let { return select(layout, it) }
        val fills = layout.focused.current.focused.address == null
        return if (fills || layout.groups.size == 1) open(layout, address, Place.In(layout.focus)) else null
    }

    fun landing(layout: Layout, place: Place): Landing = when (place) {
        is Place.In -> layout.group(place.group).current.let { t -> if (t.focused.address == null) Landing.Fill(place.group, t.focus) else Landing.NewTab(place.group) }
        is Place.Beside -> if (canSplitGroup(layout)) Landing.NewGroup(place.group, place.side) else landing(layout, Place.In(place.group))
    }

    /** The picker's choices: every group, in reading order (rows top to bottom, each left to right). */
    fun choices(layout: Layout): List<Int> =
        layout.tree.bounds().entries.sortedWith(compareBy<Map.Entry<Int, Bounds>>({ (it.value.top * 1000).roundToInt() }, { it.value.left })).map { it.key }

    /**
     * The picker's arrows: the choice [step] on from the [lit] group, stopping at the ends; with none lit — or the lit
     * group gone while the picker was up — the first going forward, the last going back.
     */
    fun stepChoice(layout: Layout, lit: Int?, step: Int): Int {
        val choices = choices(layout)
        val at = choices.indexOf(lit)
        return choices[if (at < 0) (if (step > 0) 0 else choices.lastIndex) else (at + step).coerceIn(0, choices.lastIndex)]
    }

    /** Opens [address] at [place] (jumping instead if it is already shown) and gives it the keyboard. */
    fun open(layout: Layout, address: String, place: Place): Layout {
        find(layout, address)?.let { return select(layout, it) }
        if (!layout.has(place.group)) return layout
        return when (val l = landing(layout, place)) {
            is Landing.Fill -> focusPane(swap(layout, l.pane, address), l.pane)
            is Landing.NewTab -> addTab(layout, l.group, address)
            is Landing.NewGroup -> addGroup(layout.copy(next = layout.next + 2), l.group, l.side, tabOf(layout.next, address))
        }
    }

    /** Gives [spot] the keyboard: its group, its tab shown, that pane focused (a zoom hiding it ends). */
    fun select(layout: Layout, spot: Spot): Layout =
        layout.withGroup(spot.group) { g ->
            g.withTab(spot.tab) { t -> t.copy(focus = spot.pane, zoom = t.zoom?.takeIf { it == spot.pane }) }.copy(active = spot.tab)
        }.copy(focus = spot.group)

    fun focusPane(layout: Layout, pane: Int): Layout = spotOf(layout, pane)?.let { select(layout, it) } ?: layout

    fun selectTab(layout: Layout, tab: Int): Layout {
        val g = groupOfTab(layout, tab) ?: return layout
        return select(layout, Spot(g.id, tab, g.tab(tab).focus))
    }

    /** Alt+N: tab N (1-based) of the focused group, if there is one. */
    fun selectTabAt(layout: Layout, n: Int): Layout = layout.focused.tabs.getOrNull(n - 1)?.let { selectTab(layout, it.id) } ?: layout

    /** Ctrl+Tab / Ctrl+Shift+Tab: the next or previous tab of the focused group, round. */
    fun cycleTab(layout: Layout, delta: Int): Layout {
        val g = layout.focused
        val i = g.tabs.indexOfFirst { it.id == g.active }
        return selectTab(layout, g.tabs[Math.floorMod(i + delta, g.tabs.size)].id)
    }

    /** Ctrl+Shift+T or a strip's +: an empty tab in [group]. */
    fun newTab(layout: Layout, group: Int = layout.focus): Layout = if (layout.has(group)) addTab(layout, group, null) else layout

    fun canSplitGroup(layout: Layout): Boolean = layout.groups.size < MAX_GROUPS

    /** A new group with one empty tab on [side] of [group], focused; refused (unchanged) at [MAX_GROUPS]. */
    fun splitGroup(layout: Layout, side: Side, group: Int = layout.focus): Layout =
        if (!canSplitGroup(layout) || !layout.has(group)) layout else addGroup(layout.copy(next = layout.next + 2), group, side, tabOf(layout.next, null))

    fun canSplitPane(layout: Layout, pane: Int = layout.focusedPane): Boolean =
        spotOf(layout, pane)?.let { tabAt(layout, it).panes.size < MAX_PANES } == true

    /** A new empty pane on [side] of [pane] in its tab, focused; refused (unchanged) at [MAX_PANES]. Ends a zoom. */
    fun splitPane(layout: Layout, side: Side, pane: Int = layout.focusedPane): Layout {
        val spot = spotOf(layout, pane)?.takeIf { canSplitPane(layout, pane) } ?: return layout
        val added = Pane(layout.next)
        val split = layout.withGroup(spot.group) { g ->
            g.withTab(spot.tab) { t -> t.copy(panes = t.panes + added, tree = t.tree.split(pane, added.id, side), zoom = null) }
        }
        return focusPane(split.copy(next = layout.next + 1), added.id)
    }

    /**
     * D144: [child], started by [parent] with a `yorahm.place` label, beside its parent — a split of the parent's pane, a
     * tab in its group, or a new group beside it. Past [MAX_PANES] / [MAX_GROUPS] it becomes a tab in the parent's
     * group. A new tab is not brought to the front and the keyboard stays where it was: the child arrives while the
     * person is still with what they were doing. Null when the parent is not on this layout or the child already is.
     */
    fun spawn(layout: Layout, parent: String, child: String, place: SpawnPlace): Layout? {
        if (find(layout, child) != null) return null
        val at = find(layout, parent) ?: return null
        val asTab = { l: Layout -> addTab(l, at.group, child, front = false) }
        val placed = when (place) {
            SpawnPlace.RIGHT, SpawnPlace.DOWN ->
                if (!canSplitPane(layout, at.pane)) asTab(layout)
                else splitPane(layout, if (place == SpawnPlace.RIGHT) Side.RIGHT else Side.DOWN, at.pane).let { swap(it, it.focusedPane, child) }
            SpawnPlace.TAB -> asTab(layout)
            SpawnPlace.TAB_RIGHT, SpawnPlace.TAB_DOWN ->
                if (!canSplitGroup(layout)) asTab(layout)
                else addGroup(layout.copy(next = layout.next + 2), at.group, if (place == SpawnPlace.TAB_RIGHT) Side.RIGHT else Side.DOWN, tabOf(layout.next, child))
        }
        // The parent's tab keeps the parent as its focused pane (a split focuses the new one), then the keyboard
        // goes back to where it was.
        val parentKept = spotOf(placed, at.pane)?.let { p -> placed.withGroup(p.group) { g -> g.withTab(p.tab) { it.copy(focus = p.pane) } } } ?: placed
        return spotOf(parentKept, layout.focusedPane)?.let { select(parentKept, it) } ?: parentKept
    }

    /** Closes a pane: its parent split collapses, and a tab left without panes closes (see [closeTab]). Ends a zoom. */
    fun closePane(layout: Layout, pane: Int): Layout {
        val spot = spotOf(layout, pane) ?: return layout
        val tab = tabAt(layout, spot)
        val tree = tab.tree.without(pane) ?: return closeTab(layout, spot.tab)
        val focus = if (tab.focus == pane) tab.tree.heir(pane)!! else tab.focus
        return layout.withGroup(spot.group) { g ->
            g.withTab(spot.tab) { t -> t.copy(panes = t.panes.filter { it.id != pane }, tree = tree, focus = focus, zoom = null) }
        }
    }

    /** Closes a tab with its panes; a group left without tabs goes, unless it is the last — that keeps one empty tab. */
    fun closeTab(layout: Layout, tab: Int): Layout {
        val g = groupOfTab(layout, tab) ?: return layout
        val i = g.tabs.indexOfFirst { it.id == tab }
        val tabs = g.tabs.filter { it.id != tab }
        return when {
            // The neighbour that slides into its place (the one after it, or before it when it was last) is shown.
            tabs.isNotEmpty() -> layout.withGroup(g.id) { it.copy(tabs = tabs, active = if (g.active == tab) tabs[min(i, tabs.lastIndex)].id else g.active) }
            layout.groups.size == 1 -> tabOf(layout.next, null).let { fresh -> layout.withGroup(g.id) { groupOf(g.id, fresh) }.copy(next = layout.next + 2) }
            else -> removeGroup(layout, g.id)
        }
    }

    /**
     * Dragging a tab (D131 → D138): into another group — in place of the tab shown there when that is one empty pane,
     * else as its last tab — or out to a new group beside one. An emptied group collapses. Dropping it back in its own
     * group changes nothing.
     */
    fun moveTab(layout: Layout, tab: Int, place: Place): Layout {
        val from = groupOfTab(layout, tab)?.takeIf { layout.has(place.group) } ?: return layout
        if (place.group == from.id && (place is Place.In || from.tabs.size == 1)) return layout
        val moving = from.tab(tab)
        val left = closeTab(layout, tab)
        if (place is Place.Beside && canSplitGroup(left)) return addGroup(left, place.group, place.side, moving)
        if (place.group == from.id) return layout
        return left.withGroup(place.group) { it.taking(moving) }.copy(focus = place.group)
    }

    /**
     * Where a drop lands at ([x], [y]) — shares of [group]'s rectangle (D131 → D138): the outer [DROP_BAND] on the
     * left or right, then at the top or bottom, makes a new group on that side; the middle opens in the group. With no
     * room for another group, everywhere is the middle.
     */
    fun dropPlace(layout: Layout, group: Int, x: Float, y: Float): Place {
        val side = when {
            x < DROP_BAND -> Side.LEFT
            x > 1 - DROP_BAND -> Side.RIGHT
            y < DROP_BAND -> Side.UP
            y > 1 - DROP_BAND -> Side.DOWN
            else -> null
        }
        return if (side != null && canSplitGroup(layout)) Place.Beside(group, side) else Place.In(group)
    }

    fun canZoom(layout: Layout, pane: Int = layout.focusedPane): Boolean = spotOf(layout, pane)?.let { tabAt(layout, it).panes.size > 1 } == true

    /** Ctrl+Shift+Enter: [pane] alone in its tab, or back to all its panes. */
    fun zoom(layout: Layout, pane: Int = layout.focusedPane): Layout {
        val spot = spotOf(layout, pane)?.takeIf { canZoom(layout, pane) } ?: return layout
        val zoomed = tabAt(layout, spot).zoom == pane
        return select(layout, spot).withGroup(spot.group) { g -> g.withTab(spot.tab) { it.copy(zoom = if (zoomed) null else pane) } }
    }

    /**
     * Alt+h/j/k/l: the nearest pane on that side, across groups — one that lines up first, then the closest; between
     * equals, the one its tab last had focused (going back where you came from), then the one nearer the centre line.
     */
    fun moveFocus(layout: Layout, side: Side): Layout {
        val all = paneBounds(layout)
        val here = all[layout.focusedPane] ?: return layout
        val remembered = layout.groups.map { it.current.focus }.toSet()
        val next = all.entries.filter { (id, r) -> id != layout.focusedPane && beyond(here, r, side) }.minWithOrNull(
            compareBy<Map.Entry<Int, Bounds>>(
                { if (overlap(here, it.value, side) > EPSILON) 0 else 1 },
                { (gap(here, it.value, side) / EPSILON).roundToInt() },
                { if (it.key in remembered) 0 else 1 },
                { offset(here, it.value, side) },
            ),
        )
        return next?.let { focusPane(layout, it.key) } ?: layout
    }

    /** Every drawn pane's rectangle: the active tab of each group (its zoomed pane alone, when zoomed). */
    fun paneBounds(layout: Layout): Map<Int, Bounds> = layout.tree.bounds().entries.flatMap { (group, area) ->
        val t = layout.group(group).current
        t.zoom?.let { listOf(it to area) } ?: t.tree.bounds(area).toList()
    }.toMap()

    /** The sessions on screen — what the app keeps quiet while in front (D99). */
    fun visible(layout: Layout): List<String> = layout.groups.flatMap { g -> g.current.shown.mapNotNull { it.address } }

    /** Puts another session in [pane] in place: a subagent's view and back from it (D22). */
    fun swap(layout: Layout, pane: Int, address: String): Layout {
        val spot = spotOf(layout, pane) ?: return layout
        return layout.withGroup(spot.group) { g ->
            g.withTab(spot.tab) { t -> t.copy(panes = t.panes.map { if (it.id == pane) it.copy(address = address) else it }) }
        }
    }

    /** Dragging the divider of the groups' split at [path] (see [withRatio]). */
    fun resizeGroups(layout: Layout, path: List<Int>, ratio: Float): Layout = layout.copy(tree = layout.tree.withRatio(path, ratio))

    /** Dragging the divider of [tab]'s pane split at [path]. */
    fun resizePanes(layout: Layout, tab: Int, path: List<Int>, ratio: Float): Layout {
        val g = groupOfTab(layout, tab) ?: return layout
        return layout.withGroup(g.id) { it.withTab(tab) { t -> t.copy(tree = t.tree.withRatio(path, ratio)) } }
    }

    /** D155: the groups, and the panes in every tab, all equal again along each direction. */
    fun evenSizes(layout: Layout): Layout = layout.copy(
        tree = layout.tree.evened(),
        groups = layout.groups.map { g -> g.copy(tabs = g.tabs.map { it.copy(tree = it.tree.evened()) }) },
    )

    /** A tab with one pane, showing [address] or empty; takes the ids [next] and [next] + 1. */
    internal fun tabOf(next: Int, address: String?) = Tab(next, listOf(Pane(next + 1, address)), Node.Leaf(next + 1), next + 1)

    private fun addTab(layout: Layout, group: Int, address: String?, front: Boolean = true): Layout {
        val tab = tabOf(layout.next, address)
        if (!front) return layout.withGroup(group) { it.copy(tabs = it.tabs + tab) }.copy(next = layout.next + 2)
        return layout.withGroup(group) { it.copy(tabs = it.tabs + tab, active = tab.id) }.copy(focus = group, next = layout.next + 2)
    }

    /** A new group holding [tab] on [side] of [beside], focused; the group takes the id [Layout.next]. Room is the caller's check. */
    private fun addGroup(layout: Layout, beside: Int, side: Side, tab: Tab): Layout {
        val g = groupOf(layout.next, tab)
        return layout.copy(groups = layout.groups + g, tree = layout.tree.split(beside, g.id, side), focus = g.id, next = layout.next + 1)
    }

    private fun removeGroup(layout: Layout, group: Int): Layout = layout.copy(
        groups = layout.groups.filter { it.id != group },
        tree = layout.tree.without(group)!!,
        focus = if (layout.focus == group) layout.tree.heir(group)!! else layout.focus,
    )

    private fun spots(layout: Layout): Sequence<Pair<Spot, Pane>> = sequence {
        for (g in layout.groups) for (t in g.tabs) for (p in t.panes) yield(Spot(g.id, t.id, p.id) to p)
    }

    // A group id from a screen a moment old may be gone: refusing beats a focus on nothing.
    private fun Layout.has(group: Int) = groups.any { it.id == group }

    private fun groupOfTab(layout: Layout, tab: Int): Group? = layout.groups.firstOrNull { g -> g.tabs.any { it.id == tab } }

    private fun tabAt(layout: Layout, spot: Spot): Tab = layout.group(spot.group).tab(spot.tab)

    private fun Layout.withGroup(id: Int, change: (Group) -> Group) = copy(groups = groups.map { if (it.id == id) change(it) else it })

    private fun Group.withTab(id: Int, change: (Tab) -> Tab) = copy(tabs = tabs.map { if (it.id == id) change(it) else it })

    // A new group's blank tab (Ctrl+Alt+E) is there to be filled: a tab brought in takes its place, not a second slot.
    private fun Group.taking(tab: Tab): Group {
        val blank = current.panes.let { it.size == 1 && it[0].address == null }
        return copy(tabs = if (blank) tabs.map { if (it.id == active) tab else it } else tabs + tab, active = tab.id)
    }

    // Moving by direction: [r] lies wholly on [side] of [here]; how far; how much they line up; how far off centre.
    private const val EPSILON = 1e-4f

    private fun beyond(here: Bounds, r: Bounds, side: Side) = when (side) {
        Side.LEFT -> r.right <= here.left + EPSILON
        Side.RIGHT -> r.left >= here.right - EPSILON
        Side.UP -> r.bottom <= here.top + EPSILON
        Side.DOWN -> r.top >= here.bottom - EPSILON
    }

    private fun gap(here: Bounds, r: Bounds, side: Side) = when (side) {
        Side.LEFT -> here.left - r.right
        Side.RIGHT -> r.left - here.right
        Side.UP -> here.top - r.bottom
        Side.DOWN -> r.top - here.bottom
    }

    private fun overlap(here: Bounds, r: Bounds, side: Side) = when (side.direction) {
        Direction.HORIZONTAL -> min(here.bottom, r.bottom) - max(here.top, r.top)
        Direction.VERTICAL -> min(here.right, r.right) - max(here.left, r.left)
    }

    private fun offset(here: Bounds, r: Bounds, side: Side) = when (side.direction) {
        Direction.HORIZONTAL -> abs(here.centerY - r.centerY)
        Direction.VERTICAL -> abs(here.centerX - r.centerX)
    }
}
