package com.yorahm.ui

import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import com.yorahm.core.state.Session
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.ContextGauge
import com.yorahm.core.transcript.FilePaths
import com.yorahm.core.transcript.MarkerKind
import com.yorahm.core.transcript.ToolStep
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.ToolSummary
import com.yorahm.core.state.WorkTime
import com.yorahm.watch.Ability
import com.yorahm.watch.ConversationFeed
import com.yorahm.watch.ConversationView
import com.yorahm.watch.FeedPhase
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import com.yorahm.R
import com.yorahm.core.transcript.NoteKind
import com.yorahm.core.transcript.TranscriptParser
import com.yorahm.watch.ReadingPlace

/**
 * One session as a conversation (D11·D13·D26 — read-only in 3a, D97). Newest at the bottom; scrolling to the top asks
 * for the page before. Tool calls between messages stay folded until tapped.
 */
@Composable
internal fun ConversationScreen(
    address: String,
    session: Session?,
    work: WorkTime?,
    view: ConversationView,
    nowMs: Long,
    prompt: Prompt?,
    busy: Boolean,
    feedback: String?,
    menuOpen: Boolean,
    /** D233: files picked for the next message, and taking one back. */
    attachments: List<com.yorahm.core.input.Attachments.Pending> = emptyList(),
    attachmentStages: Map<String, com.yorahm.core.input.Attachments.Stage> = emptyMap(),
    onTakeBack: (com.yorahm.core.input.Attachments.Pending) -> Unit = {},
    /** D119 D: the menu moves sideways — the key pad offers ← →. */
    sideways: Boolean = false,
    /** D127: the open menu's lines from the terminal, shown above the key pad. */
    menuText: String? = null,
    /** The lines are from before the last key: OK waits until they have been read again. */
    menuStale: Boolean = false,
    /** A part of what it asks may be missing here (D181): it is answered in the terminal view, [onTerminal]. */
    menuHidden: Boolean = false,
    onTerminal: () -> Unit = {},
    onMention: suspend (String) -> List<String> = { emptyList() },
    /** D119: what is suggested while a / command is typed, the first of it first. */
    slashNames: List<String> = emptyList(),
    t: Tokens,
    actions: ConversationActions,
    onBack: () -> Unit,
    /** A pane on a wide screen has no back (D131), unless it shows a subagent. */
    showBack: Boolean = true,
    onOlder: () -> Unit,
    /** Ending the session, for the last of the ⋯, or that it cannot be ended from here ([endEntry]); null where that is no matter of this conversation. */
    end: MenuEntry?,
    /** D138: a wide screen's pane — its menu items, put before the session's own in the header's ⋯ (D151). */
    paneItems: List<MenuEntry>? = null,
    /** D103: the model · effort button; null while the session is not idle. */
    onModelEffort: (() -> Unit)?,
    modelEffort: String?,
    contextLeft: Int?,
    /** What there is to do here. */
    can: Set<Ability>,
    /** D22: a subagent's transcript — read only, no input, no model buttons; [title] says which. */
    readOnly: Boolean = false,
    title: String? = null,
    onSubagents: (() -> Unit)? = null,
    /** D157 B: the "changed format" badge was pressed — which lines, and their shapes to copy. */
    onUnreadable: (() -> Unit)? = null,
    /** D14: a file path in the conversation was tapped — fetch it to the phone. */
    /** D14·D112: open, save and picture the files a conversation names. */
    files: FileHooks = FileHooks.None,
    /** D149: counts the person's sends — each one takes the conversation to the newest. */
    sent: Int = 0,
    /** Where the person reads: it outlives this screen where the phone is turned. */
    place: ReadingPlace = remember(address) { ReadingPlace() },
    draft: String = "",
    onDraft: (String) -> Unit = {},
    onAttach: (AttachFrom) -> Unit = {},
    modifier: Modifier = Modifier,
    extraMenu: List<MenuEntry> = emptyList(),
    /** What is left of the account it runs on, over the conversation: one line, and more of it once that is tapped. */
    limits: ChatUsage? = null,
    emptyContent: (@Composable () -> Unit)? = null,
    readOnlyNote: String? = null,
) {
    var usageExpanded by rememberSaveable(address) { mutableStateOf(false) }
    Column(modifier.background(t.background)) {
        val subagents: (@Composable () -> Unit)? = if (!readOnly && view.subagents.isNotEmpty() && onSubagents != null) {
            { SubagentsChip(view, t, onSubagents) }
        } else null
        val model: (@Composable () -> Unit)? = if (!readOnly) modelEffort?.let { { HeadChip(it, t, Leads.DOWN, onClick = onModelEffort) } } else null // pressable while the session is idle (D103, D151)
        val left: (@Composable () -> Unit)? = if (!readOnly) contextLeft?.let { { ContextLeft(it, t) } } else null
        val usage: (@Composable () -> Unit)? = limits?.let {
            {
                HeadChip(
                    it.summary, t, if (usageExpanded) Leads.UP else Leads.DOWN,
                    onClickLabel = stringResource(if (usageExpanded) R.string.codex_quota_collapse else R.string.codex_quota_expand),
                ) { usageExpanded = !usageExpanded }
            }
        }
        // D151: End can't be undone — behind ⋯, after the pane's own items on a wide screen.
        val menu = paneItems.orEmpty() + extraMenu + listOfNotNull(end?.copy(startsGroup = !paneItems.isNullOrEmpty()))
        if (paneItems != null) {
            // D138 desk pane: one line that wraps only when the pane is narrow — the conversation gets the height
            // (2026-12-03, on DeX: four stacked lines over every pane).
            DeskTopBar(address, session, view, t, onBack.takeIf { showBack }, title, menu, listOfNotNull(model, left, usage, subagents), onUnreadable)
        } else {
            TopBar(address, session, view, t, onBack.takeIf { showBack }, title, menu, onUnreadable)
            val chips = listOfNotNull(model, left, usage, subagents)
            if (chips.isNotEmpty()) FlowRow(
                Modifier.fillMaxWidth().padding(start = 56.dp, end = Gap.l, bottom = Gap.s),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) { chips.forEach { it() } }
        }
        if (limits != null && usageExpanded) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Gap.l, vertical = Gap.xs)
                    .clip(Corner.surface).background(t.raised).padding(horizontal = Gap.m, vertical = Gap.s),
                verticalArrangement = Arrangement.spacedBy(Gap.xs),
            ) {
                for (window in limits.windows) Text(window, color = t.text, style = SctType.meta)
                limits.source?.let { Text(it, color = t.muted, style = SctType.meta) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                view.phase == FeedPhase.NO_CONVERSATION -> Centered(absentText(view.why), t)
                view.items.isEmpty() && view.phase == FeedPhase.LOADING -> Centered(stringResource(R.string.loading), t)
                view.items.isEmpty() && view.phase == FeedPhase.OFFLINE -> Centered(stringResource(R.string.connecting_to, address.substringBefore('/')), t)
                view.items.isEmpty() -> if (emptyContent != null) Box(Modifier.align(Alignment.Center).padding(Gap.l)) { emptyContent() } else Centered(stringResource(R.string.no_conversation_yet), t)
                else -> Messages(view, t, onOlder, files, sent, place)
            }
        }
        if (view.items.isNotEmpty()) when (view.phase) {
            FeedPhase.OFFLINE -> Text(stringResource(R.string.feed_offline), Modifier.padding(horizontal = Gap.l, vertical = Gap.xs), color = t.muted, style = SctType.meta)
            // D148: what was kept shows at once; the rest joins it once the machine answers.
            FeedPhase.LOADING -> Text(stringResource(R.string.feed_loading), Modifier.padding(horizontal = Gap.l, vertical = Gap.xs), color = t.muted, style = SctType.meta)
            else -> Unit
        }
        if (!readOnly) ConversationInput(session, work, prompt, nowMs, busy, feedback, menuOpen, t, actions, draft, onDraft, onAttach, sideways, slashNames, menuText, onMention, can, attachments = attachments, attachmentStages = attachmentStages, onTakeBack = onTakeBack, menuStale = menuStale, menuHidden = menuHidden, onTerminal = onTerminal)
        else {
            readOnlyNote?.let { Text(it, Modifier.padding(Gap.s), color = t.muted, style = SctType.meta) }
            feedback?.let { Text(it, Modifier.padding(Gap.s), color = t.error, style = SctType.meta) }
        }
    }
}

