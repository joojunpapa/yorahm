package com.yorahm

import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yorahm.core.layout.Group
import com.yorahm.core.layout.Pane
import com.yorahm.core.layout.Place
import com.yorahm.core.layout.Command
import com.yorahm.core.layout.KeyHelp
import com.yorahm.core.layout.Side
import com.yorahm.core.layout.Tab
import com.yorahm.ui.Corner
import com.yorahm.ui.Gap
import com.yorahm.ui.MenuEntry
import com.yorahm.ui.MoreMenu
import com.yorahm.ui.RoundIconButton
import com.yorahm.ui.SctIcons
import com.yorahm.ui.SctType
import com.yorahm.ui.Tokens
import com.yorahm.ui.of
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.CodexQuotaView
import com.yorahm.watch.SessionControl
import com.yorahm.watch.Supervisor
import com.yorahm.watch.WatchState
import androidx.compose.ui.res.stringResource
import com.yorahm.ui.shortcutLabel

/**
 * One tab group (D138): its tab strip, then the active tab's panes in their split tree — only that tab is composed,
 * so the hidden tabs' conversations neither read their transcripts nor count as on screen (D97·D99). [pane] draws one.
 */
@Composable
internal fun GroupView(
    group: Group, state: WatchState, t: Tokens, tinted: Boolean, target: Place?,
    onRect: (Rect) -> Unit, onSelectTab: (Int) -> Unit, onCloseTab: (Int) -> Unit, onNewTab: () -> Unit, dragTab: (Int) -> Modifier,
    onResizePanes: (tab: Int, path: List<Int>, ratio: Float) -> Unit,
    pane: @Composable (Pane) -> Unit,
) {
    Box(Modifier.fillMaxSize().onGloballyPositioned { onRect(it.boundsInRoot()) }) {
        Column(Modifier.fillMaxSize()) {
            TabStrip(group, state, t, tinted, onSelectTab, onCloseTab, onNewTab, dragTab)
            val tab = group.current
            key(tab.id) {
                val zoom = tab.zoom
                if (zoom != null) Box(Modifier.weight(1f).fillMaxWidth()) { pane(tab.pane(zoom)) }
                else SplitView(tab.tree, t, { path, ratio -> onResizePanes(tab.id, path, ratio) }, Modifier.weight(1f).fillMaxWidth()) { pane(tab.pane(it)) }
            }
        }
        DropHighlight(target, group.id, t)
    }
}

/** The session a tab goes by: its focused pane's, else the first one in it. */
private fun Tab.lead(): String? = focused.address ?: panes.firstNotNullOfOrNull { it.address }

/** The name a tab goes by: its [lead] session's, ` · sub` for a subagent, ` +k` for its other panes. */
@Composable
internal fun tabName(tab: Tab, state: WatchState): String {
    val shown = tab.lead()
    val name = shown?.substringBefore('#')?.let { state.sessions[it]?.name ?: it } ?: stringResource(R.string.new_tab)
    val sub = if (shown?.contains('#') == true) " · " + stringResource(R.string.tab_subagent) else ""
    val more = if (tab.panes.size > 1) " +${tab.panes.size - 1}" else ""
    return name + sub + more
}

