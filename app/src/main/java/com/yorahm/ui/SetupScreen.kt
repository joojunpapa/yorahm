package com.yorahm.ui

import androidx.annotation.StringRes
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.yorahm.watch.OwnSetup
import com.yorahm.watch.SessionControl
import com.yorahm.watch.SettingsRule
import com.yorahm.watch.WatchState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import com.yorahm.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.yorahm.AppStore
import com.yorahm.ssh.Addresses
import com.yorahm.ssh.HostKey
import com.yorahm.ssh.MachineRow
import com.yorahm.ssh.Machines
import com.yorahm.ssh.Pairing
import com.yorahm.ssh.SshKeys
import com.yorahm.watch.Toggles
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
    /** D254: Yorahm's own session runner on the machines; null on first setup — nothing is linked yet. */
    ownSetup: OwnSetup? = null,
    /** Opened for that: it is what comes into sight first. */
    atRunner: Boolean = false,
    /** D144: the app's skills on a machine (status, install, remove); null on first setup — nothing is linked yet. */
    skill: (suspend (host: String, action: String) -> SessionControl.SkillState?)? = null,
    /** What is known of the machines, null: nothing yet. It is not looked at again all the time. */
    known: () -> WatchState? = { null },
    /** The PC's list is kept, which can be after the phone was put away. */
    onPaired: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val rows = remember { mutableStateListOf<MachineRow>() }
    /** The rows as they are kept, each knowing its machine: what is typed next is measured against that. */
    fun show(all: Machines) { rows.clear(); rows.addAll(all.rows().ifEmpty { listOf(MachineRow(null)) }) }
    val saved = remember { store.hosts().also(::show) }
    var publicLine by remember { mutableStateOf(store.publicLine()) }
    val fetched = remember { mutableStateMapOf<String, Result<HostKey>>() }
    var tick by remember { mutableIntStateOf(0) } // re-read trust after a confirm
    var pcAddress by remember { mutableStateOf(saved.list.firstOrNull()?.addresses?.first()?.host.orEmpty()) }
    var code by remember { mutableStateOf("") }
    var pairStatus by remember { mutableStateOf<PairStatus?>(null) }
    var toggles by remember { mutableStateOf(store.toggles()) }

    /** Pairing brings the PC's list in place of this one, so it says what is not in it any more. */
    fun take(paired: Pairing.Paired) {
        val gone = store.hosts().changesTo(paired.machines).gone
        store.setHosts(paired.machines)
        show(paired.machines)
        fetched.clear()
        tick++
        pairStatus = PairStatus.Done(paired.registered, gone)
        onPaired()
    }

    Column(modifier.background(t.background).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.settings), color = t.text, style = SctType.page)

        Heading(stringResource(R.string.pair_heading), t)
        Text(stringResource(R.string.pair_note), color = t.muted, style = SctType.meta)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(pcAddress, { pcAddress = it.trim() }, Modifier.weight(1.4f), label = { Text(stringResource(R.string.pair_pc_address)) }, keyboardOptions = AS_TYPED, singleLine = true)
            // Digits of other scripts look right and are another code. A password field, so that the keyboard does not learn it.
            OutlinedTextField(
                code, { typed -> code = typed.filter { it in '0'..'9' }.take(6) }, Modifier.weight(1f).padding(start = 6.dp), label = { Text(stringResource(R.string.pair_code)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true,
            )
        }
        Button(enabled = code.length == 6 && pcAddress.isNotBlank() && pairStatus !is PairStatus.Running, onClick = {
            pairStatus = PairStatus.Running(null)
            scope.launch {
                pairStatus = runCatching {
                    val line = publicLine ?: withContext(Dispatchers.Default) { store.generateKey() }.also { publicLine = it }
                    val paired = Pairing.pair(pcAddress, code, android.os.Build.MODEL, line, hasVpn(context)) { n -> pairStatus = PairStatus.Running(n) }
                    val others = store.hosts().changesTo(paired.machines).newKeys
                    if (others.isEmpty()) { take(paired); return@launch }
                    PairStatus.NewKeys(others, paired)
                }.getOrElse { PairStatus.Failed(pairFailure(resources, it)) }
            }
        }) { Text(stringResource(R.string.pair_button)) }
        // With the screen dark, or the app out of sight, Android takes the network away within seconds (15 and later), until there are machines and the watch
        // that keeps it.
        val view = LocalView.current
        val pairing = pairStatus is PairStatus.Running
        DisposableEffect(pairing) {
            view.keepScreenOn = pairing
            onDispose { view.keepScreenOn = false }
        }
        when (val st = pairStatus) {
            is PairStatus.Running -> {
                Text(st.number?.let { stringResource(R.string.pair_confirm_number, it) } ?: stringResource(R.string.pair_connecting), color = t.text, style = SctType.row)
                if (saved.list.isEmpty()) Text(stringResource(R.string.pair_keep_open), color = t.muted, style = SctType.meta)
            }
            is PairStatus.NewKeys -> {
                // The code vouches for the list — but somebody who saw it could send another. A key changes when a machine was set up anew, and never by itself.
                Text(stringResource(R.string.pair_new_key, st.changed.map { it.was }.distinct().joinToString(", ")), color = t.blocked, style = SctType.sub)
                for (c in st.changed) Text(
                    stringResource(R.string.pair_new_key_prints, if (c.now == c.was) c.was else "${c.was} → ${c.now}", c.known, c.sent), color = t.text, style = SctType.codeDense,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { take(st.paired) }) { Text(stringResource(R.string.pair_new_key_yes)) }
                    OutlinedButton(onClick = { pairStatus = PairStatus.Failed(resources.getString(R.string.pair_new_key_kept)) }) { Text(stringResource(R.string.pair_new_key_no)) }
                }
            }
            is PairStatus.Done -> {
                Text(
                    st.registered.entries.joinToString(" · ") { "${it.key} ${resources.getString(if (it.value) R.string.pair_registered else R.string.pair_failed_one)}" }, color = if (st.registered.values.all { it }) t.done else t.blocked,
                )
                if (st.gone.isNotEmpty()) Text(stringResource(R.string.pair_gone, st.gone.joinToString(", ")), color = t.muted, style = SctType.meta)
            }
            is PairStatus.Failed -> Text(stringResource(R.string.pair_failed, st.reason), color = t.blocked, style = SctType.sub)
            null -> {}
        }
        Text(stringResource(R.string.manual_note), color = t.muted, style = SctType.meta, modifier = Modifier.padding(top = 4.dp))

        Heading(stringResource(R.string.machines_heading), t)
        rows.forEachIndexed { i, r ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = r.background, onClick = { for (n in rows.indices) rows[n] = rows[n].copy(background = n == i) })
                    OutlinedTextField(r.name, { rows[i] = r.copy(name = it.trim()) }, Modifier.weight(1f), label = { Text(stringResource(R.string.machine_name)) }, keyboardOptions = AS_TYPED, singleLine = true)
                    OutlinedTextField(r.user, { rows[i] = r.copy(user = it.trim()) }, Modifier.weight(1f).padding(start = 6.dp), label = { Text(stringResource(R.string.machine_user)) }, keyboardOptions = AS_TYPED, singleLine = true)
                }
                // A line of their own that wraps: beside the name one of them would not have been seen whole.
                Row(Modifier.padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(r.addresses, { rows[i] = r.copy(addresses = it) }, Modifier.weight(1f), label = { Text(stringResource(R.string.machine_addresses)) }, keyboardOptions = AS_TYPED)
                    TextButton(onClick = { rows.removeAt(i); if (rows.isEmpty()) rows += MachineRow(null) }) { Text(stringResource(R.string.remove)) }
                }
                r.flaw(rows)?.let { Text(flawText(it), Modifier.padding(start = 48.dp), color = if (it.missing) t.muted else t.blocked, style = SctType.meta) }
            }
        }
        Text(stringResource(R.string.machine_addresses_note), color = t.muted, style = SctType.meta)
        Text(stringResource(R.string.machine_background_note), color = t.muted, style = SctType.meta)
        rows.firstOrNull { it.background }?.let { kept ->
            val name = kept.was?.name ?: kept.name
            val silent = SettingsRule.unheard(known(), name, rows.map { it.was?.name ?: it.name }, listens = toggles.backgroundWatch)
                .map { (host, system) -> stringResource(R.string.machine_system, host, system) }
            if (silent.isNotEmpty()) Text(stringResource(R.string.machine_unheard, name, silent.joinToString(", ")), color = t.text, style = SctType.meta)
        }
        Row {
            TextButton(onClick = { rows += MachineRow(null) }) { Text(stringResource(R.string.machine_add)) }
            Button(enabled = rows.all { it.flaw(rows) == null }, onClick = {
                store.setHosts(Machines.of(rows))
                show(store.hosts())
                fetched.clear() // what was fetched belongs to the addresses as they were
                tick++
            }) { Text(stringResource(R.string.save)) }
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
            val known = tick >= 0 && h.hostKeys.isNotEmpty()
            Column(Modifier.fillMaxWidth()) {
                Text(h.name + if (known) "  " + stringResource(R.string.hostkey_verified) else "", color = t.text)
                val r = fetched[h.name]
                fun fetch() { scope.launch { fetched[h.name] = withContext(Dispatchers.IO) { runCatching { SshKeys.fetchHostKey(h.addresses) } } } }
                when {
                    known -> {}
                    r == null -> TextButton(onClick = ::fetch) { Text(stringResource(R.string.hostkey_fetch)) }
                    r.isFailure -> {
                        Text(stringResource(R.string.hostkey_fetch_failed, r.exceptionOrNull()?.message.orEmpty()), color = t.blocked, style = SctType.meta)
                        TextButton(onClick = ::fetch) { Text(stringResource(R.string.hostkey_fetch)) }
                    }
                    else -> {
                        val key = r.getOrThrow()
                        Text(key.fingerprint, color = t.text, style = SctType.codeDense)
                        TextButton(onClick = {
                            val all = store.hosts().trusting(h.name, key)
                            store.setHosts(all)
                            // The rows go on from it, or the next save would take the key away again.
                            for (n in rows.indices) if (rows[n].was?.name == h.name) rows[n] = rows[n].copy(was = all.list.first { it.name == h.name })
                            tick++
                        }) { Text(stringResource(R.string.hostkey_trust)) }
                    }
                }
            }
        }

        // D55: read anew each time the app leaves the screen; what the notification shows also when the settings are applied.
        Heading(stringResource(R.string.watch_heading), t)
        fun switch(to: Toggles) { store.setToggles(to); toggles = to }
        SwitchRow(R.string.watch_background, R.string.watch_background_note, toggles.backgroundWatch, t) { switch(toggles.copy(backgroundWatch = it)) }
        // Without the connection there is no such notification. It shows off then, and what the person had chosen comes back with the connection.
        SwitchRow(R.string.watch_working, R.string.watch_working_note, toggles.backgroundWatch && toggles.showWorking, t, enabled = toggles.backgroundWatch) { switch(toggles.copy(showWorking = it)) }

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
        SwitchRow(R.string.list_done_preview, R.string.list_done_preview_note, store.donePreview, t, onChange = store::saveDonePreview)

        // D126: where new sessions go on each machine. Empty = the app guesses from that machine's sessions.
        Heading(stringResource(R.string.folders_heading), t)
        Text(stringResource(R.string.folders_note), color = t.muted, style = SctType.meta)
        for (h in store.hosts().list) {
            var bases by remember(h.name) { mutableStateOf(store.baseFolders(h.name).joinToString(", ")) }
            OutlinedTextField(
                bases, { bases = it; store.setBaseFolders(h.name, it.split(',').map(String::trim).filter(String::isNotEmpty)) },
                Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.folders_label, h.name)) }, singleLine = true,
            )
        }

        ownSetup?.let { OwnSetupSection(store.hosts().list.map { it.name }, it, atRunner, t) }

        skill?.let { SkillSection(store.hosts().list.map { it.name }, it, { host -> SettingsRule.noPlace(known(), host) }, t) }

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

