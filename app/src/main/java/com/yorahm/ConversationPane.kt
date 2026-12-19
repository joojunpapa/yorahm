package com.yorahm

import androidx.compose.ui.platform.LocalResources
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.input.Attachments
import com.yorahm.core.cache.ProgressGate
import com.yorahm.core.cache.Transfer
import com.yorahm.core.hc.Pickers
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.SlashCommands
import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.ContextGauge
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.modelName
import com.yorahm.core.transcript.promptOf
import com.yorahm.ui.agyChatUsage
import com.yorahm.ui.codexChatUsage
import com.yorahm.watch.AgyQuotaView
import com.yorahm.watch.CodexQuotaView
import com.yorahm.watch.CodexQuotaReading
import com.yorahm.ui.AttachFrom
import com.yorahm.ui.ConversationActions
import com.yorahm.ui.ConversationScreen
import com.yorahm.ui.ModelEffortDialog
import com.yorahm.ui.OddLinesDialog
import com.yorahm.ui.SubagentsDialog
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.ui.shownAs
import com.yorahm.watch.KeyPadRule
import com.yorahm.watch.SessionControl
import com.yorahm.watch.Supervisor
import com.yorahm.watch.WatchState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.yorahm.core.input.UploadReport

/**
 * One conversation (D11·D97): its transcript feed, the input and its actions, model·effort, files and subagents. The
 * phone shows one full screen; a wide screen (D131) shows one per pane, each on its own.
 *
 * [address] = `host/tN`, or `host/tN#agentId` for a subagent (read only, D22). [onOpen] puts another address in this
 * place (a subagent, or back from it); [onBack] = the phone's back (null on a wide screen: panes have no back);
 * [paneItems] = a wide screen's pane menu items, first in the header's ⋯ (D138 · D151).
 */
