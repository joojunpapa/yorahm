package com.yorahm

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.yorahm.core.hc.WeekUsage
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.CodexQuotaView
import com.yorahm.core.layout.SpawnPlace
import com.yorahm.core.layout.Command
import com.yorahm.core.layout.Group
import com.yorahm.core.layout.KeyHelp
import com.yorahm.core.layout.Keymap
import com.yorahm.core.layout.PickerKey
import com.yorahm.core.layout.Layout
import com.yorahm.core.layout.Layouts
import com.yorahm.core.layout.Pane
import com.yorahm.core.layout.Place
import com.yorahm.core.layout.Workspaces
import com.yorahm.ui.Corner
import com.yorahm.ui.KeysDialog
import com.yorahm.ui.Gap
import com.yorahm.ui.SctType
import com.yorahm.ui.SessionList
import com.yorahm.ui.Tokens
import com.yorahm.watch.SessionControl
import com.yorahm.watch.Supervisor
import com.yorahm.watch.WatchState
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource

/** Wide enough for the sidebar and panes (DeX, tablets — D36); a phone keeps one screen at a time. */
val DESK_MIN_WIDTH = 840.dp

/**
 * The wide screen in two levels (D138): the session list as a sidebar; tab groups — each with its own tab strip —
 * split right, left, down or up; inside a tab, panes split the same ways, one conversation each. Opening a session
 * already shown jumps to it; an empty focused pane, or a lone group, takes it at once; otherwise a placement picker
 * asks which group — and keeps working while it is up: another session in the sidebar takes its place (hcl, D45).
 * Keys = [Keymap].
 */