/** A switch with what it does under its name. */
@Composable
private fun SwitchRow(@StringRes name: Int, @StringRes note: Int, on: Boolean, t: Tokens, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(stringResource(name), color = if (enabled) t.text else t.idle, style = SctType.row)
            Text(stringResource(note), color = if (enabled) t.muted else t.idle, style = SctType.meta)
        }
        OnOff(on, t, enabled, onChange)
    }
}

/**
 * D144 · D159: teach the agents on each machine this screen — opening a session beside themselves, showing a file by
 * its path. Writes only the app's skill folders there (core AppSkills), and only when the person presses; Remove
 * takes them away again.
 */
@Composable
private fun SkillSection(hosts: List<String>, skill: suspend (String, String) -> SessionControl.SkillState?, noPlaces: (host: String) -> Boolean, t: Tokens) {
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
        if (noPlaces(h)) Text(stringResource(R.string.skills_no_place, h), color = t.muted, style = SctType.meta)
    }
}

/** Names, logins and addresses. A keyboard that corrects them may put a space after a dot, and a space separates two addresses. */
private val AS_TYPED = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii)

/** What keeps a machine's row from being saved, said where it is. */
@Composable
private fun flawText(flaw: MachineRow.Flaw): String = when (flaw) {
    MachineRow.Flaw.NoName -> stringResource(R.string.machine_no_name)
    MachineRow.Flaw.BadName -> stringResource(R.string.machine_bad_name)
    MachineRow.Flaw.NameTwice -> stringResource(R.string.machine_name_twice)
    MachineRow.Flaw.NoUser -> stringResource(R.string.machine_no_user)
    is MachineRow.Flaw.Address -> when (flaw.why.why) {
        Addresses.Unreadable.Why.NONE -> stringResource(R.string.machine_no_address)
        Addresses.Unreadable.Why.TOO_MANY -> stringResource(R.string.machine_too_many, Addresses.MOST)
        Addresses.Unreadable.Why.PART -> stringResource(R.string.machine_bad_address, flaw.why.part.orEmpty())
    }
}