@Composable
fun ConversationPane(
    app: SctApp,
    sup: Supervisor,
    control: SessionControl,
    state: WatchState,
    now: Long,
    started: Boolean,
    address: String,
    t: Tokens,
    quota: CodexQuotaView,
    refreshQuota: () -> Unit,
    agyQuota: AgyQuotaView,
    refreshAgyQuota: () -> Unit,
    onOpen: (String) -> Unit,
    onBack: (() -> Unit)?,
    onEnd: (String) -> Unit,
    paneItems: List<com.yorahm.ui.MenuEntry>? = null,
    modifier: Modifier = Modifier,
) {
    val terminal = state.sessions[address]
    var launch by remember(address) { mutableStateOf(app.store.codexLaunch(address)) }
    launch?.let { pending ->
        CodexStartupPane(
            app, control, address, terminal, started, pending, t, onBack, onEnd, paneItems.orEmpty(), modifier,
            onLaunch = {
                app.store.saveCodexLaunch(address, it)
                launch = it
            },
        )
        return
    }
    var agyLaunch by remember(address) { mutableStateOf(app.store.agyLaunch(address)) }
    agyLaunch?.let { pending ->
        AgyStartupPane(
            app, control, address, terminal, started, pending, t, onBack, onEnd, paneItems.orEmpty(), modifier,
            onLaunch = {
                app.store.saveAgyLaunch(address, it)
                agyLaunch = it
            },
        )
        return
    }
    val codex = terminal?.let { it.foreground == "codex" || it.status?.app == "codex" } == true
    val agy = terminal?.let { it.foreground == "agy" || it.status?.app == "antigravity" } == true
    var terminalView by remember(address) { mutableStateOf(false) }
    if (terminal != null && (codex || agy) && terminalView) {
        val chatEntry = com.yorahm.ui.MenuEntry(stringResource(R.string.codex_chat_view), onClick = { terminalView = false })
        CodexPane(
            app, control, terminal, started, t, onBack, onEnd, paneItems.orEmpty() + chatEntry, modifier,
            fallbackName = if (agy) "Antigravity" else "Codex",
        )
        return
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    var busy by remember(address) { mutableStateOf(false) }

    /** Runs one action at a time; returns its result to [then] on the main thread. */
    fun act(action: suspend () -> ActionResult, then: (ActionResult) -> Unit) {
        if (busy) return
        busy = true
        scope.launch { val r = action(); busy = false; then(r) }
    }

    val agentId = address.substringAfter('#', "").ifEmpty { null }
    val base = address.substringBefore('#')
    // The feed reads this one transcript only while the screen shows it and the app is in front (D97). One feed per
    // conversation for the app's life (D148): back from the background it shows what it held at once and the new
    // records join it; one the app no longer holds starts from its copy on disk.
    val feed = remember(address) { app.feeds.get(base, agentId, sup::connection) }
    val nonClaude = codex || agy
    DisposableEffect(feed, started, sup, nonClaude) {
        if (started) {
            if (!nonClaude) feed.start(sup::connection)
            app.viewing = app.viewing + base
        }
        onDispose {
            if (started) {
                if (!nonClaude) app.feeds.release(base, agentId)
                app.viewing = app.viewing - base
            }
        }
    }
    val claudeView by feed.view.collectAsState()
    val codexFeed = rememberCodexConversation(base, control, started, codex)
    val agyFeed = rememberAgyConversation(base, control, started, agy)
    val view = when {
        codex -> codexFeed.view
        agy -> agyFeed.view
        else -> claudeView
    }
    val externalCodex = codex && (codexFeed.linked || codexFeed.needsLink)
    var sends by remember(address) { androidx.compose.runtime.mutableIntStateOf(0) }
    val session = state.sessions[base]
    var feedback by remember(address) { mutableStateOf<String?>(null) }
    // D233: files picked for the next message, kept like the draft across tabs and restarts.
    var pending by remember(address) { mutableStateOf(app.drafts.attachments(address)) }
    // Where each is on its way (by its copy's path), and what went up already — a send tried again reuses those.
    var stages by remember(address) { mutableStateOf(mapOf<String, Attachments.Stage>()) }
    var uploaded by remember(address) { mutableStateOf(mapOf<String, String>()) }
    LaunchedEffect(address, pending) { app.drafts.putAttachments(address, pending) }
    // Kept outside the screen: a tab not shown, the background or a restart drops the screen with all it remembers.
    var draft by remember(address) { mutableStateOf(app.drafts.get(address)) }
    LaunchedEffect(address, draft) { app.drafts.put(address, draft) }
    val report: (ActionResult) -> Unit = { r -> feedback = if (r.ok) null else actionMessage(context, r.why) }
    var picking by remember(address) { mutableStateOf(false) }
    var agyModelNotice by remember(address) { mutableStateOf(false) }
    // D104: a / command may open a menu on the terminal; look once after it, and again after each key.
    var menu by remember(address) { mutableStateOf(SessionControl.Menu(false, false)) }
    var codexApproval by remember(address) { mutableStateOf<Prompt.Permission?>(null) }
    var agyApproval by remember(address) { mutableStateOf<Prompt.Permission?>(null) }
    // Read inside coroutines that outlive a recomposition: the session as it is when each read begins and ends.
    val current by androidx.compose.runtime.rememberUpdatedState(session)
    val appPicking by androidx.compose.runtime.rememberUpdatedState(picking || agyModelNotice)
    // D173 · D240: a menu read while a question/permission dialog or the app's own model picker shows is not kept.
    suspend fun readMenu(): SessionControl.Menu? {
        val pickingBefore = appPicking || (agy && control.isAgyPickerRunning())
        if (pickingBefore) return null
        if (codex) {
            val screen = control.codexScreen(base) ?: return null
            val lines = screen.lines().map(String::trimEnd)
            val currentSession = current
            val head = lines.indexOfLast { it.trim() == "Would you like to run the following command?" }
            val firstOption = lines.indexOfLast { CODEX_APPROVAL.matches(it) }
            val turn = currentSession?.turn
            codexApproval = if (currentSession?.state == DisplayState.BLOCKED &&
                currentSession.status?.kind == "permission" && turn != null && head >= 0 && firstOption > head &&
                lines.takeLast(5).any { CODEX_MENU.containsMatchIn(it) }
            ) Prompt.Permission(turn, lines.subList(head, firstOption).joinToString("\n").trim()) else null
            val tail = if (head >= 0 && currentSession?.state == DisplayState.BLOCKED) lines.drop(head)
                else lines.filter(String::isNotBlank).takeLast(15)
            val open = current?.state == DisplayState.BLOCKED || tail.takeLast(4).any { CODEX_MENU.containsMatchIn(it) }
            return SessionControl.Menu(open, open, if (open) tail.joinToString("\n").replace("enter default · s session", "OK · session") else null)
        }
        if (agy) {
            val screen = control.agyScreen(base) ?: return null
            val lines = screen.lines().map(String::trimEnd)
            val currentSession = current
            val head = lines.indexOfLast { it.trim() == "Requesting permission for:" }
            val firstOption = lines.indexOfLast { AGY_APPROVAL.matches(it.trim()) }
            val turn = currentSession?.turn
            agyApproval = if (currentSession?.state == DisplayState.BLOCKED &&
                currentSession.status?.kind == "permission" && turn != null && head >= 0 && firstOption > head
            ) Prompt.Permission(turn, lines.subList(head, firstOption).joinToString("\n").trim()) else null
            val tail = if (head >= 0 && currentSession?.state == DisplayState.BLOCKED) lines.drop(head)
                else lines.filter(String::isNotBlank).takeLast(15)
            val open = (current?.state == DisplayState.BLOCKED && agyApproval == null) ||
                tail.takeLast(5).any { AGY_MENU.containsMatchIn(it) }
            val raw = SessionControl.Menu(open, open, if (open) tail.joinToString("\n") else null)
            val pickingAfter = appPicking || control.isAgyPickerRunning()
            return KeyPadRule.kept(raw, before = null, after = null, appPickingBefore = pickingBefore, appPickingAfter = pickingAfter)
        }
        val before = current?.let(::promptOf)
        return control.menuOnScreen(base)?.let {
            KeyPadRule.kept(it, before, current?.let(::promptOf), appPickingBefore = pickingBefore, appPickingAfter = appPicking)
        }
    }
    // A failed read leaves the menu as it was: closing it took the keys away with a dialog still open.
    fun checkMenu() { scope.launch { delay(900); readMenu()?.let { menu = it } } }
    // A menu may already be open when the conversation opens (left from the desktop, or before an update), or open
    // just after: a new session draws its startup dialog seconds after the app opens it (2026-12-04, the
    // autocompact notice — the first read had found none and the app looked no more, so it showed nothing until a
    // send was refused). Look for 15 s once the session's machine is linked; stop when a menu is found.
    LaunchedEffect(base, started, codex, agy) {
        if (!started) return@LaunchedEffect
        repeat(10) {
            readMenu()?.let { menu = it; if (it.open) return@LaunchedEffect }
            delay(1_500)
        }
    }
    // A menu closed on the terminal (Esc there) sends no event of its own, but the session moves on: look again, or
    // the pad and the old menu stay (2026-12-03: a dialog already gone still showed while it worked).
    // Waiting on something with no buttons of its own: read what it asks, shown over the key pad.
    LaunchedEffect(session?.state, session?.status?.msg) { if (menu.open || session?.state == DisplayState.BLOCKED) checkMenu() }
    // D119: the session machine's skills and commands, for the / suggestions under the input box.
    var slashNames by remember(base) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(base, session?.cwd, started, nonClaude) { if (started && !nonClaude) slashNames = control.commands(base, session?.cwd) }
    fun openCodexCommand(command: String, then: (ActionResult) -> Unit = report) {
        act({ control.codexCommand(base, command) }) { result ->
            then(result)
            if (result.ok) checkMenu()
        }
    }
    fun takeBack(file: Attachments.Pending) {
        pending = pending - file
        stages = stages - file.local
        uploaded = uploaded - file.local
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { java.io.File(file.local).delete() }
    }
    /** D233: the waiting files up to the machine, then pasted with [words]; nothing sent if one fails to go up. */
    fun sendWithFiles(words: String) {
        if (busy) return
        val files = pending
        busy = true
        scope.launch {
            val paths = mutableListOf<String>()
            feedback = null
            for (f in files) {
                uploaded[f.local]?.let { paths += it; continue }
                stages = stages + (f.local to Attachments.Stage.UPLOADING)
                val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { java.io.File(f.local).inputStream().use { control.upload(base, session?.name, f.name, it) } }.getOrNull()
                }
                if (path == null) {
                    busy = false
                    stages = stages + (f.local to Attachments.Stage.FAILED)
                    feedback = resources.getString(R.string.upload_one_failed)
                    if (draft.isBlank()) draft = words // the message did not go: the words and the cards stay
                    return@launch
                }
                uploaded = uploaded + (f.local to path)
                stages = stages + (f.local to Attachments.Stage.SENT)
                paths += path
            }
            // D233: pasted apart as a person does in the terminal — every agent then takes them as pictures.
            val r = control.sendFiles(base, paths, words)
            busy = false
            if (!r.ok) {
                report(r)
                if (draft.isBlank()) draft = words // up already (kept for a retry), not sent: the words come back
                if (r.why == "menu") { menu = menu.copy(open = true); checkMenu() }
                return@launch
            }
            sends++ // D149: the conversation goes to the newest
            feedback = null
            pending = emptyList()
            stages = emptyMap()
            uploaded = emptyMap()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { files.forEach { java.io.File(it.local).delete() } }
        }
    }
    val actions = object : ConversationActions {
        override fun send(text: String) {
            // D233: waiting files go up first, then the message with their paths — not with a / command.
            if (pending.isNotEmpty() && !text.trimStart().startsWith("/")) { sendWithFiles(text); return }
            sends++ // D149: the conversation goes to the newest
            val sent: (ActionResult) -> Unit = { r ->
                report(r)
                if (!r.ok && draft.isBlank()) draft = text // refused (a menu open, waiting for an answer): keep the words
                when {
                    // The key pad shows, with the menu the helper saw when it refused (D127) — on 2026-12-04 it showed the
                    // refusal's line alone: no keys, no words, answered in a terminal app.
                    r.why == "menu" -> r.text?.let { menu = SessionControl.Menu.of(it, open = true) } ?: run { menu = menu.copy(open = true); checkMenu() }
                    // After a / command, and after any try while a menu shows — it may have been closed on the terminal.
                    menu.open || (r.ok && text.trimStart().startsWith("/")) -> checkMenu()
                }
            }
            if (codex) {
                if (text.trim() in setOf("/model", "/status", "/permissions")) openCodexCommand(text.trim(), sent)
                else act({ control.send(base, text) }, sent)
                return
            }
            if (agy) {
                val trimmed = text.trim()
                if (trimmed == "/model" || trimmed.startsWith("/model ") || trimmed == "/effort" || trimmed.startsWith("/effort ")) {
                    // AGY's in-session /model and /effort overwrite host global settings.json (D236).
                    agyModelNotice = true
                    return
                }
                act({ control.send(base, text) }, sent)
                return
            }
            when (val route = SlashCommands.route(text)) {
                // Claude Code's own picker saves a global default on Enter — the session-only buttons instead (D103).
                SlashCommands.Route.Picker -> picking = true
                is SlashCommands.Route.Blocked -> { feedback = resources.getString(R.string.slash_blocked, route.name); if (draft.isBlank()) draft = text }
                SlashCommands.Route.Keys -> act({ control.command(base, text.trim()) }, sent)
                SlashCommands.Route.Send -> act({ control.send(base, text) }, sent)
            }
        }
        override fun answer(prompt: Prompt, keys: List<String>, after: () -> Unit) = act({
            when {
                codex && prompt is Prompt.Permission -> control.codexAnswer(base, prompt, keys == prompt.allow)
                agy && prompt is Prompt.Permission -> control.agyAnswer(base, prompt, keys == prompt.allow)
                else -> control.answer(base, prompt, keys)
            }
        }) { r ->
            report(r)
            if (codex || agy) checkMenu()
            if (r.ok) scope.launch { delay(400); after() } // let the terminal draw the next step before reading it
        }
        override fun answerText(prompt: Prompt, key: String, text: String, after: () -> Unit) =
            act({ control.answerText(base, prompt, key, text) }) { r ->
                report(r)
                if (!r.ok && draft.isBlank()) draft = text // not answered: keep the words
                if (r.ok) scope.launch { delay(400); after() }
            }
        override fun question(onRead: (QuestionScreen?) -> Unit) { scope.launch { onRead(control.question(base)) } }
        override fun keys(keys: List<String>) = act({ if (codex) control.codexKeys(base, keys) else control.keys(base, keys) }) { r -> report(r); checkMenu() }
        override fun stop() {
            if (codex || agy) {
                act({ control.keys(base, listOf("esc")) }, report)
                return
            }
            // Claude Code refills the input box with the stopped prompt: clear as many lines as it had, plus spare.
            val lines = view.items.lastOrNull { it is ChatItem.User }?.let { (it as ChatItem.User).text.lines().size } ?: 10
            act({ control.stop(base, (lines + 2).coerceAtMost(200)) }, report)
        }
    }
    // D103: what the transcript says the session runs, or what was just set here (shows in the transcript from the next reply).
    var setModel by remember(address) { mutableStateOf<String?>(null) }
    var setEffort by remember(address) { mutableStateOf<String?>(null) }
    LaunchedEffect(view.model, view.effort) { setModel = null; setEffort = null }
    val shownModel = setModel ?: when {
        codex -> view.model
        agy -> view.model?.let(AgyTranscript::displayModel)
        else -> view.model?.let(::modelName)
    }
    val shownEffort = setEffort ?: view.effort
    var models by remember(address) { mutableStateOf<List<Pickers.ModelOption>?>(null) }
    var pickError by remember(address) { mutableStateOf<String?>(null) }
    var switching by remember(address) { mutableStateOf<Pair<Pickers.ModelOption, String>?>(null) }
    if (picking) {
        LaunchedEffect(Unit) {
            // The picker knows the session's current model (✔) and effort — fresher than the last reply in the transcript.
            val m = control.models(base)
            m?.options?.firstOrNull { it.current }?.let { setModel = it.shownAs }
            m?.effort?.let { setEffort = it }
            models = m?.options?.filterNot { it.label.startsWith("Default") }?.let(Pickers::byCapability) ?: emptyList()
        }
        ModelEffortDialog(
            shownModel, shownEffort, models, busy, pickError, t,
            onModel = { m ->
                act({ control.setModel(base, m.label, m.shownAs) }) { r ->
                    when {
                        r.ok -> { setModel = m.shownAs; pickError = null }
                        // Claude Code asks once more (the history is read again): the person answers it here.
                        r.why == "confirm" -> { switching = m to (r.text ?: ""); pickError = null }
                        else -> pickError = actionMessage(context, r.why)
                    }
                }
            },
            onEffort = { e -> act({ control.setEffort(base, e) }) { r -> if (r.ok) setEffort = e; pickError = if (r.ok) null else actionMessage(context, r.why) } },
            onDismiss = {
                // Leaving with the warning still up would leave it open on the terminal: answer no first.
                switching?.let { (m, _) -> scope.launch { control.confirmSwitch(base, m.shownAs, yes = false) } }
                switching = null; picking = false; pickError = null; models = null
            },
            confirm = switching?.second,
            onConfirm = { yes ->
                switching?.let { (m, _) ->
                    act({ control.confirmSwitch(base, m.shownAs, yes) }) { r ->
                        switching = null
                        if (yes && r.ok) setModel = m.shownAs
                        pickError = if (r.ok) null else actionMessage(context, r.why)
                    }
                }
            },
        )
    }
    if (agyModelNotice) {
        var agyMenu by remember(address) { mutableStateOf<com.yorahm.core.hc.AgyPickers.ModelMenu?>(null) }
        var agyPickError by remember(address) { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            val loaded = control.agyModelMenu(base)
            if (loaded != null) {
                loaded.options.firstOrNull { it.current }?.let { setModel = it.label }
                loaded.effortCursor?.let { loaded.efforts.getOrNull(it) }?.let { setEffort = it }
                agyMenu = loaded
            } else {
                agyMenu = com.yorahm.core.hc.AgyPickers.ModelMenu(emptyList(), 0, emptyList(), null)
                agyPickError = resources.getString(R.string.why_picker)
            }
        }
        com.yorahm.ui.AgyModelDialog(
            currentModel = shownModel,
            currentEffort = shownEffort,
            menu = agyMenu,
            busy = busy,
            error = agyPickError,
            t = t,
            onModel = { label ->
                act({ control.setAgyModel(base, label) }) { r ->
                    if (r.ok) {
                        setModel = label
                        agyPickError = null
                        // The menu after the switch: its efforts can differ by model (D240). Waits its turn behind any other picker.
                        scope.launch {
                            control.agyModelMenu(base)?.let { m ->
                                agyMenu = m
                                m.effortCursor?.let { m.efforts.getOrNull(it) }?.let { setEffort = it }
                            }
                        }
                    } else {
                        agyPickError = actionMessage(context, r.why)
                    }
                }
            },
            onEffort = { level ->
                act({ control.setAgyEffort(base, level) }) { r ->
                    if (r.ok) {
                        setEffort = level
                        agyPickError = null
                    } else {
                        agyPickError = actionMessage(context, r.why)
                    }
                }
            },
            onTerminal = { agyModelNotice = false; terminalView = true },
            onDismiss = { agyModelNotice = false },
        )
    }
    val codexPicker = if (codex && !externalCodex) com.yorahm.ui.CodexPicker.from(menu.text) else null
    if (codexPicker != null) {
        com.yorahm.ui.CodexPickerDialog(
            codexPicker, busy, feedback, t,
            onPick = { option ->
                act({ control.codexPick(base, codexPicker.heading, option.raw) }) { result ->
                    report(result)
                    checkMenu()
                }
            },
            onClose = { act({ control.codexKeys(base, listOf("esc")) }) { result -> report(result); checkMenu() } },
        )
    }
    val idle = session?.state == DisplayState.DONE || session?.state == DisplayState.IDLE
    // D14·D24: files. Attach = Android's own picker (no storage permission). D233: a pick waits on the phone, as a
    // card over the input box with its ×, and goes up to ~/yorahm-files/<session>/ on that machine only when the message
    // is sent — a file taken back never reaches it. D150: in the order picked, so Claude Code's [Image #n] keep it.
    fun attach(picked: List<android.net.Uri>) {
        if (picked.isEmpty() || busy) return
        busy = true
        scope.launch {
            val uris = picked.take(Attachments.room(pending.size))
            val described = uris.map { Files.describe(context, it) }
            val names = Attachments.namesFor(pending, described.map { it.first })
            var added = 0
            var tooLarge = 0
            val folder = java.io.File(app.drafts.attachDir, address.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            uris.forEachIndexed { i, uri ->
                val size = described[i].second
                if (size != null && size > Files.MAX_BYTES) { tooLarge++; return@forEachIndexed }
                val copy = java.io.File(folder, "${System.currentTimeMillis()}-$i-${names[i].replace(Regex("[/\\\\]"), "_")}")
                val card = Attachments.Pending(copy.path, names[i])
                // The card shows at once with a turning circle; a large video takes a moment to copy.
                pending = pending + card
                stages = stages + (card.local to Attachments.Stage.COPYING)
                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        folder.mkdirs()
                        context.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } } != null
                    }.getOrDefault(false)
                }
                stages = stages - card.local
                if (ok && copy.length() <= Files.MAX_BYTES) added++
                else { if (ok) tooLarge++; pending = pending - card; copy.delete() }
            }
            busy = false
            feedback = Attachments.report(picked.size, added, tooLarge, overLimit = picked.size - uris.size)?.let { uploadMessage(context, it) }
        }
    }
    // Two pickers, the person chooses: photos and videos, or any files. Neither needs a storage permission.
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::attach)
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Attachments.MAX_PICKS), ::attach)
    // D147: a photo or video opens full screen in the app (fetched once into the cache, then shown from it); other
    // files go to another app. Download copies the cached file to the phone's Downloads. Pictures in the chat: D113.
    var viewing by remember(address) { mutableStateOf<String?>(null) }
    var viewerState by remember(address) { mutableStateOf<com.yorahm.ui.ViewerState>(com.yorahm.ui.ViewerState.Loading(0, null)) }
    var viewerNote by remember(address) { mutableStateOf<String?>(null) }
    val host = base.substringBefore('/')
    // D237: each file's fetch, shown on its card. Fetches run beside the conversation — the input stays free — and a
    // file already coming in is not asked for twice.
    val transfers = remember(address) { androidx.compose.runtime.mutableStateMapOf<String, Transfer>() }
    suspend fun fetchShown(path: String): Files.Fetched {
        transfers[path] = Transfer.Running(0, null)
        val total = control.size(base, path)
        transfers[path] = Transfer.Running(0, total)
        val gate = ProgressGate()
        val got = Files.cached(context, host, path, total, { out -> control.download(base, path, out) }) { n ->
            val now = Transfer.Running(n, total)
            if (gate.pass(now, android.os.SystemClock.elapsedRealtime())) transfers[path] = now
        }
        if (got is Files.Fetched.Failed) transfers[path] = Transfer.Failed(got.why)
        return got
    }
    val fileHooks = remember(base, control) {
        object : com.yorahm.ui.FileHooks {
            override fun open(path: String) {
                val kind = com.yorahm.core.transcript.Previews.kindOf(path)
                if (kind == com.yorahm.core.transcript.FileKind.OTHER) {
                    if (transfers[path] is Transfer.Running) return
                    scope.launch {
                        val got = fetchShown(path) as? Files.Fetched.Ready ?: return@launch
                        transfers[path] = Files.openWith(context, got.file)?.let { Transfer.Failed(it) }
                            ?: Transfer.Done(got.file.length(), saved = false)
                    }
                    return
                }
                viewing = path
                viewerNote = null
                viewerState = com.yorahm.ui.ViewerState.Loading(0, null)
                scope.launch {
                    val total = control.size(base, path)
                    viewerState = com.yorahm.ui.ViewerState.Loading(0, total)
                    val got = Files.cached(context, host, path, total, { out -> control.download(base, path, out) }) { n ->
                        if (viewing == path) viewerState = com.yorahm.ui.ViewerState.Loading(n, total)
                    }
                    if (viewing == path) viewerState = when (got) {
                        is Files.Fetched.Ready -> com.yorahm.ui.ViewerState.Ready(got.file)
                        is Files.Fetched.Failed -> com.yorahm.ui.ViewerState.Failed(got.why)
                    }
                }
            }
            override fun save(path: String) {
                if (transfers[path] is Transfer.Running) return
                scope.launch {
                    val got = fetchShown(path) as? Files.Fetched.Ready ?: return@launch
                    val saved = Files.copyToDownloads(context, got.file)
                    transfers[path] = if (saved.ok) Transfer.Done(got.file.length(), saved = true) else Transfer.Failed(saved.message)
                }
            }
            override fun transfer(path: String) = transfers[path]
            override suspend fun thumbnail(path: String) = Thumbs.of(control, base, path)?.asImageBitmap()
        }
    }
    viewing?.let { path ->
        com.yorahm.ui.MediaViewer(
            name = path.substringAfterLast('/'), kind = com.yorahm.core.transcript.Previews.kindOf(path), state = viewerState, feedback = viewerNote,
            onClose = { viewing = null },
            onSave = { file -> scope.launch { viewerNote = Files.copyToDownloads(context, file).message } },
            onOpenWith = { file -> viewerNote = Files.openWith(context, file) },
        )
    }
    var listingSubagents by remember(address) { mutableStateOf(false) }
    var listingOdd by remember(address) { mutableStateOf(false) }
    if (listingOdd) OddLinesDialog(view.unreadable, feed::oddLines, t, onDismiss = { listingOdd = false })
    if (listingSubagents) SubagentsDialog(view.subagents, t, onOpen = { a -> listingSubagents = false; onOpen("$base#$a") }, onDismiss = { listingSubagents = false })
    // From a subagent, back is its conversation; otherwise the phone's back (a wide screen has none).
    val back: (() -> Unit)? = if (agentId != null) ({ onOpen(base) }) else onBack
    fun linkConversation() {
        if (!idle) {
            feedback = resources.getString(R.string.codex_link_busy)
            return
        }
        act({ control.linkCodexConversation(base) }) { result ->
            report(result)
            if (result.ok) scope.launch { codexFeed.update() }
        }
    }
    val menuItems = when {
        codex -> paneItems.orEmpty() + listOfNotNull(
            com.yorahm.ui.MenuEntry(stringResource(R.string.codex_terminal_view), onClick = { terminalView = true }),
            com.yorahm.ui.MenuEntry(stringResource(R.string.codex_quota_refresh), onClick = refreshQuota),
            if (externalCodex) com.yorahm.ui.MenuEntry(stringResource(R.string.codex_link), onClick = ::linkConversation) else null,
        )
        agy -> paneItems.orEmpty() + listOf(
            com.yorahm.ui.MenuEntry(stringResource(R.string.codex_terminal_view), onClick = { terminalView = true }),
            com.yorahm.ui.MenuEntry(stringResource(R.string.agy_quota_refresh), onClick = refreshAgyQuota),
        )
        else -> paneItems
    }
    val reading = if (codex) quota.forSession(base, now) ?: codexFeed.usage?.let {
        CodexQuotaReading(base, it, checkedAtMs = null, stale = true)
    } else null
    val agyReading = if (agy) agyQuota.forSession(base, now) else null
    val headerUsage = when {
        codex -> reading?.let { codexChatUsage(it, state, now, app.store.usageDisplay) }
        agy -> agyReading?.let { agyChatUsage(it, now, app.store.usageDisplay, view.model) }
        else -> null
    }
    val activePrompt = when {
        codex -> codexApproval?.takeIf { session?.state == DisplayState.BLOCKED && session.turn == it.turn }
        agy -> agyApproval?.takeIf { session?.state == DisplayState.BLOCKED && session.turn == it.turn }
        else -> session?.let(::promptOf)
    }
    back?.let { BackHandler(onBack = it) }
    ConversationScreen(
        base, session, state.workTimes[base], view, now,
        prompt = activePrompt, busy = busy, feedback = feedback, attachments = pending, attachmentStages = stages, onTakeBack = ::takeBack, menuOpen = menu.open && codexPicker == null, sideways = menu.sideways, menuText = menu.text,
        slashNames = when {
            codex -> listOf("model", "status", "permissions")
            agy -> listOf("usage", "clear", "compact", "help")
            else -> slashNames
        },
        t = t, actions = actions,
        onBack = back ?: {}, showBack = back != null,
        onOlder = {
            when {
                codex -> scope.launch { codexFeed.update(older = true) }
                agy -> scope.launch { agyFeed.update(older = true) }
                else -> feed.loadOlder()
            }
        },
        onEnd = { onEnd(base) },
        paneItems = if (paneItems == null) null else menuItems, extraMenu = if (paneItems == null) menuItems.orEmpty() else emptyList(),
        sent = sends,
        onModelEffort = if (idle && !menu.open) ({
            when {
                codex -> openCodexCommand("/model")
                agy -> agyModelNotice = true
                else -> picking = true
            }
        }) else null,
        modelEffort = listOfNotNull(shownModel, shownEffort).joinToString(" · ").ifEmpty {
            when {
                codex -> "Codex"
                agy -> "Antigravity"
                else -> null
            }
        },
        contextLeft = when {
            codex -> codexFeed.contextLeft
            agy -> null
            else -> ContextGauge.remainingPercent(view.model, view.contextTokens, view.compactWindow)
        },
        codexUsage = headerUsage,
        codex = codex || agy,
        readOnly = agentId != null || externalCodex,
        emptyContent = if (codex && codexFeed.needsLink) {
            {
                androidx.compose.foundation.layout.Column(
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                ) {
                    androidx.compose.material3.Text(stringResource(R.string.codex_link_description), color = t.muted)
                    androidx.compose.material3.TextButton(onClick = ::linkConversation, enabled = !busy) {
                        androidx.compose.material3.Text(stringResource(R.string.codex_link))
                    }
                }
            }
        } else null,
        readOnlyNote = if (codex && codexFeed.linked) stringResource(R.string.codex_linked_read_only) else null,
        title = agentId?.let { a -> stringResource(R.string.subagent_title, view.subagents.firstOrNull { it.agentId == a }?.description ?: a) },
        onSubagents = { feed.refreshSubagents(); listingSubagents = true },
        onUnreadable = { listingOdd = true },
        onMention = { q -> (view.cwd ?: session?.cwd)?.let { control.files(base, it, q) } ?: emptyList() },
        files = fileHooks, draft = draft, onDraft = { draft = it }, onAttach = { from ->
            when (from) {
                AttachFrom.FILES -> files.launch(arrayOf("*/*"))
                AttachFrom.MEDIA -> media.launch(
                    androidx.activity.result.PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                        .setOrderedSelection(true)
                        .build(),
                )
            }
        },
        modifier = modifier,
    )
}