@Composable
private fun SubagentsChip(view: ConversationView, t: Tokens, onSubagents: () -> Unit) {
    val running = view.subagents.count { !it.finished }
    HeadChip(
        stringResource(R.string.subagents_n, view.subagents.size) + if (running > 0) " · " + stringResource(R.string.subagents_running_n, running) else "",
        t, Leads.ASIDE, onClick = onSubagents,
    )
}

/** D83: room before the agent compacts on its own; red at 5% or less (the warning while in front). */
@Composable
private fun ContextLeft(left: Int, t: Tokens) {
    val warn = left <= ContextGauge.WARN_AT
    HeadChip(stringResource(R.string.context_left, left) + if (warn) " — " + stringResource(R.string.context_soon) else "", t, color = if (warn) t.blocked else t.text)
}

/** What a tap on a chip does, as its arrow says it: something opens below it, it is open, or another screen comes. */
private enum class Leads(val degrees: Float) { DOWN(0f), UP(180f), ASIDE(-90f) }

/**
 * All that stands over a conversation is one of these, in one look (2026-12-26): each had an arrow, a letter size and a ground of its own. With an arrow it
 * can be tapped. One that cannot be tapped just now keeps its arrow, paler, so that nothing moves each time the agent begins to work.
 */
@Composable
private fun HeadChip(text: String, t: Tokens, leads: Leads? = null, color: androidx.compose.ui.graphics.Color = t.text, onClickLabel: String? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.clip(Corner.pill).background(t.raised).let { m -> onClick?.let { m.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = it) } ?: m }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(Gap.xs), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f, fill = false), color = color, style = SctType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        leads?.let { Icon(SctIcons.Down, contentDescription = null, tint = if (onClick != null) t.muted else t.idle.copy(alpha = 0.5f), modifier = Modifier.size(12.dp).rotate(it.degrees)) }
    }
}