private sealed interface PairStatus {
    data class Running(val number: Int?) : PairStatus
    /** Machines that the phone knows by another key than the PC says now: nothing is kept before the person has agreed. */
    data class NewKeys(val changed: List<Machines.NewKey>, val paired: Pairing.Paired) : PairStatus
    data class Done(val registered: Map<String, Boolean>, val gone: List<String>) : PairStatus
    data class Failed(val reason: String) : PairStatus
}

@Composable
private fun Heading(text: String, t: Tokens) {
    Text(text, color = t.muted, style = SctType.sub, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
}

private fun hasVpn(context: Context): Boolean {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
    return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
}

/** D161: why pairing stopped, in the person's language; anything else as it came. */
private fun pairFailure(resources: android.content.res.Resources, e: Throwable): String = when ((e as? Pairing.PairingRefused)?.why) {
    Pairing.PairingRefused.Why.NOT_AN_ADDRESS -> resources.getString(R.string.pair_not_an_address)
    Pairing.PairingRefused.Why.NO_ANSWER -> resources.getString(R.string.pair_no_answer, Pairing.PORT)
    Pairing.PairingRefused.Why.NEEDS_VPN -> resources.getString(R.string.pair_no_vpn)
    Pairing.PairingRefused.Why.NOT_RUNNING -> resources.getString(R.string.pair_not_running)
    Pairing.PairingRefused.Why.CLOSED -> resources.getString(R.string.pair_closed)
    Pairing.PairingRefused.Why.WRONG_CODE -> resources.getString(R.string.pair_wrong_code)
    Pairing.PairingRefused.Why.CODE_USED_UP -> resources.getString(R.string.pair_code_used_up)
    Pairing.PairingRefused.Why.OLD_TOOL -> resources.getString(R.string.pair_old_tool)
    Pairing.PairingRefused.Why.OLD_APP -> resources.getString(R.string.pair_old_app)
    Pairing.PairingRefused.Why.UNTRUSTED_REPLY -> resources.getString(R.string.pair_untrusted)
    Pairing.PairingRefused.Why.NUMBER_DECLINED -> resources.getString(R.string.pair_declined)
    null -> e.message ?: e::class.simpleName.orEmpty()
}
