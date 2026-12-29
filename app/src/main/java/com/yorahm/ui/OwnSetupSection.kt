package com.yorahm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yorahm.R
import com.yorahm.core.system.OwnReply
import com.yorahm.watch.OwnSetup
import com.yorahm.watch.OwnSetupRule

/**
 * D254: what keeps sessions running on each machine, and putting or removing Yorahm's own runner where nothing else
 * runs them. What to show and offer comes strictly from [OwnSetupRule].
 */
@Composable
internal fun OwnSetupSection(hosts: List<String>, ownSetup: OwnSetup, comeTo: Boolean, t: Tokens) {
    val machines by ownSetup.machines.collectAsState()
    LaunchedEffect(hosts) {
        for (h in hosts) ownSetup.look(h)
    }

    var installHost by remember { mutableStateOf<String?>(null) }
    var removeDialog by remember { mutableStateOf<RemovePrompt?>(null) }
    var removingHost by remember { mutableStateOf<String?>(null) }
    var lingerHost by remember { mutableStateOf<String?>(null) }
    var limitsHost by remember { mutableStateOf<String?>(null) }

    // Clear finished banners when leaving Settings, while leaving in-flight operations alone so their result shows on return.
    DisposableEffect(ownSetup, hosts) {
        onDispose {
            for (h in hosts) {
                val m = ownSetup.of(h)
                if (m.doing == null && m.end != null) ownSetup.seen(h)
            }
        }
    }

    // If a removal started from this screen was refused because new sessions started meanwhile, reopen with the freshly looked-up list.
    LaunchedEffect(machines, removingHost) {
        val h = removingHost ?: return@LaunchedEffect
        val m = machines[h] ?: return@LaunchedEffect
        if (m.doing != null) return@LaunchedEffect
        val refused = m.end as? OwnSetup.End.Refused
        val told = m.told
        if (m.last == OwnSetup.Doing.REMOVING && refused?.reply?.why == "changed" && told != null) {
            removeDialog = RemovePrompt(h, OwnSetupRule.removal(told), changed = true)
            ownSetup.seen(h)
        }
        if (m.last == OwnSetup.Doing.REMOVING) removingHost = null
    }

    val here = remember { BringIntoViewRequester() }
    var came by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (comeTo && !came) { came = true; here.bringIntoView(Rect(0f, 0f, 1f, 4000f)) } } // as far up as the page goes
    Text(
        stringResource(R.string.own_heading),
        color = t.muted, style = SctType.sub, fontWeight = FontWeight.SemiBold, modifier = Modifier.bringIntoViewRequester(here).padding(top = 8.dp),
    )
    Text(stringResource(R.string.own_note), color = t.muted, style = SctType.meta)

    for (h in hosts) {
        val m = machines[h] ?: OwnSetup.Machine()
        val v = OwnSetupRule.view(m.told)
        val status = ownStatusText(m, v)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$h · $status", Modifier.weight(1f), color = t.text, style = SctType.row)
                val idle = m.doing == null
                if (idle && m.asked && v.there == OwnSetupRule.There.UNKNOWN) {
                    OutlinedButton(onClick = { ownSetup.look(h) }) {
                        Text(stringResource(R.string.link_retry))
                    }
                }
                if (v.install) {
                    OutlinedButton(onClick = { installHost = h }, enabled = idle) {
                        Text(stringResource(R.string.skills_install))
                    }
                }
                if (v.update) {
                    OutlinedButton(onClick = { ownSetup.install(h) }, enabled = idle) {
                        Text(stringResource(R.string.skills_update))
                    }
                }
                if (v.remove) {
                    OutlinedButton(
                        onClick = { m.told?.let { removeDialog = RemovePrompt(h, OwnSetupRule.removal(it), changed = false) } },
                        enabled = idle && m.told != null,
                    ) { Text(stringResource(R.string.remove)) }
                }
            }
            if (v.showLimits) {
                val idle = m.doing == null
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = idle) { if (v.limitsRelaxed) ownSetup.limits(h, false) else limitsHost = h },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.own_limits_label), Modifier.weight(1f), color = t.muted, style = SctType.meta)
                        OnOff(v.limitsRelaxed, t, enabled = idle) { on -> if (on) limitsHost = h else ownSetup.limits(h, false) }
                    }
                    Text(stringResource(R.string.own_limits_note), color = t.muted, style = SctType.meta)
                }
            }
            if (v.asksLinger && m.doing == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.own_linger_note), Modifier.weight(1f), color = t.muted, style = SctType.meta)
                    TextButton(onClick = { lingerHost = h }) { Text(stringResource(R.string.own_linger_action), style = SctType.meta) }
                }
            }
            val end = m.end
            if (m.doing == null && end != null) {
                val (msg, isError) = ownEndText(h, m.last, end)
                Text(msg, color = if (isError) t.error else t.muted, style = SctType.meta)
            }
        }
    }

    installHost?.let { host ->
        AlertDialog(
            onDismissRequest = { installHost = null },
            title = { Text(stringResource(R.string.own_install_title, host)) },
            text = { Text(stringResource(R.string.own_install_body, host), color = t.text, style = SctType.sub) },
            confirmButton = {
                TextButton(onClick = { installHost = null; ownSetup.install(host) }) {
                    Text(stringResource(R.string.skills_install))
                }
            },
            dismissButton = {
                TextButton(onClick = { installHost = null }) { Text(stringResource(R.string.own_not_now)) }
            },
        )
    }

    removeDialog?.let { prompt ->
        var alsoLinger by remember(prompt) { mutableStateOf(prompt.removal.lingers) }
        AlertDialog(
            onDismissRequest = { removeDialog = null },
            title = { Text(stringResource(R.string.own_remove_title, prompt.host)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (prompt.changed) {
                        Text(stringResource(R.string.own_remove_changed), color = t.blocked, style = SctType.sub)
                    }
                    if (prompt.removal.names.isEmpty() && prompt.removal.nameless == 0) {
                        Text(stringResource(R.string.own_remove_none), color = t.text, style = SctType.sub)
                    } else {
                        if (prompt.removal.names.isNotEmpty()) {
                            Text(stringResource(R.string.own_remove_sessions, prompt.removal.names.joinToString(", ")), color = t.blocked, style = SctType.sub)
                        }
                        if (prompt.removal.nameless > 0) {
                            Text(pluralStringResource(R.plurals.own_remove_nameless, prompt.removal.nameless, prompt.removal.nameless), color = t.blocked, style = SctType.sub)
                        }
                    }
                    Text(stringResource(R.string.own_remove_keeps), color = t.muted, style = SctType.meta)
                    if (prompt.removal.lingers) {
                        Row(Modifier.clickable { alsoLinger = !alsoLinger }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(alsoLinger, { alsoLinger = it })
                            Text(stringResource(R.string.own_remove_linger), style = SctType.row)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    removeDialog = null
                    removingHost = prompt.host
                    ownSetup.remove(prompt.host, prompt.removal.shown, alsoLinger = prompt.removal.lingers && alsoLinger)
                }) { Text(stringResource(R.string.remove), color = t.error) }
            },
            dismissButton = {
                TextButton(onClick = { removeDialog = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    lingerHost?.let { host ->
        AlertDialog(
            onDismissRequest = { lingerHost = null },
            title = { Text(stringResource(R.string.own_linger_title, host)) },
            text = { Text(stringResource(R.string.own_linger_body, host), color = t.text, style = SctType.sub) },
            confirmButton = {
                TextButton(onClick = { lingerHost = null; ownSetup.linger(host, true) }) {
                    Text(stringResource(R.string.own_linger_on))
                }
            },
            dismissButton = {
                TextButton(onClick = { lingerHost = null; ownSetup.linger(host, null) }) {
                    Text(stringResource(R.string.keep))
                }
            },
        )
    }

    limitsHost?.let { host ->
        AlertDialog(
            onDismissRequest = { limitsHost = null },
            title = { Text(stringResource(R.string.own_limits_title, host)) },
            text = { Text(stringResource(R.string.own_limits_body, host), color = t.text, style = SctType.sub) },
            confirmButton = {
                TextButton(onClick = { limitsHost = null; ownSetup.limits(host, true) }) {
                    Text(stringResource(R.string.own_limits_on), color = t.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { limitsHost = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

private data class RemovePrompt(val host: String, val removal: OwnSetupRule.Removal, val changed: Boolean)

@Composable
private fun ownStatusText(m: OwnSetup.Machine, v: OwnSetupRule.View): String = when (m.doing) {
    OwnSetup.Doing.LOOKING -> stringResource(R.string.own_checking)
    OwnSetup.Doing.INSTALLING -> stringResource(if (v.there == OwnSetupRule.There.OLDER) R.string.own_updating else R.string.own_installing)
    OwnSetup.Doing.REMOVING -> stringResource(R.string.own_removing)
    OwnSetup.Doing.SETTING -> stringResource(R.string.own_setting)
    null -> if (!m.asked) stringResource(R.string.own_checking) else when (v.there) {
        OwnSetupRule.There.UNKNOWN -> stringResource(R.string.own_unknown)
        OwnSetupRule.There.OTHER -> stringResource(R.string.own_other, v.others.joinToString(", "))
        OwnSetupRule.There.FREE -> stringResource(R.string.own_free)
        OwnSetupRule.There.NO_PYTHON -> stringResource(R.string.own_no_python)
        OwnSetupRule.There.TAKEN -> stringResource(R.string.own_taken)
        OwnSetupRule.There.HERE -> stringResource(R.string.own_here, v.version.orEmpty())
        OwnSetupRule.There.OLDER -> stringResource(R.string.own_older, v.version.orEmpty())
        OwnSetupRule.There.NEWER -> stringResource(R.string.own_newer, v.version.orEmpty())
        OwnSetupRule.There.LEFT_OVER -> if (v.stray > 0) pluralStringResource(R.plurals.own_left_over, v.stray, v.stray) else stringResource(R.string.own_left_over_plain)
    }
}

@Composable
private fun ownEndText(host: String, last: OwnSetup.Doing?, end: OwnSetup.End): Pair<String, Boolean> = when (end) {
    OwnSetup.End.Done -> when (last) {
        OwnSetup.Doing.REMOVING -> stringResource(R.string.own_done_remove)
        OwnSetup.Doing.SETTING -> stringResource(R.string.own_done_setting)
        else -> stringResource(R.string.own_done_install)
    } to false
    OwnSetup.End.Offline -> stringResource(R.string.own_end_offline, host) to true
    OwnSetup.End.Unknown -> stringResource(R.string.own_end_unknown, host) to true
    is OwnSetup.End.Refused -> ownRefusedText(end.reply) to true
}

@Composable
private fun ownRefusedText(reply: OwnReply): String = when (val why = reply.why) {
    "python" -> stringResource(R.string.own_why_python)
    "others" -> stringResource(R.string.own_why_others, reply.others.joinToString(", "))
    "taken" -> stringResource(R.string.own_why_taken)
    "trial" -> stringResource(R.string.own_why_trial, reply.message.orEmpty())
    "newer" -> stringResource(R.string.own_why_newer, reply.version.orEmpty())
    "changed" -> stringResource(R.string.own_why_changed)
    "refused" -> stringResource(R.string.own_why_refused)
    "running" -> stringResource(R.string.own_why_running, reply.sessions.keys.joinToString(", "))
    "system" -> stringResource(R.string.own_why_system, reply.message.orEmpty())
    "busy" -> stringResource(R.string.own_why_busy)
    "input" -> stringResource(R.string.own_why_input)
    null -> stringResource(R.string.why_failed)
    else -> stringResource(R.string.why_failed_with, why)
}