/** The name the person gave the session (2026-12-03) — not Claude Code's own title for the chat. */
private fun shownName(title: String?, session: Session?, address: String) =
    title ?: session?.name?.takeIf { it.isNotBlank() } ?: session?.shown ?: address

/** D26: project · machine, and the persona it runs as. */
@Composable
private fun shownWhere(view: ConversationView, session: Session?, address: String): String {
    val project = (view.cwd ?: session?.cwd)?.substringAfterLast('/')
    val persona = session?.persona?.let { stringResource(R.string.persona_n, it) }
    return listOfNotNull(project, session?.shown ?: address, persona).joinToString(" · ")
}

@Composable
private fun DeskTopBar(
    address: String, session: Session?, view: ConversationView, t: Tokens, onBack: (() -> Unit)?, title: String?,
    menu: List<MenuEntry>, chips: List<@Composable () -> Unit>, onUnreadable: (() -> Unit)?,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Gap.xs, vertical = Gap.xs), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) RoundIconButton(SctIcons.Back, stringResource(R.string.back), t, onBack, size = 32.dp, fill = null)
        else Box(Modifier.size(Gap.s))
        StateDot(session, t)
        FlowRow(
            Modifier.padding(start = Gap.s).weight(1f),
            horizontalArrangement = Arrangement.spacedBy(Gap.m), verticalArrangement = Arrangement.spacedBy(Gap.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shownName(title, session, address), color = t.text, style = SctType.head, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(shownWhere(view, session, address), color = t.muted, style = SctType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
            chips.forEach { it() }
        }
        Unreadable(view, t, onUnreadable)
        MoreMenu(menu, t)
    }
}