@Composable
fun Desk(
    app: SctApp,
    sup: Supervisor,
    control: SessionControl,
    state: WatchState,
    now: Long,
    started: Boolean,
    usage: WeekUsage?,
    quota: CodexQuotaView,
    showQuota: Boolean,
    refreshingQuota: Boolean,
    refreshQuota: () -> Unit,
    agyQuota: AgyQuotaView,
    showAgyQuota: Boolean,
    refreshingAgyQuota: Boolean,
    refreshAgyQuota: () -> Unit,
    t: Tokens,
    requested: String?,
    onRequestTaken: () -> Unit,
    onNew: () -> Unit,
    onEnd: (String) -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var ws by remember { mutableStateOf(app.store.workspaces()) }
    LaunchedEffect(ws) { app.store.saveWorkspaces(ws) } // D34: the whole layout comes back next time
    val layout = ws.shown
    fun change(f: (Layout) -> Layout) { ws = ws.update(f) }
    // D99: exactly the sessions drawn stay quiet. Set after the panes' own add and remove (side effects run last),
    // because a session and its subagent can both be on screen and one of them leaving must not unquiet the other.
    SideEffect { app.viewing = if (started) Layouts.visible(layout).map { it.substringBefore('#') }.toSet() else emptySet() }

    // D144: a session started with a sct.place label goes beside its parent, once. Only within a while of its start:
    // one from before the app was away (or reinstalled) is not pulled back in.
    LaunchedEffect(state.sessions) {
        val placed = app.store.placedChildren()
        val nowMs = System.currentTimeMillis()
        val newly = mutableSetOf<String>()
        for (s in state.sessions.values) {
            if (!s.alive || s.address in placed) continue
            val place = SpawnPlace.of(s.labels) ?: continue
            val parent = s.parent ?: continue
            if (nowMs - (s.createdMs ?: continue) > SPAWN_WINDOW_MS) continue
            val next = Layouts.spawn(ws.shown, parent, s.address, place) ?: continue
            ws = ws.update { next }
            newly += s.address
        }
        if (newly.isNotEmpty()) app.store.setPlacedChildren((placed + newly).filter { it in state.sessions }.toSet())
    }

    var placing by remember { mutableStateOf<String?>(null) } // the session the picker is placing
    // The group lit in the picker, by id: keys and the strips' × still work under it, so groups may go or reorder.
    var pickerHover by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(placing) { pickerHover = null }
    // DeX can hand Esc to the app as Back: with the picker up, Back closes the picker, not the app (2026-12-18, phone).
    androidx.activity.compose.BackHandler(enabled = placing != null) { placing = null }
    fun place(address: String, group: Int) { change { Layouts.open(it, address, Place.In(group)) }; placing = null }
    fun request(address: String) {
        val direct = Layouts.direct(layout, address)
        if (direct != null) { change { direct }; placing = null } else placing = address
    }
    LaunchedEffect(requested) { requested?.let { request(it); onRequestTaken() } }

    // Dragging (D131): what and where, and the groups' rectangles to drop on. The handlers are kept by the drag
    // sources from their first composition, so they read the state, never this composition's values.
    var dragged by remember { mutableStateOf<Dragged?>(null) }
    var dragAt by remember { mutableStateOf(Offset.Zero) }
    val groupRects = remember { mutableStateMapOf<Int, Rect>() }
    fun dropTarget(d: Dragged, at: Offset): Place? {
        val l = ws.shown
        val (group, r) = groupRects.entries.firstOrNull { (id, r) -> l.groups.any { it.id == id } && r.contains(at) } ?: return null
        // A session already on screen is only jumped to (D34): light the group it is in, not a place it will not go.
        if (d is Dragged.Session) Layouts.find(l, d.address)?.let { return Place.In(it.group) }
        val place = Layouts.dropPlace(l, group, (at.x - r.left) / r.width, (at.y - r.top) / r.height)
        return place.takeUnless { d is Dragged.Tab && Layouts.moveTab(l, d.id, it) == l } // nothing would move: nothing to light
    }
    val startDrag: (Dragged, Offset) -> Unit = { d, at -> dragged = d; dragAt = at }
    val moveDrag: (Offset) -> Unit = { dragAt = it }
    val endDrag: (Boolean) -> Unit = { dropped ->
        val d = dragged
        if (dropped && d != null) dropTarget(d, dragAt)?.let { into ->
            when (d) {
                is Dragged.Session -> change { Layouts.open(it, d.address, into) }
                is Dragged.Tab -> change { Layouts.moveTab(it, d.id, into) }
            }
            placing = null
        }
        dragged = null
    }
    val target = dragged?.let { dropTarget(it, dragAt) }

    val keys = remember { FocusRequester() }
    // The shortcuts listen on the root, so something under it must hold the keyboard. A focused input box loses it
    // when its pane is split, zoomed or left alone by a close (moved content drops focus): the root takes it back.
    var holding by remember { mutableStateOf(false) }
    LaunchedEffect(holding) { if (!holding) runCatching { keys.requestFocus() } }
    var showKeys by remember { mutableStateOf(false) }
    /** While the picker is up, plain digits, arrows, Enter and Esc are its own ([Keymap.picker]). */
    fun pickerKey(chord: String, address: String): Boolean {
        val choices = Layouts.choices(layout)
        when (Keymap.picker[chord]) {
            PickerKey.CANCEL -> placing = null
            PickerKey.CHOOSE -> pickerHover?.takeIf { it in choices }?.let { place(address, it) }
            PickerKey.PREVIOUS -> pickerHover = Layouts.stepChoice(layout, pickerHover, -1)
            PickerKey.NEXT -> pickerHover = Layouts.stepChoice(layout, pickerHover, 1)
            null -> {
                val digit = chord.toIntOrNull()?.takeIf { it in 1..Keymap.PICKER_DIGITS } ?: return false
                choices.getOrNull(digit - 1)?.let { place(address, it) }
            }
        }
        return true
    }
    fun onKey(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        val chord = chordOf(e)
        placing?.let { if (pickerKey(chord, it)) return true }
        val command = Keymap.chords[chord] ?: return false
        if (command == Command.ShowKeys) showKeys = true
        ws = Keymap.run(ws, command)
        if (command is Command.Workspace) placing = null
        return true
    }

    Box(modifier.onPreviewKeyEvent(::onKey).onFocusChanged { holding = it.hasFocus }.focusRequester(keys).focusable()) {
        Row(Modifier.fillMaxSize()) {
            SessionList(
                state, now, t, usage, app.store.usageDisplay,
                quota, showQuota, refreshingQuota, refreshQuota,
                agyQuota, showAgyQuota, refreshingAgyQuota, refreshAgyQuota,
                onOpen = ::request, onNew = onNew, onEnd = onEnd, onSettings = onSettings,
                modifier = Modifier.width(SIDEBAR).fillMaxHeight(),
                rowModifier = { address -> Modifier.dragSource(Dragged.Session(address), startDrag, moveDrag, endDrag) },
                holdWhileHovered = true, menuOnHover = true, background = t.raised,
                donePreview = app.store.donePreview,
            )
            val outlined = Layouts.paneBounds(layout).size > 1
            val drawPane = rememberUpdatedState<@Composable (Pane, Group) -> Unit> { pane, group ->
                PaneView(
                    app, sup, control, state, now, started, t, quota, refreshQuota, agyQuota, refreshAgyQuota, pane, outlined = outlined && pane.id == layout.focusedPane,
                    onFocus = { change { Layouts.focusPane(it, pane.id) } },
                    onSwap = { next -> change { Layouts.swap(it, pane.id, next) } },
                    onEnd = onEnd,
                    menu = paneEntries(
                        canSplit = Layouts.canSplitPane(layout, pane.id), canZoom = Layouts.canZoom(layout, pane.id),
                        zoomed = group.current.zoom == pane.id,
                        onSplit = { side -> change { Layouts.splitPane(it, side, pane.id) } },
                        onZoom = { change { Layouts.zoom(it, pane.id) } },
                        onEven = { change { Layouts.evenSizes(it) } },
                        onClose = { change { Layouts.closePane(it, pane.id) } },
                        onKeys = { showKeys = true },
                    ),
                )
            }
            // Ids are per workspace (each counts its own), so another workspace starts with slots of its own.
            val panes = remember(ws.current) { PaneSlots(drawPane) }
            SideEffect { panes.keep(layout.groups.flatMap { g -> g.tabs.flatMap { tab -> tab.panes.map { it.id } } }.toSet()) }
            SplitView(layout.tree, t, { path, ratio -> change { Layouts.resizeGroups(it, path, ratio) } }, Modifier.weight(1f).fillMaxHeight()) { id ->
                val group = layout.group(id)
                GroupView(
                    group, state, t, tinted = id == layout.focus && layout.groups.size > 1, target = target,
                    onRect = { groupRects[id] = it },
                    onSelectTab = { tab -> change { Layouts.selectTab(it, tab) } },
                    onCloseTab = { tab -> change { Layouts.closeTab(it, tab) } },
                    onNewTab = { change { Layouts.newTab(it, id) } },
                    dragTab = { tab -> Modifier.dragSource(Dragged.Tab(tab), startDrag, moveDrag, endDrag) },
                    onResizePanes = { tab, path, ratio -> change { Layouts.resizePanes(it, tab, path, ratio) } },
                ) { pane -> panes.of(pane.id)(pane, group) }
            }
        }
        placing?.let { address ->
            PlacePicker(
                layout, state.sessions[address]?.name ?: address, pickerHover, t,
                onHover = { pickerHover = it },
                onPick = { group -> place(address, group) },
                onCancel = { placing = null },
                modifier = Modifier.align(Alignment.Center),
            )
        }
        dragged?.let { d ->
            val label = when (d) {
                is Dragged.Session -> state.sessions[d.address]?.name ?: d.address
                is Dragged.Tab -> layout.groups.flatMap { it.tabs }.firstOrNull { it.id == d.id }?.let { tabName(it, state) }
            }
            label?.let {
                Text(
                    it,
                    Modifier.offset { IntOffset(dragAt.x.roundToInt() + 12, dragAt.y.roundToInt() + 12) }
                        .background(t.text, Corner.control).padding(horizontal = Gap.m, vertical = 6.dp),
                    color = t.background, style = SctType.sub,
                )
            }
        }
        WorkspaceBadge(ws, t, Modifier.align(Alignment.BottomStart).padding(8.dp))
        if (showKeys) KeysDialog(t) { showKeys = false }
    }
}

