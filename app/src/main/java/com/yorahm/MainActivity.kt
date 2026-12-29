package com.yorahm

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.LaunchTicket
import com.yorahm.core.hc.SlashCommands
import com.yorahm.core.hc.Pickers
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.layout.Opening
import com.yorahm.watch.Link
import com.yorahm.core.transcript.modelName
import com.yorahm.ui.ModelEffortDialog
import com.yorahm.core.transcript.ChatItem
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.promptOf
import com.yorahm.ui.AttachFrom
import com.yorahm.ui.ConversationActions
import com.yorahm.ui.ConversationScreen
import com.yorahm.ui.EndSessionDialog
import com.yorahm.ui.NewAgentDialog
import com.yorahm.ui.SubagentsDialog
import com.yorahm.ui.actionMessage
import com.yorahm.ui.ThemeChoice
import com.yorahm.ui.Tokens
import com.yorahm.ui.schemeFor
import com.yorahm.ui.tokensFor
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import com.yorahm.ui.SessionList
import com.yorahm.ui.SetupScreen
import com.yorahm.watch.ConversationFeed
import com.yorahm.watch.EndRule
import com.yorahm.watch.ListRule
import com.yorahm.watch.Mode
import com.yorahm.watch.WatchInputs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource

/**
 * The session list (first test build, D81·D88 E). In front: every machine, full stream. Leaving: the service switches to
 * the background connection, or stops when background watching is off (D55).
 */
class MainActivity : ComponentActivity() {
    private val app get() = application as SctApp

    /** In front: the conversation reads its transcript and quiets its own alerts (D97·D99) only while this is true. */
    private val started = mutableStateOf(false)

    /** A session an alert's tap asked for; the screen opens it once and clears this. */
    private val requested = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        // Recreated (rotation, process restore): the screen kept its own place — the old intent is not asked again.
        if (savedInstanceState == null) requested.value = asked(intent)
        intent.removeExtra(EXTRA_OPEN) // taken once: a relaunch from recents must not open that session again
        if (intent.hasExtra("d86trial")) NightMeasure.trial(app) // debug builds only — checked inside
        setContent {
            // D12: the picked theme, or the phone's dark mode when it is left to the system.
            var choice by remember { mutableStateOf(app.store.theme()) }
            val t = tokensFor(choice, isSystemInDarkTheme())
            // Dark icons on a light or cream bar, light ones on dark.
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).let {
                    it.isAppearanceLightStatusBars = t != com.yorahm.ui.Dark
                    it.isAppearanceLightNavigationBars = t != com.yorahm.ui.Dark
                }
            }
            MaterialTheme(colorScheme = schemeFor(t)) {
                // The bars' strip around the safe area takes the theme too, not the window's white.
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(t.background)) {
                    Screen(app, started.value, requested.value, t, onTheme = { choice = it }) { requested.value = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        asked(intent)?.let { requested.value = it }
        setIntent(intent.apply { removeExtra(EXTRA_OPEN) })
    }

    /** The session that an alert's tap asks for. Every app on the phone can start this screen; only our own alerts have the token (D187). */
    private fun asked(intent: Intent): String? = intent.getStringExtra(EXTRA_OPEN)?.takeIf { intent.getStringExtra(EXTRA_TOKEN) == app.store.openToken }

    override fun onStart() {
        super.onStart()
        started.value = true
        if (app.store.setup() == null) return
        app.follow()
        WatchService.run(this, Mode.FOREGROUND)
    }

    override fun onStop() {
        super.onStop()
        started.value = false
        app.viewing = emptySet()
        if (isChangingConfigurations) return
        val now = app.store.watchInputs()
        // D268: what is on its way to a machine arrives first, also where nothing is watched in the background.
        if (now == null || !now.toggles.backgroundWatch && !app.isGoing) { WatchService.stop(this); return }
        // Straight from the settings, after pairing for instance: at the old addresses there might be nobody to send an alert.
        app.follow()
        WatchService.run(this, Mode.BACKGROUND)
    }

    companion object {
        const val EXTRA_OPEN = "open"
        const val EXTRA_TOKEN = "token"
    }
}