@Composable
private fun TopBar(
    address: String, session: Session?, view: ConversationView, t: Tokens, onBack: (() -> Unit)?, title: String?, menu: List<MenuEntry>,
    onUnreadable: (() -> Unit)?,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Gap.s, vertical = Gap.s), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) RoundIconButton(SctIcons.Back, stringResource(R.string.back), t, onBack, size = 40.dp)
        else Box(Modifier.size(Gap.m))
        Column(Modifier.padding(start = Gap.m).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StateDot(session, t)
                Text(
                    shownName(title, session, address), Modifier.padding(start = Gap.s), color = t.text, style = SctType.head,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(shownWhere(view, session, address), color = t.muted, style = SctType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Unreadable(view, t, onUnreadable)
        MoreMenu(menu, t)
    }
}

@Composable
private fun StateDot(session: Session?, t: Tokens) {
    Box(Modifier.size(9.dp).background(session?.state?.let(t::of) ?: t.idle, CircleShape))
}

@Composable
private fun Unreadable(view: ConversationView, t: Tokens, onClick: (() -> Unit)?) {
    if (view.unreadable > 0) Text(
        // D157: "changed format", not "unreadable" — most of these lines are now shown, their words found (2026-12-04).
        pluralStringResource(R.plurals.odd_title, view.unreadable, view.unreadable),
        Modifier.padding(end = Gap.xs).clip(Corner.pill).let { m -> onClick?.let { m.clickable(onClick = it) } ?: m }
            .padding(horizontal = Gap.xs, vertical = Gap.xs),
        color = t.blocked, style = SctType.tiny,
    )
}

/** D157 A: a message read from a line in an unexpected shape — its words are shown, maybe not all of them. */
@Composable
private fun ChangedMark(t: Tokens) {
    Text(stringResource(R.string.format_changed), color = t.blocked, style = SctType.tiny)
}

@Composable
private fun Messages(view: ConversationView, t: Tokens, onOlder: () -> Unit, files: FileHooks, sent: Int, place: ReadingPlace) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val items = view.items
    // D151: a turn's time sits on the copy line of the answer it ends (Paseo's turn footer) — on a line of its own it
    // read as the heading of the next message.
    val endsTurn = remember(items) {
        buildMap { items.zipWithNext { a, b -> if (a is ChatItem.Assistant && b is ChatItem.Took) put(a.key, b) } }
    }
    val folded = remember(endsTurn) { endsTurn.values.mapTo(HashSet()) { it.key } }
    val rows by rememberUpdatedState(items.filter { it.key !in folded })
    // Oldest first, laid out top-down so an opened tool group's fold line can stick to the top while its steps scroll
    // (D109 — sticky headers stick to the start, which reverseLayout puts at the bottom). Short chats sit at the bottom.
    var expanded by remember { mutableStateOf(setOf<String>()) }
    val newestKey = items.lastOrNull()?.key
    // D149: the person sent something — to the newest, wherever they were reading, and what they sent follows.
    var follow by remember { mutableStateOf(false) }
    LaunchedEffect(sent) {
        if (sent == 0) return@LaunchedEffect
        follow = true
        if (list.layoutInfo.totalItemsCount > 0) list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1)
    }
    // Messages that came in below while the reader was further up: counted on the jump button.
    var unseen by remember { mutableIntStateOf(0) }
    LaunchedEffect(newestKey) {
        val before = place.newest
        if (newestKey != null) place.newest = newestKey
        if (items.isEmpty()) return@LaunchedEffect
        // Before the list's first layout its item count is 0, and scrollToItem(-1) throws (a crash on the phone,
        // 2026-12-09): wait for the layout that holds these items.
        val bottom = snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 } - 1
        if (before == null) { list.scrollToItem(bottom); return@LaunchedEffect } // first page: start at the newest
        // Follow the newest only when the reader was at the bottom when it came (D97 3b) — or has just sent (D149);
        // someone reading further up is left where they are.
        val oldIndex = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: bottom
        val from = items.indexOfFirst { it.key == before }
        val added = items.size - 1 - from
        if (added <= 0) return@LaunchedEffect
        if (follow || oldIndex >= bottom - added - 1) { follow = false; list.animateScrollToItem(bottom) }
        else unseen += items.drop(from + 1).count { it is ChatItem.User || it is ChatItem.Assistant }
    }
    LaunchedEffect(list) {
        val turned = place.newest != null
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
        if (turned) {
            val lead = if (view.loadingOlder) 1 else 0
            place.find(rows.map { it.key })?.let { it + lead }?.let { at ->
                val above = place.above
                list.scrollToItem(at)
                list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.let { list.scrollToItem(at, (it.size * above).toInt()) }
            } ?: list.toEnd()
        }
        snapshotFlow { list.layoutInfo to list.canScrollForward }.collect { (now, more) ->
            val first = now.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex } ?: return@collect
            place.at(first.key.toString(), list.firstVisibleItemScrollOffset, first.size, end = !more)
        }
    }
    val atBottom by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(atBottom) { if (atBottom) unseen = 0 }
    // Glued to the bottom: a reader at the newest stays at the newest when the end moves down without their doing —
    // the keyboard, a taller input or a question panel shrinking the list from below (D162), a picture filling in
    // after the conversation opened (D163: it opened a picture's height short of the bottom). A LazyColumn keeps its
    // top row in place, which is right further up (2026-12-04: "right where I was reading") and stays so. Not right after
    // their own touch: what they open at the bottom (thinking, a tool group) unfolds downward, read from its start. A
    // new message is the follow above (D149). Where the reader was is taken from the layout before the change — the
    // changed one can always scroll further.
    var touchedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(list) {
        var height = 0
        var count = 0
        var wasAtBottom = true
        snapshotFlow { Triple(list.layoutInfo.viewportSize.height, list.layoutInfo.totalItemsCount, !list.canScrollForward) to list.isScrollInProgress }
            .collect { (layout, scrolling) ->
                val (h, n, end) = layout
                val pushed = h < height || (n == count && SystemClock.uptimeMillis() - touchedAt > TOUCH_SETTLE_MS)
                if (!end && wasAtBottom && !scrolling && pushed) list.toEnd() else wasAtBottom = end
                height = h
                count = n
            }
    }
    // Near the top — or a list too short to scroll, whose top already shows — ask for the page before, and again
    // after each page until the list fills the screen or nothing is left. Asking only when the first visible row
    // changed left a short last page stuck: nothing to scroll, so no second ask (2026-12-03). Prepending keeps
    // the item on screen in place (LazyColumn keys).
    val hasOlder by rememberUpdatedState(view.hasOlder)
    val loadingOlder by rememberUpdatedState(view.loadingOlder)
    val older by rememberUpdatedState(onOlder)
    LaunchedEffect(list) {
        snapshotFlow { Triple(list.firstVisibleItemIndex <= 2 || !list.canScrollBackward, list.layoutInfo.totalItemsCount, hasOlder && !loadingOlder) }
            .collect { (nearTop, _, canAsk) -> if (nearTop && canAsk) older() }
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press || e.type == PointerEventType.Release || e.type == PointerEventType.Scroll) touchedAt = SystemClock.uptimeMillis()
            }
        }
    }) {
    LazyColumn(
        Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(Gap.s, Alignment.Bottom),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = Gap.s),
    ) {
        if (view.loadingOlder) item(key = "older") { Centered(stringResource(R.string.loading_older), t, small = true) }
        for (item in items) {
            if (item.key in folded) continue
            when (item) {
                is ChatItem.Tools -> {
                    val open = item.key in expanded
                    val toggle = { expanded = if (open) expanded - item.key else expanded + item.key }
                    if (open) {
                        stickyHeader(key = item.key) { ToolHead(item, open = true, t, toggle) }
                        items(item.summaries.size, key = { "${item.key}/summary/$it" }) { i ->
                            MarkdownText(item.summaries[i], t, modifier = Modifier.padding(horizontal = Gap.l))
                        }
                        items(item.steps.size, key = { "${item.key}/$it" }) { i -> ToolRow(item.steps[i], t, files) }
                    } else {
                        item(key = item.key) { ToolHead(item, open = false, t, toggle) }
                    }
                }
                else -> item(key = item.key) {
                    when (item) {
                        is ChatItem.User -> UserBubble(item, t, files)
                        is ChatItem.Assistant -> AssistantText(item, t, files, endsTurn[item.key])
                        // A command's printout (/context's table, D119 B) keeps its columns: left, fixed width.
                        is ChatItem.Note -> noteText(item).let { text ->
                            val color = if (item.kind == NoteKind.FAILED) t.error else t.muted
                            if (text.lines().size > 2) Text(
                                text, Modifier.fillMaxWidth().padding(horizontal = Gap.l), color = color, style = SctType.codeDense,
                            ) else Centered(text, t, small = true, color)
                        }
                        is ChatItem.Marker -> Centered(if (item.kind == MarkerKind.COMPACTED) "— " + stringResource(R.string.compacted) + " —" else "— ${item.label} —", t, small = true)
                        // A turn that ended on a tool step or a note, not an answer: its time alone, where a footer would be.
                        is ChatItem.Took -> Text(tookText(item), Modifier.fillMaxWidth().padding(horizontal = Gap.l), color = t.muted, style = SctType.meta)
                        is ChatItem.Tools -> Unit
                    }
                }
            }
        }
    }
    // D230: the button stays, and takes turns — first to the newest row's top (to read it from its start), then to the
    // very end, then to its top again. Going only to the top left a long last answer looking stuck (issue #4).
    // The arrow shows where the next press goes: up when at the very end or already inside the newest row past its top.
    val jumpUp by remember {
        derivedStateOf {
            val last = list.layoutInfo.totalItemsCount - 1
            !list.canScrollForward || (list.firstVisibleItemIndex == last && list.firstVisibleItemScrollOffset > 0)
        }
    }
    if (items.isNotEmpty()) JumpToNewest(unseen, jumpUp, t, Modifier.align(Alignment.BottomEnd).padding(end = Gap.m, bottom = Gap.m)) {
        scope.launch {
            val last = list.layoutInfo.totalItemsCount - 1
            if (last < 0) return@launch
            if (list.firstVisibleItemIndex == last && list.firstVisibleItemScrollOffset == 0) list.toEnd()
            else list.animateScrollToItem(last)
        }
    }
    }
}

