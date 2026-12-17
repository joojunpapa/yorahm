package com.yorahm.ui

import androidx.compose.ui.platform.LocalResources
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import com.yorahm.watch.SessionControl
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.yorahm.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yorahm.AppStore
import com.yorahm.ssh.HostKey
import com.yorahm.ssh.Pairing
import com.yorahm.ssh.SshHost
import com.yorahm.ssh.SshKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-run setup (D87): the machines, the phone's own SSH key (public line to copy), and each machine's host key
 * fingerprint, which a person compares with the PC before it is trusted. Also reached later from the list (G).
 */
@Composable
fun SetupScreen(
    store: AppStore, t: Tokens, onDone: () -> Unit, modifier: Modifier = Modifier, doneLabel: String = stringResource(R.string.start),
    onTheme: (ThemeChoice) -> Unit = {},
    /** D144: the sct-window skill on a machine (status, install, remove); null on first setup — nothing is linked yet. */
    skill: (suspend (host: String, action: String) -> SessionControl.SkillState?)? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val saved = remember { store.hosts() }
    val rows = remember { mutableStateListOf<SshHost>().apply { addAll(saved.list.ifEmpty { listOf(SshHost("", "", "")) }) } }
    var background by remember { mutableStateOf(saved.backgroundHost) }
    var publicLine by remember { mutableStateOf(store.publicLine()) }
    val fetched = remember { mutableStateMapOf<String, Result<HostKey>>() }
    var tick by remember { mutableIntStateOf(0) } // re-read trust after a confirm
    var pcAddress by remember { mutableStateOf(saved.list.firstOrNull()?.address.orEmpty()) }
    var code by remember { mutableStateOf("") }
    var pairStatus by remember { mutableStateOf<PairStatus?>(null) }

    Column(modifier.background(t.background).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.settings), color = t.text, style = SctType.page)

        Heading(stringResource(R.string.pair_heading), t)
        Text(stringResource(R.string.pair_note), color = t.muted, style = SctType.meta)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(pcAddress, { pcAddress = it.trim() }, Modifier.weight(1.4f), label = { Text(stringResource(R.string.pair_pc_address)) }, singleLine = true)
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.weight(1f).padding(start = 6.dp), label = { Text(stringResource(R.string.pair_code)) }, singleLine = true)
        }
        Button(enabled = code.length == 6 && pcAddress.isNotBlank() && pairStatus !is PairStatus.Running, onClick = {
            pairStatus = PairStatus.Running(null)
            scope.launch {
                pairStatus = runCatching {
                    val line = publicLine ?: withContext(Dispatchers.Default) { store.generateKey() }.also { publicLine = it }
                    val paired = Pairing.pair(pcAddress, code, android.os.Build.MODEL, line, { n -> pairStatus = PairStatus.Running(n) }, tailnetRoute(context))
                    store.setHosts(AppStore.Hosts(paired.hosts, paired.backgroundHost))
                    rows.clear(); rows.addAll(paired.hosts); background = paired.backgroundHost
                    paired.hostKeys.filterNot { store.knows(it.host) }.forEach(store::trust)
                    tick++
                    PairStatus.Done(paired.registered)
                }.getOrElse { PairStatus.Failed(pairFailure(context, it)) }
            }
        }) { Text(stringResource(R.string.pair_button)) }
        when (val st = pairStatus) {
            is PairStatus.Running -> Text(st.number?.let { stringResource(R.string.pair_confirm_number, it) } ?: stringResource(R.string.pair_connecting), color = t.text, style = SctType.row)
            is PairStatus.Done -> Text(
                st.registered.entries.joinToString(" · ") { "${it.key} ${resources.getString(if (it.value) R.string.pair_registered else R.string.pair_failed_one)}" }, color = if (st.registered.values.all { it }) t.done else t.blocked,
            )
            is PairStatus.Failed -> Text(stringResource(R.string.pair_failed, st.reason), color = t.blocked, style = SctType.sub)
            null -> {}
        }
        Text(stringResource(R.string.manual_note), color = t.muted, style = SctType.meta, modifier = Modifier.padding(top = 4.dp))

        Heading(stringResource(R.string.machines_heading), t)
        rows.forEachIndexed { i, h ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = h.name.isNotBlank() && h.name == background, onClick = { background = h.name })
                OutlinedTextField(h.name, { rows[i] = h.copy(name = it.trim()) }, Modifier.weight(0.9f), label = { Text(stringResource(R.string.machine_name)) }, singleLine = true)
                OutlinedTextField(h.address, { rows[i] = h.copy(address = it.trim()) }, Modifier.weight(1.4f).padding(start = 6.dp), label = { Text(stringResource(R.string.machine_address)) }, singleLine = true)
                OutlinedTextField(h.user, { rows[i] = h.copy(user = it.trim()) }, Modifier.weight(0.9f).padding(start = 6.dp), label = { Text(stringResource(R.string.machine_user)) }, singleLine = true)
            }
        }
        Text(stringResource(R.string.machine_background_note), color = t.muted, style = SctType.meta)
        Row {
            TextButton(onClick = { rows += SshHost("", "", "") }) { Text(stringResource(R.string.machine_add)) }
            Button(onClick = { store.setHosts(AppStore.Hosts(rows.filter { it.name.isNotBlank() && it.address.isNotBlank() }, background)) }) { Text(stringResource(R.string.save)) }
        }

        Heading(stringResource(R.string.key_heading), t)
        val line = publicLine?.let(SshKeys::handLine)
        if (line == null) {
            Button(onClick = { scope.launch { publicLine = withContext(Dispatchers.Default) { store.generateKey() } } }) { Text(stringResource(R.string.key_make)) }
            Text(stringResource(R.string.key_note), color = t.muted, style = SctType.meta)
        } else {
            Text(line, color = t.text, style = SctType.codeDense)
            Button(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ssh key", line))
            }) { Text(stringResource(R.string.key_copy)) }
            Text(stringResource(R.string.key_add_note), color = t.muted, style = SctType.meta)
        }

        Heading(stringResource(R.string.hostkey_heading), t)
        Text(stringResource(R.string.hostkey_note), color = t.muted, style = SctType.meta)
        for (h in store.hosts().list) {
            val known = tick >= 0 && store.knows(h)
            Column(Modifier.fillMaxWidth()) {
                Text(h.name + if (known) "  " + stringResource(R.string.hostkey_verified) else "", color = t.text)
                val r = fetched[h.name]
                when {
                    known -> {}
                    r == null -> TextButton(onClick = {
                        scope.launch { fetched[h.name] = withContext(Dispatchers.IO) { runCatching { SshKeys.fetchHostKey(h) } } }
                    }) { Text(stringResource(R.string.hostkey_fetch)) }
                    r.isFailure -> Text(stringResource(R.string.hostkey_fetch_failed, r.exceptionOrNull()?.message.orEmpty()), color = t.blocked, style = SctType.meta)
                    else -> {
                        val key = r.getOrThrow()
                        Text(key.fingerprint, color = t.text, style = SctType.codeDense)
                        TextButton(onClick = { store.trust(key); tick++ }) { Text(stringResource(R.string.hostkey_trust)) }
                    }
                }
            }
        }

        // D126: where new sessions go on each machine. Empty = the app guesses from that machine's sessions.
        // D12: applies at once — the whole app redraws in it.
        Heading(stringResource(R.string.theme_heading), t)
        var theme by remember { mutableStateOf(store.theme()) }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemeChoice.entries.forEach { c ->
                androidx.compose.material3.FilterChip(c == theme, { theme = c; store.setTheme(c); onTheme(c) }, { Text(stringResource(c.label)) })
            }
        }

        Heading(stringResource(R.string.settings_language), t)
        val language = remember { AppLanguage.current(context) }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppLanguage.entries.forEach { l ->
                androidx.compose.material3.FilterChip(l == language, { AppLanguage.set(context, l) }, { Text(stringResource(l.label)) })
            }
        }

        Heading(stringResource(R.string.usage_display), t)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            UsageDisplay.entries.forEach { display ->
                androidx.compose.material3.FilterChip(
                    display == store.usageDisplay, { store.saveUsageDisplay(display) }, { Text(stringResource(display.label)) },
                )
            }
        }

        // D239: single-line preview of the last reply on done rows in the session list.
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.list_done_preview), color = t.text, style = SctType.row)
                Text(stringResource(R.string.list_done_preview_note), color = t.muted, style = SctType.meta)
            }
            androidx.compose.material3.Switch(store.donePreview, store::saveDonePreview)
        }

        Heading(stringResource(R.string.folders_heading), t)
        Text(stringResource(R.string.folders_note), color = t.muted, style = SctType.meta)
        for (h in store.hosts().list) {
            var bases by remember(h.name) { mutableStateOf(store.baseFolders(h.name).joinToString(", ")) }
            OutlinedTextField(
                bases, { bases = it; store.setBaseFolders(h.name, it.split(',').map(String::trim).filter(String::isNotEmpty)) },
                Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.folders_label, h.name)) }, singleLine = true,
            )
        }

        skill?.let { SkillSection(store.hosts().list.map { it.name }, it, t) }

        // D217: the licence and the open-source notice.
        Heading(stringResource(R.string.about_heading), t)
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
        Text(stringResource(R.string.about_license, version), color = t.muted, style = SctType.meta)
        var notices by remember { mutableStateOf(false) }
        TextButton(onClick = { notices = true }) { Text(stringResource(R.string.open_source_title)) }
        if (notices) OpenSourceDialog(t) { notices = false }

        Button(onClick = onDone, enabled = tick >= 0 && store.setup() != null) { Text(doneLabel) }
    }
}