/** D150 · D161: the words for picks that did not all go in. */
private fun uploadMessage(context: android.content.Context, r: UploadReport): String = when (r) {
    UploadReport.OneTooLarge -> context.getString(R.string.upload_one_too_large)
    UploadReport.OneFailed -> context.getString(R.string.upload_one_failed)
    is UploadReport.Some -> {
        val res = context.resources
        val parts = listOfNotNull(
            r.overLimit.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.upload_over_limit, it, it, Attachments.MAX_PICKS) },
            r.tooLarge.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.upload_too_large, it, it) },
            r.failed.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.upload_failed, it, it) },
        )
        parts.joinToString(" · ") + if (r.uploaded > 0) " — " + res.getQuantityString(R.plurals.upload_rest_in, r.uploaded, r.uploaded) else ""
    }
}

private val CODEX_APPROVAL = Regex("""[› ]*1\. Yes, proceed \(y\)""")
private val CODEX_MENU = Regex("enter (select|confirm|default)|esc (back|close|to cancel)", RegexOption.IGNORE_CASE)
private val AGY_APPROVAL = Regex("""[>› ]*1\.\s+Yes, run command""")
private val AGY_MENU = Regex("Keyboard:.*enter Select|↑/↓ Navigate · enter (Confirm|Select)|esc Go Back|esc Skip", RegexOption.IGNORE_CASE)