/** The very end: the last row's bottom on the list's bottom, however tall that row is. */
private suspend fun LazyListState.toEnd() {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0) return
    if (layoutInfo.visibleItemsInfo.none { it.index == last }) scrollToItem(last)
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.index == last } ?: return
    val below = row.offset + row.size + info.afterContentPadding - info.viewportEndOffset
    if (below > 0) scrollBy(below.toFloat())
}

/** A layout change this soon after the reader's touch is theirs (an opened fold), not something pushing the end. */
private const val TOUCH_SETTLE_MS = 1_000L

/**
 * D149: back to the newest, shown while reading further up — bottom right as in Telegram and Orca (kept there in
 * D151), a raised circle a little see-through so the words under it still read; the number = messages that came in
 * below meanwhile.
 */
@Composable
private fun JumpToNewest(unseen: Int, up: Boolean, t: Tokens, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier) {
        Box(
            // D234: see-through, since the button now stays (D230) and sits over the text. No shadow: it would show
            // through the fill as a grey disc.
            Modifier.size(44.dp).background(t.raisedHigh.copy(alpha = 0.6f), CircleShape)
                .clickable(onClickLabel = stringResource(R.string.to_latest), onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.Icon(SctIcons.Down, contentDescription = stringResource(R.string.to_latest), tint = t.text.copy(alpha = 0.7f), modifier = Modifier.size(22.dp).rotate(if (up) 180f else 0f))
        }
        if (unseen > 0) Text(
            if (unseen > 99) "99+" else unseen.toString(),
            Modifier.align(Alignment.TopCenter).offset(y = (-10).dp).background(t.working, Corner.pill).padding(horizontal = 6.dp, vertical = 1.dp),
            color = t.background, style = SctType.tiny,
        )
    }
}

