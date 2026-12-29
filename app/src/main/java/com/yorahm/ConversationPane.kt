package com.yorahm

import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalResources
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.input.Attachments
import com.yorahm.core.cache.ProgressGate
import com.yorahm.core.cache.Transfer
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.state.AgentKind
import com.yorahm.core.state.DisplayState
import com.yorahm.core.transcript.Prompt
import com.yorahm.ui.AttachFrom
import com.yorahm.ui.ConversationActions
import com.yorahm.ui.ConversationScreen
import com.yorahm.ui.OddLinesDialog
import com.yorahm.ui.Quotas
import com.yorahm.ui.SubagentsDialog
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.ui.chatUsage
import com.yorahm.ui.endEntry
import com.yorahm.ui.refreshEntry
import com.yorahm.watch.Ability
import com.yorahm.watch.AgentConversation
import com.yorahm.watch.AgentConversations
import com.yorahm.watch.DialogView
import com.yorahm.watch.MenuReads
import com.yorahm.watch.Outbox
import com.yorahm.watch.ReadingPlace
import com.yorahm.watch.Sending
import com.yorahm.watch.SessionControl
import com.yorahm.watch.Supervisor
import com.yorahm.watch.TerminalRule
import com.yorahm.watch.WatchState
import kotlinx.coroutines.flow.first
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
    quotas: Quotas,
    onOpen: (String) -> Unit,
    onBack: (() -> Unit)?,
    onEnd: (String) -> Unit,
    paneItems: List<com.yorahm.ui.MenuEntry>? = null,
    modifier: Modifier = Modifier,
) {
    val terminal = state.sessions[address]
    val base = address.substringBefore('#')
    // What keeps the session has a say in all that this pane offers.
    val allowed = state.can(base)
    var launch by remember(address) { mutableStateOf(app.store.launch(address)) }
    launch?.let { pending ->
        StartupPane(
            app, control, address, terminal, allowed, started, pending, t, onBack, onEnd, paneItems.orEmpty(), modifier,
            onLaunch = {
                app.store.saveLaunch(address, it)
                launch = it
            },
        )
        return
    }
    val agentId = address.substringAfter('#', "").ifEmpty { null }
    val talks = remember(base, control) { AgentConversations(base, control, app.feeds, sup::connection) }
    val talk = talks.of(terminal?.agent, agentId)
    val agentName = talk.name ?: state.shown(base)
    var terminalView by remember(address) { mutableStateOf(false) }
    val here = talk.state.within(allowed)
    val alone = TerminalRule.alone(terminal, here)
    if (terminal != null && (alone || terminalView && Ability.TERMINAL in here.can)) {
        // The conversation begins with its newest page again after a look at the terminal itself, as if it had just been opened.
        if (alone) Quiet(app, base, started, talk) else DisposableEffect(talks) { talks.forget(); onDispose { } }
        val chatEntry = if (alone) null else com.yorahm.ui.MenuEntry(stringResource(R.string.chat_view), onClick = { terminalView = false })
        TerminalPane(app, control, terminal, allowed, started, t, onBack, onEnd, paneItems.orEmpty() + listOfNotNull(chatEntry), modifier, fallbackName = agentName, plain = talk.name == null)
        return
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val place = remember(address) { app.places.getOrPut(address) { ReadingPlace() } }
    val activity = LocalActivity.current
    DisposableEffect(address) { onDispose { if (activity?.isChangingConfigurations != true) app.places -= address } }
    var busy by remember(address) { mutableStateOf(false) }
    // D268: a message with files on its way. It is the app's, and goes on where this screen does not.
    val message = app.outbox.messages.collectAsState().value[address]
    val sending = message != null && message.end == null

    /** Runs one action at a time; returns its result to [then] on the main thread. */
    fun act(action: suspend () -> ActionResult, then: (ActionResult) -> Unit) {
        if (busy || app.outbox.isGoing(address)) return
        busy = true
        scope.launch { val r = action(); busy = false; then(r) }
    }

    Quiet(app, base, started, talk)
    val shown = talk.shown(started).within(allowed)
    val view = shown.view
    val can = shown.can
    var sends by remember(address) { androidx.compose.runtime.mutableIntStateOf(0) }
    val session = state.sessions[base]
    LaunchedEffect(talk, session?.agent, session?.status, session?.alive) { talk.moved(session) }
    var feedback by remember(address) { mutableStateOf<String?>(null) }
    // D233: files picked for the next message, kept like the draft across tabs and restarts.
    var pending by remember(address) { mutableStateOf(app.drafts.attachments(address)) }
    // Where each is on its way into the app, by its copy's path. From there on [message] knows.
    var stages by remember(address) { mutableStateOf(mapOf<String, Attachments.Stage>()) }
    LaunchedEffect(address, pending) { app.drafts.putAttachments(address, pending) }
    // Kept outside the screen: a tab not shown, the background or a restart drops the screen with all it remembers.
    var draft by remember(address) { mutableStateOf(app.drafts.get(address)) }
    LaunchedEffect(address, draft) { app.drafts.put(address, draft) }
    val report: (ActionResult) -> Unit = { r ->
        feedback = if (r.ok) null else actionMessage(context, r)
    }
    // Whose window for model and effort is open. It stays when another agent takes over the terminal.
    var picking by remember(address) { mutableStateOf<AgentKind?>(null) }
    // What keeps the session does not let it be done any more: each tap in there would only be refused.
    val modelGone = !allowed.containsAll(Ability.MODEL.needs)
    LaunchedEffect(modelGone) { if (modelGone) picking = null }
    // Read inside coroutines that outlive a recomposition: the session as it is when each read begins and ends.
    val current by rememberUpdatedState(session)
    val appPicking by rememberUpdatedState(picking != null)
    val inFront by rememberUpdatedState(started)
    suspend fun whenInFront() { snapshotFlow { inFront }.first { it } }
    // Another agent can take over the terminal here. A look under way as a phone goes on to another conversation is still for this one.
    val talkNow by key(base, talks) { rememberUpdatedState(talk) }
    // The terminal's, whichever of its conversations stands here: a look at a subagent leaves an open menu as it is.
    val menus = remember(base, talks) {
        MenuReads(scope, look = { talkNow.menu { current } }, picking = { appPicking || talkNow.picking }, inFront = ::whenInFront)
    }
    // A menu is only shown for its keys: where none can go to it nothing is looked for, and none that was open stays.
    val keys = Ability.KEYS in can
    val (menu, menuStale) = key(menus) { menus.state.collectAsState() }.value.takeIf { keys } ?: MenuReads.State()
    LaunchedEffect(address, started, talk.agent, keys) { if (started && keys) menus.begin() }
    // The turn too: hc's line is the same for every command too long for it. A request answered at the desk goes as well, or its
    // card comes back with the next one of the same turn.
    LaunchedEffect(session?.state, session?.status?.msg, session?.turn) { if (keys) menus.moved(session?.state) }
    // An agent can report a request before it draws it, and keep it back while someone types at the terminal: look until it is there.
    val undrawn = keys && talk.undrawn(session, menu)
    LaunchedEffect(base, undrawn, started) { if (undrawn && started) menus.untilDrawn() }
    val prompt = if (keys) talk.asks(session, menu) else null
    // D119: the names of the session's machine, for the / suggestions under the input box. They are for the agent they were asked for.
    var slashNames by remember(base) { mutableStateOf(emptyMap<AgentKind, List<String>>()) }
    val words = Ability.TALK in can
    LaunchedEffect(base, session?.cwd, started, talk.agent, words) { if (started && words) slashNames = slashNames + (talk.agent to talk.namesIn(session?.cwd)) }
    fun takeBack(file: Attachments.Pending) {
        pending = pending - file
        stages = stages - file.local
        app.outbox.forget(address, file)
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { java.io.File(file.local).delete() }
    }
    /** D233: the waiting files up to the machine, then pasted with [words]; nothing sent if one fails to go up. The app does it, not this screen. */
    fun sendWithFiles(words: String) {
        feedback = null
        val name = session?.name
        val deliver = control.prepareFiles(base, words, session)
        val taken = !busy && app.outbox.send(
            address, state.nameOf(base), pending, words, linked = { sup.holding(base.substringBefore('/'), it) },
            upload = { file -> java.io.File(file.local).inputStream().use { control.upload(base, name, file.name, it) } },
            // D233: pasted apart as a person does in the terminal — every agent then takes them as pictures.
            deliver = deliver,
        )
        if (!taken) draft = Outbox.back(words, draft) // the input box is empty by now
    }
    // How it ended, also when that was while another conversation stood here or the app was away.
    LaunchedEffect(address, message?.end) {
        val end = message?.end
        if (end == null || message.seen) return@LaunchedEffect
        when (end) {
            Outbox.End.Sent -> {
                sends++ // D149: the conversation goes to the newest
                feedback = null
                if (message.files.isEmpty()) menus.sent(message.words, ActionResult(true, null, null, emptyList()))
                else pending = pending - message.files.toSet()
            }
            is Outbox.End.Failed -> {
                val why = end.why
                if (why == null) feedback = resources.getString(if (message.files.isEmpty()) R.string.why_failed else R.string.upload_one_failed)
                else { report(why); if (message.files.isEmpty()) menus.sent(message.words, why) else menus.sentFiles(why) }
            }
        }
        app.outbox.seen(address, draft)?.let { draft = it }
    }
    val actions = object : ConversationActions {
        override fun send(text: String) {
            if (text.isBlank() && pending.isEmpty()) return // the only file was taken back in the same moment
            // D233: waiting files go up first, then the message with their paths — not with a / command.
            if (pending.isNotEmpty() && !text.trimStart().startsWith("/")) { sendWithFiles(text); return }
            sends++ // D149: the conversation goes to the newest
            when (val way = talk.send(text, session)) {
                Sending.ModelWindow -> picking = talk.agent
                is Sending.Refused -> { feedback = resources.getString(R.string.slash_blocked, way.name); if (draft.isBlank()) draft = text }
                is Sending.ToSession -> {
                    feedback = null
                    val taken = !busy && app.outbox.send(
                        address, state.nameOf(base), emptyList(), text,
                        linked = { sup.holding(base.substringBefore('/'), it) },
                        upload = { null },
                        deliver = { way.go() },
                    )
                    if (!taken) draft = Outbox.back(text, draft)
                }
            }
        }
        override fun permit(prompt: Prompt.Permission, allow: Boolean, unlike: (TerminalScreen) -> Unit) = act({ talk.decide(prompt, allow) }) { r ->
            report(r)
            if (!r.ok) r.screen?.let(unlike)
        }
        override fun decide(request: Prompt.Request, allow: Boolean) = answered { talk.decide(request, allow) }
        override fun decide(request: Prompt.Request, choice: String) = answered { talk.decide(request, choice) }
        private fun answered(answer: suspend () -> ActionResult) = act(answer) { r ->
            report(r)
            menus.pressed() // until the terminal has been read again the card is the one just answered
        }

        /** Once the machine has answered, yes or no, the dialog may read differently. */
        private fun then(r: ActionResult, after: () -> Unit) { report(r); if (r.why != "offline") after() }
        override fun choose(prompt: Prompt, view: DialogView, key: String, after: () -> Unit) =
            act({ talk.choose(prompt, view, key) }) { r -> then(r, after) }
        override fun answer(prompt: Prompt, view: DialogView, key: String, after: () -> Unit) =
            act({ talk.keys(listOf(key), view.dialog, prompt) }) { r -> then(r, after) }
        override fun answerText(prompt: Prompt, view: DialogView, text: String, after: () -> Unit) =
            act({ talk.answerText(prompt, view, text) }) { r ->
                if (!r.ok && draft.isBlank()) draft = text // not answered: keep the words
                then(r, after)
            }
        // A card with nothing to show yet reads on until it has: only while someone looks at it.
        override suspend fun screen(): TerminalScreen? {
            whenInFront()
            return talk.screen()
        }
        override fun keys(keys: List<String>) = act({ talk.keys(keys, menu.dialog, prompt) }) { r ->
            report(r)
            menus.pressed()
        }
        override fun stop() = act(talk::stop, report)
    }
    // D103: what the transcript says the session runs, or what was just set here (shows in the transcript from the next reply).
    var setModel by remember(address) { mutableStateOf<String?>(null) }
    var setEffort by remember(address) { mutableStateOf<String?>(null) }
    LaunchedEffect(view.model, view.effort) { setModel = null; setEffort = null }
    val shownModel = setModel ?: view.model?.let(talk::modelName)
    val shownEffort = setEffort ?: view.effort
    ModelWindow(
        picking, control, base, shownModel, shownEffort, busy || sending, ::act, t,
        onModel = { setModel = it }, onEffort = { setEffort = it }, onTerminal = { terminalView = true }, onClose = { picking = null },
    )
    val list = talk.list(menu)
    if (list != null) ListWindow(
        list, busy || sending, menuStale, feedback, t,
        onPick = { option -> act({ talk.pick(list, option) }) { r -> report(r); menus.pressed(MenuReads.SOON_MS) } }, onKeys = actions::keys,
    )
    val idle = session?.state == DisplayState.DONE || session?.state == DisplayState.IDLE
    // D14·D24: files. Attach = Android's own picker (no storage permission). D233: a pick waits on the phone, as a
    // card over the input box with its ×, and goes up to ~/yorahm-files/<session>/ on that machine only when the message
    // is sent — a file taken back never reaches it. D150: in the order picked, which is how the agent numbers them ([Image #n]).
    fun attach(picked: List<android.net.Uri>) {
        if (picked.isEmpty() || busy || app.outbox.isGoing(address)) return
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
    var listingOdd by remember(address) { mutableStateOf<AgentConversation?>(null) } // the one it was opened for: another agent can take over the terminal
    listingOdd?.let { OddLinesDialog(view.unreadable, it::oddLines, t, onDismiss = { listingOdd = null }) }
    if (listingSubagents) SubagentsDialog(view.subagents, t, onOpen = { a -> listingSubagents = false; onOpen("$base#$a") }, onDismiss = { listingSubagents = false })
    // From a subagent, back is its conversation; otherwise the phone's back (a wide screen has none).
    val back: (() -> Unit)? = if (agentId != null) ({ onOpen(base) }) else onBack
    fun linkConversation() {
        if (!idle) {
            feedback = resources.getString(R.string.link_busy, agentName)
            return
        }
        act({ talk.link() }) { result ->
            report(result)
            if (result.ok) scope.launch { talk.refresh() }
        }
    }
    val own = listOfNotNull(
        when (Ability.TERMINAL) {
            in can -> com.yorahm.ui.MenuEntry(stringResource(R.string.terminal_view), onClick = { terminalView = true })
            in shown.lacks -> com.yorahm.ui.MenuEntry(stringResource(R.string.terminal_view_missing), enabled = false) {}
            else -> null
        },
        quotas.refreshEntry(talk.agent),
        if (Ability.LINK in can) com.yorahm.ui.MenuEntry(stringResource(R.string.link_conversation, agentName), onClick = ::linkConversation) else null,
    )
    val menuItems = if (own.isEmpty()) paneItems else paneItems.orEmpty() + own
    val usage = talk.usage(quotas.accounts, now) ?: shown.limits
    back?.let { BackHandler(onBack = it) }
    ConversationScreen(
        base, session, state.workTimes[base], view, now,
        prompt = prompt, busy = busy || sending, feedback = feedback, attachments = pending, attachmentStages = message?.stages.orEmpty() + stages, onTakeBack = ::takeBack, menuOpen = menu.open && list == null, sideways = menu.sideways, menuText = menu.text, menuStale = menuStale || undrawn, menuHidden = menu.hidden,
        onTerminal = { terminalView = true },
        slashNames = talk.names + slashNames[talk.agent].orEmpty(),
        t = t, actions = actions,
        onBack = back ?: {}, showBack = back != null,
        onOlder = { scope.launch { talk.older() } },
        end = if (shown.ends) endEntry(state.end(base)) { onEnd(base) } else null,
        paneItems = if (paneItems == null) null else menuItems, extraMenu = if (paneItems == null) menuItems.orEmpty() else emptyList(),
        sent = sends, place = place,
        onModelEffort = if (idle && !menu.open && Ability.MODEL in can) ({
            when (val way = talk.send("/model")) {
                Sending.ModelWindow -> picking = talk.agent
                is Sending.Refused -> Unit
                // It is only tapped while no menu is open: a refusal that brings none along leaves nothing to look at.
                is Sending.ToSession -> act(way.go) { r -> report(r); if (r.ok || r.agent != null) menus.sent("/model", r) }
            }
        }) else null,
        modelEffort = listOfNotNull(shownModel, shownEffort).joinToString(" · ").ifEmpty { talk.name },
        contextLeft = shown.contextLeft,
        limits = usage?.let { chatUsage(it, state, now, app.store.usageDisplay, view.model) },
        can = can,
        readOnly = shown.readOnly,
        emptyContent = if (shown.link == AgentConversation.Link.NOT_HERE) {
            { androidx.compose.material3.Text(stringResource(R.string.link_not_here, agentName), color = t.muted) }
        } else if (shown.link == AgentConversation.Link.NEEDED) {
            {
                androidx.compose.foundation.layout.Column(
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                ) {
                    androidx.compose.material3.Text(stringResource(R.string.link_conversation_why, agentName), color = t.muted)
                    androidx.compose.material3.TextButton(onClick = ::linkConversation, enabled = !busy && !sending) {
                        androidx.compose.material3.Text(stringResource(R.string.link_conversation, agentName))
                    }
                }
            }
        } else null,
        readOnlyNote = if (shown.link == AgentConversation.Link.DONE) stringResource(R.string.linked_read_only) else null,
        title = agentId?.let { a -> stringResource(R.string.subagent_title, view.subagents.firstOrNull { it.agentId == a }?.description ?: a) },
        onSubagents = { talk.refreshSubagents(); listingSubagents = true },
        onUnreadable = { listingOdd = talk },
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

/** D99: as long as it stands on the screen and the app is in front its alerts do not ring. */
@Composable
private fun Quiet(app: SctApp, base: String, started: Boolean, talk: AgentConversation) = DisposableEffect(talk, started) {
    if (started) app.viewing = app.viewing + base
    onDispose { if (started) app.viewing = app.viewing - base }
}

/** What the conversation shows now. It is read while it stands on the screen and the app is in front. */
@Composable
private fun AgentConversation.shown(started: Boolean): AgentConversation.State {
    LaunchedEffect(this, started) { if (started) follow() }
    // A phone goes straight from one conversation to another when an alert is tapped. What collectAsState remembers does not go by the
    // flow: for one frame the words of the first would stand under the name of the second.
    return key(this) { states.collectAsState(state) }.value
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
