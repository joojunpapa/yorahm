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
import com.yorahm.ui.Gap
import com.yorahm.ui.SctType
import com.yorahm.ui.MenuEntry
import com.yorahm.ui.MoreMenu
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.watch.SessionControl
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun CodexPane(
    app: SctApp,
    control: SessionControl,
    session: Session,
    started: Boolean,
    t: Tokens,
    onBack: (() -> Unit)?,
    onEnd: (String) -> Unit,
    paneItems: List<MenuEntry>?,
    modifier: Modifier,
    showComposer: Boolean = true,
    fallbackName: String = "Codex",
) {
    val address = session.address
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember(address) { mutableStateOf<String?>(null) }
    var reachable by remember(address) { mutableStateOf(true) }
    var busy by remember(address) { mutableStateOf(false) }
    var feedback by remember(address) { mutableStateOf<String?>(null) }
    var draft by remember(address) { mutableStateOf(app.drafts.get(address)) }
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
        if (busy || !reachable || !started || !session.alive) return
        busy = true
        scope.launch {
            try {
                val result = action()
                feedback = if (result.ok) null else actionMessage(context, result.why)
                after(result)
                refresh()
            } finally {
                busy = false
            }
        }
    }

    onBack?.let { BackHandler(onBack = it) }
    val enabled = started && reachable && screen != null && session.alive && !busy
    Column(modifier.background(t.background).padding(Gap.s)) {
        Row {
            onBack?.let { TextButton(onClick = it) { Text(stringResource(R.string.back)) } }
            Text(
                session.name ?: fallbackName, Modifier.weight(1f).padding(Gap.s), color = t.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            MoreMenu(
                paneItems.orEmpty() + MenuEntry(stringResource(R.string.end_ellipsis), onClick = { onEnd(address) }),
                t,
            )
        }
        SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            Text(
                screen ?: stringResource(if (reachable) R.string.codex_loading else R.string.codex_unavailable),
                Modifier.horizontalScroll(rememberScrollState()),
                color = t.text, style = SctType.code, softWrap = false,
            )
        }
        if (!reachable && screen != null) Text(stringResource(R.string.codex_unavailable), color = t.error)
        feedback?.let { Text(it, color = t.error) }
        Row(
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
        if (showComposer) Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
            OutlinedTextField(
                draft, { draft = it }, Modifier.weight(1f), maxLines = 4,
                placeholder = { Text(stringResource(R.string.codex_message)) },
            )
            Button(
                enabled = enabled && draft.isNotBlank() && session.state != DisplayState.BLOCKED,
                onClick = {
                    val text = draft
                    act({ control.send(address, text) }) { if (it.ok && draft == text) draft = "" }
                },
            ) { Text(stringResource(R.string.send)) }
        }
    }
}