/**
 * D144 · D159: teach the agents on each machine this screen — opening a session beside themselves, showing a file by
 * its path. Writes only the app's skill folders there (core AppSkills), and only when the person presses; Remove
 * takes them away again.
 */
@Composable
private fun SkillSection(hosts: List<String>, skill: suspend (String, String) -> SessionControl.SkillState?, t: Tokens) {
    val scope = rememberCoroutineScope()
    val states = remember { mutableStateMapOf<String, SessionControl.SkillState?>() }
    var busy by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hosts) { for (h in hosts) states[h] = skill(h, "status") }
    Heading(stringResource(R.string.skills_heading), t)
    Text(
        stringResource(R.string.skills_note),
        color = t.muted, style = SctType.meta,
    )
    for (h in hosts) {
        val st = states[h]
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val word = when {
                h !in states -> stringResource(R.string.skills_checking)
                st == null -> stringResource(R.string.skills_unknown)
                !st.installed -> stringResource(R.string.skills_none)
                st.current -> stringResource(R.string.skills_installed)
                else -> stringResource(R.string.skills_old)
            }
            Text("$h · $word", Modifier.weight(1f), color = t.text, style = SctType.row)
            fun act(action: String) {
                busy = h
                scope.launch { states[h] = skill(h, action) ?: states[h]; busy = null }
            }
            OutlinedButton(onClick = { act("install") }, enabled = busy == null && st != null && !(st.installed && st.current)) {
                Text(stringResource(if (st?.installed == true) R.string.skills_update else R.string.skills_install))
            }
            OutlinedButton(onClick = { act("remove") }, enabled = busy == null && st?.installed == true) { Text(stringResource(R.string.remove)) }
        }
    }
}

