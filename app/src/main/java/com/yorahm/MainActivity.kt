package com.yorahm

import android.Manifest
import android.content.Intent
import android.os.Bundle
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.SlashCommands
import com.yorahm.core.hc.Pickers
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.state.ownerOf
import com.yorahm.watch.Link
import com.yorahm.core.transcript.modelName
import com.yorahm.ui.ModelEffortDialog
import com.yorahm.ui.shownAs
import com.yorahm.core.state.DisplayState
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
import com.yorahm.watch.Mode
import com.yorahm.watch.SessionControl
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
        if (savedInstanceState == null) requested.value = intent.getStringExtra(EXTRA_OPEN)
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
        intent.getStringExtra(EXTRA_OPEN)?.let { requested.value = it }
        setIntent(intent.apply { removeExtra(EXTRA_OPEN) })
    }

    override fun onStart() {
        super.onStart()
        started.value = true
        if (app.store.setup() != null) WatchService.run(this, Mode.FOREGROUND)
    }

    override fun onStop() {
        super.onStop()
        started.value = false
        app.viewing = emptySet()
        if (app.store.setup() == null || isChangingConfigurations) return
        if (app.store.toggles().backgroundWatch) WatchService.run(this, Mode.BACKGROUND) else WatchService.stop(this)
    }

    companion object {
        const val EXTRA_OPEN = "open"
    }
}

@androidx.compose.runtime.Composable
private fun Screen(app: SctApp, started: Boolean, requested: String?, t: Tokens, onTheme: (ThemeChoice) -> Unit, onRequestTaken: () -> Unit) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(app.store.setup() != null) }
    if (!ready) {
        SetupScreen(app.store, t, onDone = {
            ready = app.store.setup() != null
            if (ready) WatchService.run(app, Mode.FOREGROUND)
        }, Modifier.fillMaxSize().safeDrawingPadding())
        return
    }
    // Settings applied (G) = a new supervisor from the new settings; everything keyed on it follows.
    var generation by remember { mutableIntStateOf(0) }
    var settings by rememberSaveable { mutableStateOf(false) }
    if (settings) {
        BackHandler { settings = false }
        SetupScreen(app.store, t, onDone = {
            settings = false
            app.releaseSupervisor()
            generation++
            WatchService.renew(app)
        }, Modifier.fillMaxSize().safeDrawingPadding(), doneLabel = stringResource(R.string.apply), onTheme = onTheme,
            skill = app.supervisorOrNull()?.let { s -> SessionControl(s::connection) }?.let { c -> c::skill })
        return
    }
    val sup = remember(generation) { app.supervisorOrNull() } ?: return
    val state by sup.state.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1_000) } // working timers count up (D21)
    }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(requested) {
        requested?.let { open = it; onRequestTaken() }
    }
    val control = remember(sup) { SessionControl(sup::connection) }
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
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
        hosts = app.store.hosts().list.map { it.name }, commandNames = app.store.commandNames(), presets = app.store.presets(),
        initial = app.store.lastLaunch(), busy = busy, error = dialogError, folders = dialogFolders, t = t,
        loadCodexModels = control::codexModels, loadMcps = control::mcps, loadAgents = control::agents, onSavePreset = app.store::savePreset,
        loadFolders = { h -> control.folders(h, app.store.baseFolders(h)) },
        onDismiss = { creating = false; dialogError = null; dialogFolders = emptyList() },
        onCreate = { a ->
            val launch = CodexLaunch.from(a.command)
            act({ control.create(a.host, a.project, a.folder, a.command, a.bases, launch?.ticket) }) { r ->
                if (r.ok) {
                    app.store.rememberLaunch(a.spec)
                    if (r.why != "exists") r.address?.let { app.store.saveCodexLaunch(it, launch) }
                    creating = false; dialogError = null; dialogFolders = emptyList()
                    open = r.address
                } else {
                    dialogError = actionMessage(context, r.why); dialogFolders = r.folders
                }
            }
        },
    )
    ending?.let { target ->
        val s = state.sessions[target]
        EndSessionDialog(
            address = target, alive = s?.alive != false, working = s?.state == DisplayState.WORKING,
            background = s?.takeIf { it.state == DisplayState.BACKGROUND }?.let { it.status?.msg.orEmpty() },
            children = state.sessions.values.filter { it.parent == target && it.alive }.map { it.address },
            busy = busy, error = dialogError, t = t,
            onDismiss = { ending = null; dialogError = null },
            onConfirm = { alsoRemove ->
                val alive = s?.alive != false
                act({ if (alive) control.kill(target, alsoRemove) else control.rm(target) }) { r ->
                    if (r.ok) { ending = null; dialogError = null; if (open == target) open = null } else dialogError = actionMessage(context, r.why)
                }
            },
        )
    }

    // D29: the weekly usage, freshest machine wins (hcl's rule); refreshed every few minutes.
    var usage by remember { mutableStateOf<WeekUsage?>(null) }
    val upHosts = state.links.filterValues { it == Link.UP }.keys.sorted()
    LaunchedEffect(started, upHosts) { // again when a machine comes up — right after start none is
        while (started && upHosts.isNotEmpty()) {
            usage = control.weekUsage(upHosts) ?: usage
            delay(300_000)
        }
    }
    val codexSessions = state.sessions.values.filter {
        it.alive && ownerOf(it.address) in upHosts && (it.foreground == "codex" || it.status?.app == "codex")
    }.map { it.address }.sorted()
    val quotaFeed = rememberCodexQuota(control, started, upHosts, codexSessions.groupBy(::ownerOf) { it.substringAfter('/') })
    val quota = quotaFeed.view(upHosts)
    val showQuota = quota.hasData() || codexSessions.isNotEmpty()
    val fill = Modifier.fillMaxSize().safeDrawingPadding()
    BoxWithConstraints(fill) {
        // D36·D131: a wide screen (DeX, tablet) gets the sidebar and panes; a phone one screen at a time.
        if (maxWidth >= DESK_MIN_WIDTH) {
            Desk(
                app, sup, control, state, now, started, usage, quota, showQuota, quotaFeed.refreshing, quotaFeed::refresh, t, requested = open, onRequestTaken = { open = null },
                onNew = { creating = true }, onEnd = { ending = it }, onSettings = { settings = true }, modifier = Modifier.fillMaxSize(),
            )
            return@BoxWithConstraints
        }
        val address = open
        if (address == null) {
            SessionList(
                state, now, t, usage, app.store.usageDisplay, quota, showQuota, quotaFeed.refreshing, quotaFeed::refresh,
                onOpen = { open = it }, onNew = { creating = true }, onEnd = { ending = it },
                onSettings = { settings = true }, modifier = Modifier.fillMaxSize(),
            )
        } else {
            ConversationPane(
                app, sup, control, state, now, started, address, t, quota, quotaFeed::refresh,
                onOpen = { open = it }, onBack = { open = null }, onEnd = { ending = it }, modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