/** D151: mine in a raised bubble at most 85% wide (Orca 88%), copy under it; answers stay on the page. */
@Composable
private fun UserBubble(item: ChatItem.User, t: Tokens, files: FileHooks) {
    // With the pictures' files known, their cards stand for them: no [picture] marks left in the words.
    val words = if (item.pictures.isEmpty()) item.text
    else item.text.lines().filterNot { it.trim() == TranscriptParser.PICTURE }.joinToString("\n").trim()
    val text = shownMarks(words)
    Column(Modifier.fillMaxWidth().padding(horizontal = Gap.l), horizontalAlignment = Alignment.End) {
        if (item.via != null || item.changed) Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
            if (item.changed) ChangedMark(t)
            item.via?.let { Text(it, color = t.muted, style = SctType.tiny) }
        }
        Box(Modifier.fillMaxWidth(0.85f), contentAlignment = Alignment.CenterEnd) {
            SelectionContainer {
                Text(
                    text,
                    Modifier.background(t.raised, Corner.surface).padding(horizontal = Gap.m, vertical = Gap.s),
                    color = t.text, style = SctType.body,
                )
            }
        }
        // D112: a file sent from the phone (its path went into the message) shows like a received one
        (item.pictures + FilePaths.inText(item.text)).distinct().forEach { path -> FileCard(path, files, t) }
        CopyButton(text, t)
    }
}

/** An answer on the page; under it its copy button, and when it ends the turn the turn's time beside it (D21·D108). */
@Composable
private fun AssistantText(item: ChatItem.Assistant, t: Tokens, files: FileHooks, took: ChatItem.Took?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Gap.l)) {
        MarkdownText(item.text, t, Modifier.fillMaxWidth()) // D93: Claude answers in Markdown; each block selects on its own
        // D14·D112: files the answer names — pictured, one tap to open, a button to keep
        FilePaths.inText(item.text).forEach { path -> FileCard(path, files, t) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            CopyButton(item.text, t)
            took?.let { Text(tookText(it), Modifier.padding(start = Gap.xs), color = t.muted, style = SctType.meta) }
            if (item.changed) Box(Modifier.padding(start = Gap.s)) { ChangedMark(t) }
        }
    }
}