private val SIDEBAR = 320.dp

/**
 * One movable content per pane id (D138): drawn wherever its pane is now, a pane keeps its composition — the draft,
 * the scroll, the transcript feed — while a split, a zoom or a close rebuilds the trees around it. Each slot draws
 * through [draw], read when drawn, so it always has this composition's values.
 */
private class PaneSlots(private val draw: State<@Composable (Pane, Group) -> Unit>) {
    private val slots = mutableMapOf<Int, @Composable (Pane, Group) -> Unit>()

    fun of(pane: Int): @Composable (Pane, Group) -> Unit =
        slots.getOrPut(pane) { movableContentOf { p: Pane, g: Group -> draw.value(p, g) } }

    /** Forgets the panes that are gone: ids are never reused, so theirs would never be drawn again. */
    fun keep(panes: Set<Int>) { slots.keys.retainAll(panes) }
}

@Composable
private fun WorkspaceBadge(ws: Workspaces, t: Tokens, modifier: Modifier) {
    if (ws.list.size < 2) return
    Text(
        stringResource(R.string.workspace_badge, ws.current + 1, ws.list.size, KeyHelp.keysOf(Command.Workspace(1)).orEmpty()),
        modifier.background(t.raisedHigh, Corner.pill).padding(horizontal = Gap.m, vertical = Gap.xs), color = t.muted, style = SctType.tiny,
    )
}

/** D144: how long after its start a labelled session is still put beside its parent. */
private const val SPAWN_WINDOW_MS = 10 * 60_000L