@Composable
private fun TabStrip(
    group: Group, state: WatchState, t: Tokens, tinted: Boolean,
    onSelect: (Int) -> Unit, onClose: (Int) -> Unit, onNewTab: () -> Unit, dragTab: (Int) -> Modifier,
) {
    // D151: no outlines — the open tab is a raised chip; in the focused group (more than one) it is a step higher still.
    Row(
        Modifier.fillMaxWidth().background(t.background).horizontalScroll(rememberScrollState()).padding(horizontal = Gap.xs, vertical = Gap.xs),
        horizontalArrangement = Arrangement.spacedBy(Gap.xs), verticalAlignment = Alignment.CenterVertically,
    ) {
        group.tabs.forEachIndexed { i, tab ->
            key(tab.id) {
                val active = tab.id == group.active
                val shown = tab.lead()
                Row(
                    // A tab with no session in it has nothing worth carrying elsewhere.
                    (if (shown != null) dragTab(tab.id) else Modifier)
                        .clip(Corner.control)
                        .background(if (!active) Color.Transparent else if (tinted) t.raisedHigh else t.raised)
                        .clickable { onSelect(tab.id) }.padding(start = Gap.m, end = Gap.xs, top = Gap.xs, bottom = Gap.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    shown?.let { state.sessions[it.substringBefore('#')] }?.let { s ->
                        Box(Modifier.width(7.dp).height(7.dp).background(t.of(s.state), Corner.pill))
                    }
                    Text(
                        "${i + 1}  ${tabName(tab, state)}", Modifier.padding(start = 6.dp), color = if (active) t.text else t.muted, style = SctType.sub, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text("×", Modifier.clip(Corner.pill).clickable { onClose(tab.id) }.padding(horizontal = 6.dp), color = t.muted, style = SctType.row)
                }
            }
        }
        RoundIconButton(SctIcons.Plus, stringResource(R.string.new_tab), t, onNewTab, size = 28.dp, fill = null, tint = t.muted)
    }
}

/**
 * One pane: its conversation (no back — a pane has none, D131) or the empty hint, with the pane menu at the top
 * right. A press anywhere in it gives it the keyboard; when there is more than one, the focused one has a thin bar
 * along its top (D151: no outline round it).
 */
@Composable
internal fun PaneView(
    app: SctApp, sup: Supervisor, control: SessionControl, state: WatchState, now: Long, started: Boolean, t: Tokens,
    quota: CodexQuotaView, refreshQuota: () -> Unit, agyQuota: AgyQuotaView, refreshAgyQuota: () -> Unit,
    pane: Pane, outlined: Boolean, onFocus: () -> Unit, onSwap: (String) -> Unit, onEnd: (String) -> Unit, menu: List<MenuEntry>,
) {
    Box(Modifier.fillMaxSize().focusOnPress(pane.id, onFocus)) {
        val address = pane.address
        if (address == null) {
            EmptyPane(t)
            MoreMenu(menu, t, Modifier.align(Alignment.TopEnd).padding(Gap.xs))
        } else key(address) {
            ConversationPane(
                app, sup, control, state, now, started, address, t, quota, refreshQuota, agyQuota, refreshAgyQuota,
                onOpen = onSwap, onBack = null, onEnd = onEnd, paneItems = menu, modifier = Modifier.fillMaxSize(),
            )
        }
        if (outlined) Box(Modifier.fillMaxWidth().height(2.dp).background(t.muted))
    }
}

/**
 * The pane menu (D138): split it right or down, zoom it alone in its tab or back, even all sizes out (D155), close it.
 * A limit greys an item out.
 * D152: each item shows its shortcut, and the last opens the list of them all — names and keys from [KeyHelp].
 */
@Composable
internal fun paneEntries(
    canSplit: Boolean, canZoom: Boolean, zoomed: Boolean,
    onSplit: (Side) -> Unit, onZoom: () -> Unit, onEven: () -> Unit, onClose: () -> Unit, onKeys: () -> Unit,
): List<MenuEntry> {
    val resources = LocalResources.current
    fun entry(c: Command, enabled: Boolean = true, startsGroup: Boolean = false, label: String = resources.getString(shortcutLabel(KeyHelp.label(c))), onClick: () -> Unit) =
        MenuEntry(label, enabled, startsGroup, KeyHelp.keysOf(c), onClick)
    return listOf(
        entry(Command.SplitPane(Side.RIGHT), canSplit) { onSplit(Side.RIGHT) },
        entry(Command.SplitPane(Side.DOWN), canSplit) { onSplit(Side.DOWN) },
        entry(Command.Zoom, canZoom, label = stringResource(if (zoomed) R.string.pane_restore else R.string.pane_zoom), onClick = onZoom),
        entry(Command.EvenSizes, onClick = onEven),
        entry(Command.ClosePane, onClick = onClose),
        entry(Command.ShowKeys, startsGroup = true, onClick = onKeys),
    )
}

@Composable
private fun EmptyPane(t: Tokens) {
    Box(Modifier.fillMaxSize().background(t.background).padding(Gap.l), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.pane_empty_hint), color = t.muted, style = SctType.row, textAlign = TextAlign.Center)
    }
}

/** Where a drop would land in this group (D131 → D138): the half on that side for a new group, the whole of it for the middle. */
@Composable
private fun DropHighlight(target: Place?, group: Int, t: Tokens) {
    if (target?.group != group) return
    Box(Modifier.fillMaxSize()) {
        val area = when ((target as? Place.Beside)?.side) {
            null -> Modifier.fillMaxSize()
            Side.LEFT -> Modifier.fillMaxHeight().fillMaxWidth(0.5f).align(Alignment.CenterStart)
            Side.RIGHT -> Modifier.fillMaxHeight().fillMaxWidth(0.5f).align(Alignment.CenterEnd)
            Side.UP -> Modifier.fillMaxWidth().fillMaxHeight(0.5f).align(Alignment.TopCenter)
            Side.DOWN -> Modifier.fillMaxWidth().fillMaxHeight(0.5f).align(Alignment.BottomCenter)
        }
        Box(area.background(t.working.copy(alpha = 0.18f)).border(2.dp, t.working))
    }
}
