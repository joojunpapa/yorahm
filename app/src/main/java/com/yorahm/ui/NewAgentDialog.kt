package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yorahm.AppStore
import com.yorahm.core.hc.LaunchSpec
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** What the window hands back to open a session (D98·D101); [bases] = where a bare name is looked for (D126). */
data class NewAgent(val host: String, val project: String, val folder: String?, val command: String, val spec: LaunchSpec, val bases: List<String> = emptyList())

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
    commandNames: List<String>,
    presets: List<AppStore.Preset>,
    initial: LaunchSpec,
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
    var host by remember { mutableStateOf(hosts.firstOrNull().orEmpty()) }
    var project by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var spec by remember { mutableStateOf(initial) }
    var line by remember { mutableStateOf(initial.line()) }
    var presetName by remember { mutableStateOf("") }
    var mcps by remember { mutableStateOf(emptyList<String>()) }
    var personas by remember { mutableStateOf(emptyList<String>()) }
    val codex = spec.command == "codex"
    val agy = spec.command == "agy"
    var codexModels by remember(host) { mutableStateOf(emptyList<com.yorahm.core.transcript.CodexTranscript.Model>()) }
    var agyModels by remember(host) { mutableStateOf(emptyList<com.yorahm.core.transcript.AgyTranscript.Model>()) }
    LaunchedEffect(host, codex) {
        if (codex) codexModels = loadCodexModels(host).filter { LaunchSpec.usableModel(it.id) }
    }
    LaunchedEffect(host, agy) {
        if (agy) agyModels = loadAgyModels(host).filter { LaunchSpec.usableModel(it.id) }
    }
    LaunchedEffect(host) { mcps = loadMcps(host).filter(LaunchSpec::usableMcp) }
    // D126: folders first — where this machine's sessions work, and what is under its base folders.
    var choices by remember { mutableStateOf<com.yorahm.watch.SessionControl.Folders?>(null) }
    var sameName by remember { mutableStateOf(true) }
    LaunchedEffect(host) { choices = null; choices = loadFolders(host) }
    fun pick(path: String) { folder = path; if (sameName) project = sessionName(path) }
    fun short(path: String) = choices?.home?.let { h -> if (path.startsWith("$h/")) "~/" + path.removePrefix("$h/") else path } ?: path
    LaunchedEffect(host, project) { kotlinx.coroutines.delay(500); personas = loadAgents(host, project.ifBlank { null }).filter(LaunchSpec::usableAgent) }

    fun choose(next: LaunchSpec) { spec = next; line = next.line() }
    fun typed(text: String) { line = text.replace('\n', ' '); LaunchSpec.parse(line)?.let { spec = it } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_agent_title)) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // ① what will actually be typed — edit it right here
                Text(stringResource(R.string.command_to_run), color = t.muted, style = SctType.meta)
                OutlinedTextField(
                    line, ::typed, Modifier.fillMaxWidth(),
                    textStyle = SctType.code,
                )

                // ② machine, folder, name (D98·D126)
                Label(stringResource(R.string.label_machine), t)
                Pills(hosts, host, t) { host = it; folder = "" }
                Label(stringResource(R.string.label_folder), t)
                val c = choices
                if (c == null) Text(stringResource(R.string.loading), color = t.muted, style = SctType.meta)
                else {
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
                OutlinedTextField(folder, { folder = it.trim(); if (sameName && folder.isNotEmpty()) project = sessionName(folder) }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.folder_path)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(sameName, { sameName = it; if (it && folder.isNotEmpty()) project = sessionName(folder) })
                    Text(stringResource(R.string.folder_as_name), style = SctType.row)
                }
                OutlinedTextField(project, { project = it.trim() }, label = { Text(stringResource(R.string.session_name)) }, singleLine = true, enabled = !(sameName && folder.isNotEmpty()))

                // D102 keeps the shell choice unavailable while agent presets select their own launch flags.
                Label(stringResource(R.string.label_kind), t)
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
                        Label(stringResource(R.string.saved_sets), t)
                        Pills(presets.map { it.name }, null, t) { name -> choose(presets.first { it.name == name }.spec) }
                    }
                    when {
                        codex -> {
                            Label(stringResource(R.string.model), t)
                            val models = (codexModels.map { it.id } + listOfNotNull(spec.model)).distinct()
                            Pills(listOf(default) + models, spec.model ?: default, t) {
                                choose(spec.copy(model = it.takeUnless { v -> v == default }, effort = null))
                            }
                            Label(stringResource(R.string.codex_reasoning), t)
                            val efforts = (codexModels.firstOrNull { it.id == spec.model }?.efforts
                                ?: codexModels.flatMap { it.efforts }.distinct().ifEmpty { listOf("low", "medium", "high", "xhigh") })
                                .filter { it in LaunchSpec.CODEX_EFFORTS }
                            Pills(listOf(default) + (efforts + listOfNotNull(spec.effort)).distinct(), spec.effort ?: default, t) {
                                choose(spec.copy(effort = it.takeUnless { v -> v == default }))
                            }
                            Label(stringResource(R.string.permission_mode), t)
                            val approveForMe = stringResource(R.string.codex_approve_for_me)
                            val selectedPermission = if (spec.permissionMode == "approveForMe") approveForMe else default
                            Pills(listOf(default, approveForMe), selectedPermission, t) {
                                choose(spec.copy(permissionMode = if (it == approveForMe) "approveForMe" else null))
                            }
                        }
                        agy -> {
                            Label(stringResource(R.string.model), t)
                            val models = (agyModels.map { it.id } + listOfNotNull(spec.model)).distinct()
                            Pills(listOf(default) + models, spec.model ?: default, t) {
                                choose(spec.copy(model = it.takeUnless { v -> v == default }))
                            }
                            Label("effort", t)
                            Pills(listOf(default) + LaunchSpec.AGY_EFFORTS, spec.effort ?: default, t) {
                                choose(spec.copy(effort = it.takeUnless { v -> v == default }))
                            }
                            Label(stringResource(R.string.permission_mode), t)
                            Pills(listOf(default) + LaunchSpec.AGY_MODES, spec.permissionMode ?: default, t) {
                                choose(spec.copy(permissionMode = it.takeUnless { v -> v == default }))
                            }
                        }
                        else -> {
                            Label(stringResource(R.string.command_name), t)
                            Pills(commandNames.filterNot { it == "codex" || it == "agy" }, spec.command, t) { choose(spec.copy(command = it)) }
                            Label(stringResource(R.string.model), t)
                            Pills(listOf(default) + LaunchSpec.MODELS, spec.model ?: default, t) { choose(spec.copy(model = it.takeIf { v -> v != default })) }
                            Label("effort", t)
                            Pills(listOf(default) + LaunchSpec.EFFORTS, spec.effort ?: default, t) { choose(spec.copy(effort = it.takeIf { v -> v != default })) }
                            Label(stringResource(R.string.permission_mode), t)
                            Pills(listOf(default) + LaunchSpec.PERMISSION_MODES, spec.permissionMode ?: default, t) { choose(spec.copy(permissionMode = it.takeIf { v -> v != default })) }
                            if (personas.isNotEmpty() || spec.agent != null) {
                                Label(stringResource(R.string.persona), t)
                                Pills(listOf(none) + (personas + listOfNotNull(spec.agent)).distinct(), spec.agent ?: none, t) { choose(spec.copy(agent = it.takeIf { v -> v != none })) }
                            }
                            if (mcps.isNotEmpty()) {
                                Label("MCP", t)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    mcps.forEach { f ->
                                        val on = f in spec.mcpConfigs
                                        FilterChip(on, { choose(spec.copy(mcpConfigs = if (on) spec.mcpConfigs - f else spec.mcpConfigs + f)) }, { Text(f.substringAfterLast('/')) })
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.telegram_channel), Modifier.weight(1f), style = SctType.row)
                                Switch(spec.telegram, { choose(spec.copy(telegram = it)) })
                            }
                        }
                    }
                    OutlinedTextField(spec.extra, { v -> runCatching { spec.copy(extra = v.replace('\n', ' ')) }.getOrNull()?.let(::choose) }, label = { Text(stringResource(R.string.extra_options)) }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(presetName, { presetName = it.trim() }, Modifier.weight(1f), label = { Text(stringResource(R.string.set_name)) }, singleLine = true)
                        TextButton(onClick = { onSavePreset(AppStore.Preset(presetName, spec)); presetName = "" }, enabled = presetName.isNotEmpty()) { Text(stringResource(R.string.save)) }
                    }
                }
                error?.let { Text(it, color = t.error, style = SctType.sub) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(NewAgent(host, project, folder.ifBlank { null }, line.trim(), LaunchSpec.parse(line) ?: spec, choices?.bases?.keys?.toList().orEmpty())) },
                enabled = !busy && host.isNotBlank() && project.isNotBlank() && line.isNotBlank(),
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
private fun Label(text: String, t: Tokens) = Text(text, color = t.muted, style = SctType.meta, fontWeight = FontWeight.SemiBold)

@Composable
private fun Pills(values: List<String>, selected: String?, t: Tokens, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { v -> FilterChip(v == selected, { onPick(v) }, { Text(v) }) }
    }
}
