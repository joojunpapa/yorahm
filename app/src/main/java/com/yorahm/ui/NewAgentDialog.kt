package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yorahm.AppStore
import com.yorahm.core.hc.LaunchSpec
import com.yorahm.watch.NewSessionRule
import com.yorahm.watch.NoStart
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** What the window hands back to open a session (D98·D101); [bases] = where a bare name is looked for (D126). */
data class NewAgent(val host: String, val project: String, val folder: String?, val command: String, val spec: LaunchSpec, val bases: List<String> = emptyList())

private val SpecSaver = listSaver<LaunchSpec, String?>({ it.fields() }, LaunchSpec::of)

/** An hc name from a folder name: lower case, a-z 0-9 - _, at most 32 (hc's rule). */
fun sessionName(folder: String): String =
    folder.trimEnd('/').substringAfterLast('/').lowercase().replace(Regex("[^a-z0-9_-]"), "-").trim('-').take(32)

/**
 * The new-agent window (D101): the command that will be typed, on top and editable; then machine and
 * name (D98), kind, saved sets, command name, model · effort · permission mode · persona as pills, MCP files of that
 * machine, Telegram, extra options. Pills rather than dropdowns or sliders: every value in sight, one tap.
 * Both ways: typing in the line updates the pills (flags it does not know go to extra options, word for
 * word), and a pill rewrites the line from the choices — so hand-typed parts survive a later tap.
 */