@androidx.compose.runtime.Composable
private fun Screen(app: SctApp, started: Boolean, requested: String?, t: Tokens, onTheme: (ThemeChoice) -> Unit, onRequestTaken: () -> Unit) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(app.store.setup() != null) }
    if (!ready) {
        SetupScreen(app.store, t, onDone = {
            ready = app.store.setup() != null
            if (ready) { app.follow(); WatchService.run(app, Mode.FOREGROUND) } // the service may run already, from before something was changed here
        }, Modifier.fillMaxSize().safeDrawingPadding(), onPaired = app::paired)
        return
    }
    var settings by rememberSaveable { mutableStateOf(false) }
    var atRunner by rememberSaveable { mutableStateOf(false) } // the settings, where a machine without a session program gets one
    if (settings) {
        var paired by rememberSaveable { mutableStateOf(false) }

        /** By Back as well as by Apply: what was paired or saved is kept already, and the connections that are there have to follow it. */
        fun leave() {
            settings = false
            atRunner = false
            when (app.follow()) {
                // The connections can be of what was paired here already, and one that was refused before its key was there waits for minutes.
                // Only behind a pairing: one that is just being dialled would begin anew each time.
                WatchInputs.Next.STAY -> if (paired) app.supervisorOrNull()?.let { s -> s.retry(s.state.value.links.filterValues { it != Link.UP && it != Link.CONNECTING }.keys) }
                WatchInputs.Next.LATER -> {}
                WatchInputs.Next.RECONNECT -> WatchService.run(app, Mode.FOREGROUND)
                WatchInputs.Next.SET_UP -> { WatchService.stop(app); ready = false }
            }
        }
        BackHandler { leave() }
        SetupScreen(app.store, t, onDone = ::leave, Modifier.fillMaxSize().safeDrawingPadding(), doneLabel = stringResource(R.string.apply), onTheme = onTheme, onPaired = { paired = true; app.paired() },
            ownSetup = app.ownSetup, atRunner = atRunner, skill = app.supervisorOrNull()?.let { s -> s.control()::skill }, known = { app.supervisor?.state?.value })
        return
    }
    // Settings applied (G) = a new supervisor from the new settings; everything keyed on it follows.
    val sup = remember(app.supervisor) { app.supervisorOrNull() } ?: return
    val state by sup.state.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1_000) } // working timers count up (D21)
    }
    // D238: the phone's conversation and a session asked to open, apart — the desk takes only what was asked.
    var opening by rememberSaveable(stateSaver = OpeningSaver) { mutableStateOf(Opening()) }
    LaunchedEffect(requested) {
        requested?.let { opening = opening.ask(it); onRequestTaken() }
    }
    val control = remember(sup) { sup.control() }
    val scope = rememberCoroutineScope()
    var creating by rememberSaveable { mutableStateOf(false) } // a phone turned, or connected to a desk, makes this screen anew
    var ending by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }
    var dialogFolders by remember { mutableStateOf(emptyList<String>()) }

    /** Runs one action at a time; returns its result to [then] on the main thread. */
    fun act(action: suspend () -> ActionResult, then: (ActionResult) -> Unit) {
        if (busy) return
        busy = true
        scope.launch { val r = action(); busy = false; then(r) }
    }

    if (creating) NewAgentDialog(
        hosts = app.store.hosts().list.map { it.name }, noStart = state::noStart, commandNames = app.store.commandNames(), presets = app.store.presets(),
        initial = app.store.lastLaunch(), linked = { state.links[it] == Link.UP }, busy = busy, error = dialogError, folders = dialogFolders, t = t,
        loadCodexModels = control::codexModels, loadAgyModels = control::agyModels, loadMcps = control::mcps, loadAgents = control::agents, onSavePreset = app.store::savePreset,
        loadFolders = { h -> control.folders(h, app.store.baseFolders(h)) },
        onDismiss = { creating = false; dialogError = null; dialogFolders = emptyList() },
        onCreate = { a ->
            val launch = LaunchTicket.of(a.command, System.currentTimeMillis())
            act({ control.create(a.host, a.project, a.folder, a.command, a.bases, launch?.ticket) }) { r ->
                val created = r.address
                if (r.ok) {
                    app.store.rememberLaunch(a.spec)
                    if (r.why != "exists") r.address?.let { app.store.saveLaunch(it, launch) }
                    creating = false; dialogError = null; dialogFolders = emptyList()
                    r.address?.let { opening = opening.ask(it) }
                } else if (created != null && r.why?.startsWith("command-") == true && r.why != "command-gone") {
                    Toast.makeText(context, actionMessage(context, r), Toast.LENGTH_LONG).show()
                    creating = false; dialogError = null; dialogFolders = emptyList()
                    opening = opening.ask(created)
                } else {
                    dialogError = actionMessage(context, r); dialogFolders = r.folders
                }
            }
        },
    )
    ending?.let { target ->
        EndSessionDialog(
            EndRule.window(state, target), busy = busy, error = dialogError, t = t,
            onDismiss = { ending = null; dialogError = null },
            onConfirm = { entry, alsoRemove ->
                act({ control.end(target, entry, alsoRemove) }) { r ->
                    if (r.ok) { ending = null; dialogError = null; opening = opening.closed(target) } else dialogError = actionMessage(context, r)
                }
            },
        )
    }

    // D29: the weekly usage, freshest machine wins (hcl's rule); refreshed every few minutes.
    val usage = app.weekUsage // D242: kept by the app, so it shows at once when the screen is built again
    val upHosts = state.links.filterValues { it == Link.UP }.keys.sorted()
    LaunchedEffect(started, upHosts) { // again when a machine comes up — right after start none is
        val (readAt, readFrom) = app.weekUsageRead
        val left = USAGE_EVERY_MS - (System.currentTimeMillis() - readAt)
        if (readFrom == upHosts && left > 0) delay(left) // read from these same machines a moment ago
        while (started && upHosts.isNotEmpty()) {
            control.weekUsage(upHosts)?.let { app.weekUsage = it }
            app.weekUsageRead = System.currentTimeMillis() to upHosts
            delay(USAGE_EVERY_MS)
        }
    }
    /** D254: open a cut-off session again and jump to its new address when it succeeds. */
    suspend fun reopenCutOff(address: String): ActionResult {
        val r = control.reopen(address)
        val opened = r.address
        if (r.ok && opened != null) {
            if (r.why == "not_typed") Toast.makeText(context, actionMessage(context, r), Toast.LENGTH_LONG).show()
            opening = opening.ask(opened)
        }
        return r
    }

    suspend fun removeAllCutOff(all: List<ListRule.CutOff>): ActionResult {
        var failed: ActionResult? = null
        for (item in all) {
            val r = control.end(item.session.address, item.entry, alsoRemove = true)
            if (!r.ok && failed == null) failed = r
        }
        return failed ?: ActionResult(true, null, null, emptyList())
    }

    val quotas = app.quotas(control, state, started, upHosts)
    val fill = Modifier.fillMaxSize().safeDrawingPadding()
    BoxWithConstraints(fill) {
        // D36·D131: a wide screen (DeX, tablet) gets the sidebar and panes; a phone one screen at a time.
        if (maxWidth >= DESK_MIN_WIDTH) {
            LaunchedEffect(Unit) { opening = opening.onDesk() }
            Desk(
                app, sup, control, state, now, started, usage, quotas,
                t, requested = opening.asked, onRequestTaken = { opening = opening.taken() },
                onNew = { creating = true }, onEnd = { ending = it }, onSettings = { settings = true }, onRunner = { atRunner = true; settings = true },
                onReopen = ::reopenCutOff, onRemoveAllCutOff = ::removeAllCutOff, modifier = Modifier.fillMaxSize(),
            )
            return@BoxWithConstraints
        }
        LaunchedEffect(opening.asked) { opening = opening.onPhone() }
        val address = opening.phone
        if (address == null) {
            SessionList(
                state, now, t, usage, app.store.usageDisplay, quotas,
                onOpen = { opening = opening.show(it) }, onNew = { creating = true }, onEnd = { ending = it },
                onSettings = { settings = true }, onRunner = { atRunner = true; settings = true }, modifier = Modifier.fillMaxSize(),
                donePreview = app.store.donePreview,
                onRetry = sup::retry,
                onReopen = ::reopenCutOff,
                onRemoveAllCutOff = ::removeAllCutOff,
            )
        } else {
            ConversationPane(
                app, sup, control, state, now, started, address, t, quotas,
                onOpen = { opening = opening.show(it) }, onBack = { opening = opening.show(null) }, onEnd = { ending = it }, modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Kept across the screen being made again — the phone's conversation (rotation, DeX) and an ask not yet taken. */
private val OpeningSaver = listSaver<Opening, String?>({ listOf(it.phone, it.asked) }, { Opening(it[0], it[1]) })

private const val USAGE_EVERY_MS = 300_000L
