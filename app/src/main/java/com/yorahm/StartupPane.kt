package com.yorahm

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.LaunchTicket
import com.yorahm.core.state.Session
import com.yorahm.core.state.ownerOf
import com.yorahm.core.system.Can
import com.yorahm.ui.Gap
import com.yorahm.ui.MenuEntry
import com.yorahm.ui.MoreMenu
import com.yorahm.ui.SctType
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.ui.endEntry
import com.yorahm.watch.EndRule
import com.yorahm.watch.SessionControl
import com.yorahm.watch.SessionStart
import kotlinx.coroutines.launch

/** What the pane says of one program's start: [steps] by launch.py's word for how far it has come, and [starting] for any that is not there. */
private class StartWords(val name: String, val starting: Int, val updated: Int, val again: Int, val steps: Map<String, Int>)

private fun wordsFor(program: LaunchTicket.Program) = when (program) {
    LaunchTicket.Program.CODEX -> StartWords(
        name = "Codex", starting = R.string.codex_starting, updated = R.string.codex_update_complete, again = R.string.codex_restart_button,
        steps = mapOf(
            "confirm" to R.string.codex_update_confirm,
            "updating" to R.string.codex_update_running,
            "downloading" to R.string.codex_update_downloading,
            "installing" to R.string.codex_update_installing,
            "failed" to R.string.codex_update_failed,
            "unavailable" to R.string.codex_update_unknown,
        ),
    )
    LaunchTicket.Program.AGY -> StartWords(
        name = "Antigravity", starting = R.string.agy_starting, updated = R.string.agy_update_complete, again = R.string.agy_restart_button,
        steps = mapOf(
            "login" to R.string.agy_startup_login,
            "trust" to R.string.agy_startup_trust,
            "missing" to R.string.agy_startup_missing,
            "updating" to R.string.agy_update_running,
            "downloading" to R.string.agy_update_downloading,
            "installing" to R.string.agy_update_installing,
            "failed" to R.string.agy_startup_failed,
            "unavailable" to R.string.agy_startup_unknown,
        ),
    )
}

/** A session that the phone has started, until its agent is there: how far that has come, and what it waits for (D199, D236). */
@Composable
internal fun StartupPane(
    app: SctApp,
    control: SessionControl,
    address: String,
    session: Session?,
    can: Set<Can>,
    started: Boolean,
    launch: LaunchTicket,
    t: Tokens,
    onBack: (() -> Unit)?,
    onEnd: (String) -> Unit,
    menu: List<MenuEntry>,
    modifier: Modifier,
    /** The start that is followed from now on; null: the agent is there. */
    onLaunch: (LaunchTicket?) -> Unit,
) {
    val words = wordsFor(launch.program)
    var step by remember(launch.ticket) { mutableStateOf<ActionResult?>(null) }
    var terminalView by remember(address) { mutableStateOf(false) }
    var restarting by remember(address) { mutableStateOf(false) }
    var error by remember(launch.ticket) { mutableStateOf<String?>(null) }
    val currentOnLaunch by rememberUpdatedState(onLaunch)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(address, control, started, launch.ticket) {
        if (!started) return@LaunchedEffect
        SessionStart.follow(control, address, launch) { step = it }
        currentOnLaunch(null)
    }
    val shows = session != null && SessionStart.shows(can)
    if (terminalView && session != null && shows) {
        val chat = MenuEntry(stringResource(R.string.chat_view), onClick = { terminalView = false })
        TerminalPane(app, control, session, can, started, t, { terminalView = false }, onEnd, menu + chat, modifier, fallbackName = words.name, showComposer = false)
        return
    }
    val updated = SessionStart.updated(step)
    val label = when {
        restarting -> stringResource(words.starting)
        step?.why == "offline" -> stringResource(R.string.connecting_to, ownerOf(address))
        updated != null -> stringResource(words.updated, updated)
        else -> stringResource(words.steps[step?.startup] ?: words.starting)
    }
    onBack?.let { BackHandler(onBack = it) }
    Column(modifier.background(t.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Gap.s), verticalAlignment = Alignment.CenterVertically) {
            onBack?.let { TextButton(onClick = it) { Text(stringResource(R.string.back)) } }
            Text(session?.name ?: words.name, Modifier.weight(1f).padding(Gap.s), color = t.text, style = SctType.head)
            MoreMenu(menu + endEntry(EndRule.entry(session?.alive != false, can)) { onEnd(address) }, t)
        }
        Box(Modifier.fillMaxWidth().weight(1f).padding(Gap.l), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Gap.s)) {
                if (restarting || SessionStart.goesOn(step)) CircularProgressIndicator()
                Text(label, color = t.text, style = SctType.row)
                error?.let { Text(it, color = t.error, style = SctType.meta) }
                if (updated != null && !SessionStart.restarts(can)) Text(stringResource(R.string.why_cannot), color = t.muted, style = SctType.sub)
                else if (updated != null) {
                    TextButton(
                        enabled = started && !restarting,
                        onClick = {
                            val next = LaunchTicket.of(launch.command, System.currentTimeMillis()) ?: return@TextButton
                            restarting = true
                            scope.launch {
                                try {
                                    val reply = control.restart(address, launch, next)
                                    if (reply.ok) onLaunch(next)
                                    else error = actionMessage(context, reply)
                                } finally {
                                    restarting = false
                                }
                            }
                        },
                    ) { Text(stringResource(words.again)) }
                }
                if (shows) TextButton(onClick = { terminalView = true }) {
                    Text(stringResource(R.string.terminal_view))
                }
            }
        }
    }
}