/** D21: 3m 12s · 7:16 PM — how long the turn took and when it ended. */
@Composable
private fun tookText(item: ChatItem.Took): String {
    val context = LocalContext.current
    return listOfNotNull(item.ms?.let { took(it) }, item.atMs?.let { clock(context, it) }).joinToString(" · ")
}

/** D13: one line for the tool calls between two messages; tap opens them. Opened, this line sticks to the top (D109). */
@Composable
private fun ToolHead(item: ChatItem.Tools, open: Boolean, t: Tokens, toggle: () -> Unit) {
    val names = item.steps.map { ToolSummary.displayName(it.name) }.distinct().take(3).joinToString(", ")
    val ran = item.steps.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.tools_ran, it, it, names) }
    val thought = item.thinking.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.thoughts, it, it) }
    val head = (if (open) "▾ " + stringResource(R.string.fold) + " · " else "▸ ") + listOfNotNull(ran, thought).joinToString(" · ")
    Text(
        head, Modifier.fillMaxWidth().background(t.background).clickable(onClick = toggle).padding(horizontal = Gap.l, vertical = Gap.xs),
        color = if (open) t.text else t.muted, style = SctType.sub,
    )
}

@Composable
private fun ToolRow(step: ToolStep, t: Tokens, files: FileHooks) {
    Column(Modifier.fillMaxWidth().padding(start = Gap.xl + Gap.s, end = Gap.l, top = 2.dp, bottom = Gap.xs)) {
        Row {
            Text(ToolSummary.displayName(step.name), color = t.text, style = SctType.sub, fontWeight = FontWeight.SemiBold)
            Text("  " + step.summary, color = t.text, style = SctType.code, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        FilePaths.ofTool(step.name, step.summary)?.let { path ->
            FileCard(path, files, t)
        }
        step.result?.takeIf { it.isNotBlank() }?.let {
            Text(
                shownMarks(it), Modifier.padding(top = 2.dp), color = if (step.isError) t.error else t.muted,
                style = SctType.codeSmall, maxLines = 8, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The picture and file marks in a message, in the person's language (D161). */
@Composable
private fun shownMarks(text: String): String =
    text.replace(TranscriptParser.PICTURE, stringResource(R.string.mark_picture)).replace(TranscriptParser.FILE, stringResource(R.string.mark_file))

@Composable
private fun noteText(item: ChatItem.Note): String = when (item.kind) {
    NoteKind.PRINTED, NoteKind.FAILED -> item.text
    NoteKind.BACKGROUND_TASK -> stringResource(R.string.note_background_task)
    NoteKind.INTERRUPTED -> stringResource(R.string.note_interrupted)
}

@Composable
private fun Centered(text: String, t: Tokens, small: Boolean = false, color: androidx.compose.ui.graphics.Color = t.muted) {
    Text(
        text, Modifier.fillMaxWidth().padding(horizontal = Gap.xl, vertical = if (small) 2.dp else Gap.xl).widthIn(max = 600.dp),
        color = color, style = if (small) SctType.meta else SctType.row, textAlign = TextAlign.Center,
    )
}

@Composable
private fun absentText(why: String?) = stringResource(
    when (why) {
        "no-claude", "no-program" -> R.string.absent_no_claude
        "terminal" -> R.string.absent_terminal
        ConversationFeed.STARTING -> R.string.absent_starting
        else -> R.string.absent_transcript
    },
)

/** 192000 → 3m 12s (D21). */
@Composable
private fun took(ms: Long): String {
    val sec = ms / 1000
    return when {
        sec < 60 -> stringResource(R.string.took_s, sec)
        sec < 3600 -> stringResource(R.string.took_m_s, sec / 60, sec % 60)
        else -> stringResource(R.string.took_h_m, sec / 3600, sec / 60 % 60)
    }
}

/** An instant as the phone's clock reads it: the app's language, the phone's 12/24-hour setting. */
private fun clock(context: Context, epochMs: Long): String =
    android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(epochMs))