private sealed interface PairStatus {
    data class Running(val number: Int?) : PairStatus
    data class Done(val registered: Map<String, Boolean>) : PairStatus
    data class Failed(val reason: String) : PairStatus
}

@Composable
private fun Heading(text: String, t: Tokens) {
    Text(text, color = t.muted, style = SctType.sub, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
}

/**
 * D177·D183: pairing goes only through Tailscale. With a VPN up, Android makes it the app's default network; it counts
 * as Tailscale only when it holds a tailnet address (another VPN app does not). Sockets and name lookup are bound to
 * it, so a VPN that drops midway fails the pairing instead of going out on the carrier's network. Null otherwise.
 */
private fun tailnetRoute(context: android.content.Context): Pairing.Route? {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
    val network = cm.activeNetwork ?: return null
    val vpn = cm.getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    val tailscale = cm.getLinkProperties(network)?.linkAddresses?.any { Pairing.inTailnet(it.address) } == true
    return if (vpn && tailscale) Pairing.Route(network.socketFactory) { network.getAllByName(it).toList() } else null
}

/** D161: why pairing stopped, in the person's language; anything else (a network error) as it came. */
private fun pairFailure(context: android.content.Context, e: Throwable): String = when ((e as? Pairing.PairingRefused)?.why) {
    Pairing.PairingRefused.Why.NO_VPN -> context.getString(R.string.pair_no_vpn)
    Pairing.PairingRefused.Why.NOT_TAILNET -> context.getString(R.string.pair_not_tailnet)
    Pairing.PairingRefused.Why.CLOSED -> context.getString(R.string.pair_closed)
    Pairing.PairingRefused.Why.WRONG_CODE -> context.getString(R.string.pair_wrong_code)
    Pairing.PairingRefused.Why.UNTRUSTED_REPLY -> context.getString(R.string.pair_untrusted)
    Pairing.PairingRefused.Why.NUMBER_DECLINED -> context.getString(R.string.pair_declined)
    null -> e.message ?: e::class.simpleName.orEmpty()
}
