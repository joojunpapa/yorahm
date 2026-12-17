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
import com.yorahm.core.state.Session
import com.yorahm.core.state.ownerOf
import com.yorahm.ui.Gap
import com.yorahm.ui.MenuEntry
import com.yorahm.ui.MoreMenu
import com.yorahm.ui.SctType
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.watch.SessionControl
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Tracks an AGY launch initiated from Yorahm until ready, login/trust needed, or update/failure (D236). */
internal data class AgyLaunch(val command: String, val ticket: String, val startedAt: Long) {
    companion object {
        private val commandPattern = Regex("agy(?:[ \\t]+[^\\r\\n\\u0000]+)?")

        fun from(command: String): AgyLaunch? = command.takeIf(commandPattern::matches)?.let {
            AgyLaunch(it, UUID.randomUUID().toString().replace("-", ""), System.currentTimeMillis())
        }
    }
}

@Composable
internal fun AgyStartupPane(
    app: SctApp,
    control: SessionControl,
    address: String,
    session: Session?,
    started: Boolean,
    launch: AgyLaunch,
    t: Tokens,
    onBack: (() -> Unit)?,
    onEnd: (String) -> Unit,
    menu: List<MenuEntry>,
    modifier: Modifier,
    onLaunch: (AgyLaunch?) -> Unit,
) {
    var result by remember(launch.ticket) { mutableStateOf<ActionResult?>(null) }
    var terminalView by remember(address) { mutableStateOf(false) }
    var restarting by remember(address) { mutableStateOf(false) }
    var error by remember(launch.ticket) { mutableStateOf<String?>(null) }
    val currentOnLaunch by rememberUpdatedState(onLaunch)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(address, control, started, launch.ticket) {
        if (!started) return@LaunchedEffect
        while (isActive) {
            val reading = control.agyStartup(address, launch.ticket)
            if (reading.startup == "ready") {
                currentOnLaunch(null)
                return@LaunchedEffect
            }
            result = reading
            delay(if (reading.startup in listOf("complete", "failed", "missing", "unavailable")) 4_000L else 1_500L)
        }
    }
    if (terminalView && session != null) {
        val chat = MenuEntry(stringResource(R.string.codex_chat_view), onClick = { terminalView = false })
        CodexPane(
            app, control, session, started, t, { terminalView = false }, onEnd, menu + chat, modifier,
            showComposer = false, fallbackName = "Antigravity",
        )
        return
    }
    val observed = result
    val phase = observed?.startup
    val version = observed?.version
    val progress = restarting || phase in listOf("starting", "updating", "downloading", "installing") || observed == null
    val label = when {
        restarting -> stringResource(R.string.agy_starting)
        observed?.why == "offline" -> stringResource(R.string.connecting_to, ownerOf(address))
        phase == "login" -> stringResource(R.string.agy_startup_login)
        phase == "trust" -> stringResource(R.string.agy_startup_trust)
        phase == "missing" -> stringResource(R.string.agy_startup_missing)
        phase == "downloading" -> stringResource(R.string.agy_update_downloading)
        phase == "installing" -> stringResource(R.string.agy_update_installing)
        phase == "updating" -> stringResource(R.string.agy_update_running)
        phase == "complete" && version != null -> stringResource(R.string.agy_update_complete, version)
        phase == "failed" -> stringResource(R.string.agy_startup_failed)
        phase == "unavailable" -> stringResource(R.string.agy_startup_unknown)
        else -> stringResource(R.string.agy_starting)
    }
    onBack?.let { BackHandler(onBack = it) }
    Column(modifier.background(t.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Gap.s), verticalAlignment = Alignment.CenterVertically) {
            onBack?.let { TextButton(onClick = it) { Text(stringResource(R.string.back)) } }
            Text(session?.name ?: "Antigravity", Modifier.weight(1f).padding(Gap.s), color = t.text, style = SctType.head)
            MoreMenu(menu + MenuEntry(stringResource(R.string.end_ellipsis), onClick = { onEnd(address) }), t)
        }
        Box(Modifier.fillMaxWidth().weight(1f).padding(Gap.l), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Gap.s)) {
                if (progress) CircularProgressIndicator()
                Text(label, color = t.text, style = SctType.row)
                error?.let { Text(it, color = t.error, style = SctType.meta) }
                if (phase == "complete" && version != null) {
                    TextButton(
                        enabled = started && !restarting,
                        onClick = {
                            val next = AgyLaunch.from(launch.command) ?: return@TextButton
                            restarting = true
                            scope.launch {
                                try {
                                    val reply = control.restartAgy(address, launch.ticket, next.ticket, next.command)
                                    if (reply.ok) onLaunch(next)
                                    else error = actionMessage(context, reply.why)
                                } finally {
                                    restarting = false
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.agy_restart_button)) }
                }
                if (session != null) TextButton(onClick = { terminalView = true }) {
                    Text(stringResource(R.string.codex_terminal_view))
                }
            }
        }
    }
}
