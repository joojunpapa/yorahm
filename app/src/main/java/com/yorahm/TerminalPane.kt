package com.yorahm

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.system.Can
import com.yorahm.ui.Gap
import com.yorahm.ui.SctType
import com.yorahm.ui.MenuEntry
import com.yorahm.ui.MoreMenu
import com.yorahm.ui.NoWords
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.ui.endEntry
import com.yorahm.watch.EndRule
import com.yorahm.watch.Outbox
import com.yorahm.watch.SessionControl
import com.yorahm.watch.TerminalRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A session's terminal as it stands, as text, with keys and words for it as far as these can go there ([can]). [fallbackName] = for one that the
 * person has given no name. [plain] = its texts name no agent.
 */
@Composable
internal fun TerminalPane(
    app: SctApp,
    control: SessionControl,
    session: Session,
    can: Set<Can>,
    started: Boolean,
    t: Tokens,
    onBack: (() -> Unit)?,
    onEnd: (String) -> Unit,
    paneItems: List<MenuEntry>?,
    modifier: Modifier,
    fallbackName: String,
    showComposer: Boolean = true,
    plain: Boolean = false,
) {
    val address = session.address
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember(address) { mutableStateOf<String?>(null) }
    var reachable by remember(address) { mutableStateOf(true) }
    var busy by remember(address) { mutableStateOf(false) }
    var feedback by remember(address) { mutableStateOf<String?>(null) }
    var draft by remember(address) { mutableStateOf(app.drafts.get(address)) }
    val message = app.outbox.messages.collectAsState().value[address]
    val sending = message != null && message.end == null
    val scroll = rememberScrollState()
    var follow by remember(address) { mutableStateOf(true) }
    LaunchedEffect(address, draft) { app.drafts.put(address, draft) }

    suspend fun refresh() {
        val read = control.screen(address)
        reachable = read != null
        if (read != null && read != screen) {
            follow = scroll.value >= scroll.maxValue - 32
            screen = read
        }
    }

    LaunchedEffect(address, message?.end) {
        val end = message?.end ?: return@LaunchedEffect
        if (message.seen || !showComposer) return@LaunchedEffect
        feedback = if (end is Outbox.End.Failed) end.why?.let { actionMessage(context, it) } ?: context.getString(R.string.why_failed) else null
        app.outbox.seen(address, draft)?.let { draft = it }
        scope.launch { refresh() } // not in here: that it has been seen ends this effect
    }
    LaunchedEffect(address, control, started) {
        if (!started) return@LaunchedEffect
        while (isActive) {
            if (!busy) refresh()
            delay(1_500)
        }
    }
    LaunchedEffect(screen) {
        if (follow) scroll.scrollTo(scroll.maxValue)
    }

    fun act(action: suspend () -> ActionResult, after: (ActionResult) -> Unit = {}) {
        if (busy || app.outbox.isGoing(address) || !reachable || !started || !session.alive) return
        busy = true
        scope.launch {
            try {
                val result = action()
                feedback = if (result.ok) null else actionMessage(context, result)
                after(result)
                refresh()
            } finally {
                busy = false
            }
        }
    }

    onBack?.let { BackHandler(onBack = it) }
    val unavailable = stringResource(if (plain) R.string.terminal_unavailable else R.string.codex_unavailable)
    val enabled = started && reachable && screen != null && session.alive && !busy && !sending
    Column(modifier.background(t.background).padding(Gap.s)) {
        Row {
            onBack?.let { TextButton(onClick = it) { Text(stringResource(R.string.back)) } }
            Text(
                session.name ?: fallbackName, Modifier.weight(1f).padding(Gap.s), color = t.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            MoreMenu(paneItems.orEmpty() + endEntry(EndRule.entry(session.alive, can)) { onEnd(address) }, t)
        }
        SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            Text(
                screen ?: if (!reachable) unavailable else stringResource(if (plain) R.string.terminal_loading else R.string.codex_loading),
                Modifier.horizontalScroll(rememberScrollState()),
                color = t.text, style = SctType.code, softWrap = false,
            )
        }
        if (!reachable && screen != null) Text(unavailable, color = t.error)
        feedback?.let { Text(it, color = t.error) }
        if (TerminalRule.keys(can)) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Gap.xs),
        ) {
            val keys = listOf(
                "up" to "↑", "down" to "↓", "left" to "←", "right" to "→",
                "enter" to "Enter", "esc" to "Esc",
            )
            for ((key, label) in keys) TextButton(
                onClick = { act({ control.keys(address, listOf(key)) }) }, enabled = enabled,
            ) { Text(label) }
        }
        if (!TerminalRule.words(can)) NoWords(keys = TerminalRule.keys(can), t, onTerminal = null)
        else if (showComposer) Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
            OutlinedTextField(
                draft, { draft = it }, Modifier.weight(1f), maxLines = 4,
                placeholder = { Text(stringResource(if (plain) R.string.terminal_message else R.string.codex_message)) },
            )
            Button(
                enabled = enabled && draft.isNotBlank() && session.state != DisplayState.BLOCKED,
                onClick = {
                    val deliver = control.prepareSend(address, draft, session)
                    val sup = app.supervisor
                    if (app.outbox.send(
                            address, session.name, emptyList(), draft,
                            linked = { block -> if (sup != null) sup.holding(address.substringBefore('/'), block) else block() },
                            upload = { null }, deliver = { deliver() },
                        )
                    ) {
                        draft = ""
                        feedback = null
                    }
                },
            ) { Text(stringResource(R.string.send)) }
        }
    }
}