@Composable
fun NewAgentDialog(
    hosts: List<String>,
    /** Why no session can be begun on a machine; null where one can. */
    noStart: (host: String) -> NoStart?,
    commandNames: List<String>,
    presets: List<AppStore.Preset>,
    initial: LaunchSpec,
    linked: (host: String) -> Boolean,
    busy: Boolean,
    error: String?,
    folders: List<String>,
    t: Tokens,
    loadCodexModels: suspend (host: String) -> List<com.yorahm.core.transcript.CodexTranscript.Model>,
    loadAgyModels: suspend (host: String) -> List<com.yorahm.core.transcript.AgyTranscript.Model>,
    loadMcps: suspend (host: String) -> List<String>,
    loadAgents: suspend (host: String, project: String?) -> List<String>,
    loadFolders: suspend (host: String) -> com.yorahm.watch.SessionControl.Folders?,
    onSavePreset: (AppStore.Preset) -> Unit,
    onDismiss: () -> Unit,
    onCreate: (NewAgent) -> Unit,
) {
    // All that is chosen and typed outlives this screen, which is made anew where the phone is turned or connected to a desk.
    var host by rememberSaveable { mutableStateOf(NewSessionRule.first(hosts, noStart)) }
    var hostByHand by rememberSaveable { mutableStateOf(false) }
    var project by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var spec by rememberSaveable(stateSaver = SpecSaver) { mutableStateOf(initial) }
    var line by rememberSaveable { mutableStateOf(initial.line()) }
    var presetName by rememberSaveable { mutableStateOf("") }
    var mcps by remember { mutableStateOf(emptyList<String>()) }
    var personas by remember { mutableStateOf(emptyList<String>()) }
    val codex = spec.command == "codex"
    val agy = spec.command == "agy"
    var codexModels by remember(host) { mutableStateOf(emptyList<com.yorahm.core.transcript.CodexTranscript.Model>()) }
    var agyModels by remember(host) { mutableStateOf(emptyList<com.yorahm.core.transcript.AgyTranscript.Model>()) }
    // All that is asked of a machine is asked again once it is linked: right after the pairing that takes some seconds.
    val up = linked(host)
    LaunchedEffect(host, up, codex) {
        if (codex) codexModels = loadCodexModels(host).filter { LaunchSpec.usableModel(it.id) }
    }
    LaunchedEffect(host, up, agy) {
        if (agy) agyModels = loadAgyModels(host).filter { LaunchSpec.usableModel(it.id) }
    }
    LaunchedEffect(host, up) { mcps = loadMcps(host).filter(LaunchSpec::usableMcp) }
    // D126: folders first — where this machine's sessions work, and what is under its base folders.
    var choices by remember(host) { mutableStateOf<com.yorahm.watch.SessionControl.Folders?>(null) }
    var asked by remember(host, up) { mutableStateOf(false) }
    var sameName by rememberSaveable { mutableStateOf(true) }
    // What was there before the link went can be gone by now, so an answer that does not come leaves none.
    LaunchedEffect(host, up) { choices = if (up) loadFolders(host) else null; asked = up }
    val settled = NewSessionRule.settled(host, hostByHand, hosts, noStart)
    LaunchedEffect(settled) { if (settled != host) { host = settled; folder = "" } }
    fun pick(path: String) { folder = path; hostByHand = true; if (sameName) project = sessionName(path) }
    fun short(path: String) = choices?.home?.let { h -> if (path.startsWith("$h/")) "~/" + path.removePrefix("$h/") else path } ?: path
    LaunchedEffect(host, up, project) { kotlinx.coroutines.delay(500); personas = loadAgents(host, project.ifBlank { null }).filter(LaunchSpec::usableAgent) }

    fun choose(next: LaunchSpec) { spec = next; line = next.line() }
    fun typed(text: String) { line = text.replace('\n', ' '); LaunchSpec.parse(line)?.let { spec = it } }

    val place = rememberKeptScroll()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_agent_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f, fill = false).heightIn(max = 560.dp).verticalScroll(place.state), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // ① what will actually be typed — edit it right here
                Text(stringResource(R.string.command_to_run), color = t.muted, style = SctType.meta)
                OutlinedTextField(
                    line, ::typed, Modifier.fillMaxWidth(),
                    textStyle = SctType.code,
                )

                // ② machine, folder, name (D98·D126)
                Label(stringResource(R.string.label_machine), t, place)
                Pills(hosts, host, t, enabled = { noStart(it) == null }) { host = it; hostByHand = true; folder = "" }
                for ((each, why) in NewSessionRule.grey(hosts, noStart)) Text(noStartText(each, why), color = t.muted, style = SctType.meta)
                Label(stringResource(R.string.label_folder), t, place)
                val c = choices
                if (c == null) {
                    when (NewSessionRule.folders(host, noStart, up, asked, loaded = false)) {
                        NewSessionRule.Folders.COMING -> R.string.loading
                        NewSessionRule.Folders.NOT_LINKED -> R.string.folders_not_linked
                        NewSessionRule.Folders.UNREAD -> R.string.folders_unread
                        NewSessionRule.Folders.NOTHING -> null
                    }?.let { Text(stringResource(it), color = t.muted, style = SctType.meta) }
                } else {
                    if (c.used.isNotEmpty()) {
                        Text(stringResource(R.string.folders_in_use), color = t.muted, style = SctType.meta)
                        FolderChips(c.used, folder, t, ::pick) { short(it) }
                    }
                    c.bases.forEach { (base, under) ->
                        Text(short(base), color = t.muted, style = SctType.meta)
                        if (under == null) Text(stringResource(R.string.folder_missing), color = t.blocked, style = SctType.meta)
                        else FolderChips(under.map { "$base/$it" }, folder, t, ::pick) { it.substringAfterLast('/') }
                    }
                }
                if (folders.isNotEmpty()) FolderChips(folders, folder, t, ::pick) { short(it) } // found two (D98)
                OutlinedTextField(folder, { folder = it.trim(); hostByHand = true; if (sameName && folder.isNotEmpty()) project = sessionName(folder) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.folder_path)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(sameName, { sameName = it; if (it && folder.isNotEmpty()) project = sessionName(folder) })
                    Text(stringResource(R.string.folder_as_name), style = SctType.row)
                }
                OutlinedTextField(project, { project = it.trim() }, label = { Text(stringResource(R.string.session_name)) }, singleLine = true, enabled = !(sameName && folder.isNotEmpty()))

                // D102 keeps the shell choice unavailable while agent presets select their own launch flags.
                Label(stringResource(R.string.label_kind), t, place)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!codex && !agy, { if (codex || agy) choose(LaunchSpec()) }, { Text("Claude") })
                    FilterChip(codex, { if (!codex) choose(LaunchSpec(command = "codex")) }, { Text("Codex") })
                    FilterChip(agy, { if (!agy) choose(LaunchSpec(command = "agy")) }, { Text("Antigravity") })
                    FilterChip(false, {}, { Text(stringResource(R.string.kind_later, "bash")) }, enabled = false)
                }

                run {
                    // A pill that means "leave it out of the command"; no flag value looks like it.
                    val default = stringResource(R.string.pill_default)
                    val none = stringResource(R.string.pill_none)
                    // ④ saved sets
                    if (presets.isNotEmpty()) {
                        Label(stringResource(R.string.saved_sets), t, place)
                        Pills(presets.map { it.name }, null, t) { name -> choose(presets.first { it.name == name }.spec) }
                    }
                    when {
                        codex -> {
                            Label(stringResource(R.string.model), t, place)
                            val models = (codexModels.map { it.id } + listOfNotNull(spec.model)).distinct()
                            Pills(listOf(default) + models, spec.model ?: default, t) {
                                choose(spec.copy(model = it.takeUnless { v -> v == default }, effort = null))
                            }
                            Label(stringResource(R.string.codex_reasoning), t, place)
                            val efforts = (codexModels.firstOrNull { it.id == spec.model }?.efforts
                                ?: codexModels.flatMap { it.efforts }.distinct().ifEmpty { listOf("low", "medium", "high", "xhigh") })
                                .filter { it in LaunchSpec.CODEX_EFFORTS }
                            Pills(listOf(default) + (efforts + listOfNotNull(spec.effort)).distinct(), spec.effort ?: default, t) {
                                choose(spec.copy(effort = it.takeUnless { v -> v == default }))
                            }
                            Label(stringResource(R.string.permission_mode), t, place)
                            val approveForMe = stringResource(R.string.codex_approve_for_me)
                            val selectedPermission = if (spec.permissionMode == "approveForMe") approveForMe else default
                            Pills(listOf(default, approveForMe), selectedPermission, t) {
                                choose(spec.copy(permissionMode = if (it == approveForMe) "approveForMe" else null))
                            }
                        }
                        agy -> {
                            Label(stringResource(R.string.model), t, place)
                            val models = (agyModels.map { it.id } + listOfNotNull(spec.model)).distinct()
                            Pills(listOf(default) + models, spec.model ?: default, t) {
                                choose(spec.copy(model = it.takeUnless { v -> v == default }))
                            }
                            Label("effort", t, place)
                            Pills(listOf(default) + LaunchSpec.AGY_EFFORTS, spec.effort ?: default, t) {
                                choose(spec.copy(effort = it.takeUnless { v -> v == default }))
                            }
                            Label(stringResource(R.string.permission_mode), t, place)
                            Pills(listOf(default) + LaunchSpec.AGY_MODES, spec.permissionMode ?: default, t) {
                                choose(spec.copy(permissionMode = it.takeUnless { v -> v == default }))
                            }
                        }
                        else -> {
                            Label(stringResource(R.string.command_name), t, place)
                            Pills(commandNames.filterNot { it == "codex" || it == "agy" }, spec.command, t) { choose(spec.copy(command = it)) }
                            Label(stringResource(R.string.model), t, place)
                            Pills(listOf(default) + LaunchSpec.MODELS, spec.model ?: default, t) { choose(spec.copy(model = it.takeIf { v -> v != default })) }
                            Label("effort", t, place)
                            Pills(listOf(default) + LaunchSpec.EFFORTS, spec.effort ?: default, t) { choose(spec.copy(effort = it.takeIf { v -> v != default })) }
                            Label(stringResource(R.string.permission_mode), t, place)
                            Pills(listOf(default) + LaunchSpec.PERMISSION_MODES, spec.permissionMode ?: default, t) { choose(spec.copy(permissionMode = it.takeIf { v -> v != default })) }
                            if (personas.isNotEmpty() || spec.agent != null) {
                                Label(stringResource(R.string.persona), t, place)
                                Pills(listOf(none) + (personas + listOfNotNull(spec.agent)).distinct(), spec.agent ?: none, t) { choose(spec.copy(agent = it.takeIf { v -> v != none })) }
                            }
                            if (mcps.isNotEmpty()) {
                                Label("MCP", t, place)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    mcps.forEach { f ->
                                        val on = f in spec.mcpConfigs
                                        FilterChip(on, { choose(spec.copy(mcpConfigs = if (on) spec.mcpConfigs - f else spec.mcpConfigs + f)) }, { Text(f.substringAfterLast('/')) })
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.telegram_channel), Modifier.weight(1f), style = SctType.row)
                                OnOff(spec.telegram, t) { choose(spec.copy(telegram = it)) }
                            }
                        }
                    }
                    OutlinedTextField(spec.extra, { v -> runCatching { spec.copy(extra = v.replace('\n', ' ')) }.getOrNull()?.let(::choose) }, label = { Text(stringResource(R.string.extra_options)) }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(presetName, { presetName = it.trim() }, Modifier.weight(1f), label = { Text(stringResource(R.string.set_name)) }, singleLine = true)
                        TextButton(onClick = { onSavePreset(AppStore.Preset(presetName, spec)); presetName = "" }, enabled = presetName.isNotEmpty()) { Text(stringResource(R.string.save)) }
                    }
                }
            }
            // Not at the end of what scrolls: there nobody saw it, and Open seemed to do nothing.
            error?.let { Text(it, color = t.error, style = SctType.sub) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(NewAgent(host, project, folder.ifBlank { null }, line.trim(), LaunchSpec.parse(line) ?: spec, choices?.bases?.keys?.toList().orEmpty())) },
                enabled = NewSessionRule.opens(host, noStart, project, line, busy),
            ) { Text(stringResource(if (busy) R.string.opening else R.string.open)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}


@Composable
private fun FolderChips(paths: List<String>, selected: String, t: Tokens, onPick: (String) -> Unit, label: (String) -> String) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        paths.forEach { p -> FilterChip(p == selected, { onPick(p) }, { Text(label(p), style = SctType.meta) }) }
    }
}

@Composable
private fun Label(text: String, t: Tokens, place: KeptScroll) = Text(text, place.mark(text), color = t.muted, style = SctType.meta, fontWeight = FontWeight.SemiBold)

@Composable
private fun Pills(values: List<String>, selected: String?, t: Tokens, enabled: (String) -> Boolean = { true }, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { v -> FilterChip(v == selected, { onPick(v) }, { Text(v) }, enabled = enabled(v)) }
    }
}

@Composable
private fun noStartText(host: String, why: NoStart): String = when (why.why) {
    NoStart.Why.NO_SYSTEM -> stringResource(R.string.no_start_no_system, host)
    NoStart.Why.CANNOT -> stringResource(R.string.no_start_cannot, host, why.system)
    NoStart.Why.NOT_RUNNING -> stringResource(R.string.no_start_not_running, host, why.system)
}
