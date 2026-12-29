package com.yorahm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.AgyPickers
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.hc.Pickers
import com.yorahm.core.state.Session
import com.yorahm.core.state.AgentKind
import com.yorahm.ui.AgyModelDialog
import com.yorahm.ui.CodexPickerDialog
import com.yorahm.ui.ModelEffortDialog
import com.yorahm.ui.Tokens
import com.yorahm.ui.actionMessage
import com.yorahm.watch.SessionControl
import kotlinx.coroutines.launch

/** One thing at a time in a whole pane: the second function gets what came of the first. */
internal typealias Act = (action: suspend () -> ActionResult, then: (ActionResult) -> Unit) -> Unit

/** The window for model and effort that is open for the agent [of], null: none is. One that is closed stays composed ([ClaudeModels] says why). */
@Composable
internal fun ModelWindow(
    of: AgentKind?, control: SessionControl, address: String, model: String?, effort: String?, busy: Boolean, act: Act, t: Tokens,
    onModel: (String) -> Unit, onEffort: (String) -> Unit, onTerminal: () -> Unit, onClose: () -> Unit,
) {
    ClaudeModels(of == AgentKind.CLAUDE, control, address, model, effort, busy, act, t, onModel, onEffort, onClose)
    AgyModels(of == AgentKind.ANTIGRAVITY, control, address, model, effort, busy, act, t, onModel, onEffort, onTerminal, onClose)
}

/**
 * Model and effort of a Claude Code session, for that session alone (D103). A pane keeps it while it is not [open] too: closed over a
 * change that is under way, it hears only then that Claude Code asks once more, and that is what it shows when it is opened again.
 *
 * [address] is the session's: a subagent has no such window. [onModel] and [onEffort] get what the session runs from now on.
 */
@Composable
private fun ClaudeModels(
    open: Boolean, control: SessionControl, address: String, model: String?, effort: String?, busy: Boolean, act: Act, t: Tokens,
    onModel: (String) -> Unit, onEffort: (String) -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    // The answer that it gives as it closes goes out once it is closed.
    val scope = rememberCoroutineScope()
    var models by remember(address) { mutableStateOf<List<Pickers.ModelOption>?>(null) }
    var error by remember(address) { mutableStateOf<String?>(null) }
    var switching by remember(address) { mutableStateOf<Pair<Pickers.ModelOption, String>?>(null) }
    // Together with the session that it was read from: another conversation can have come in its place since.
    var ultracode by remember(address) { mutableStateOf<Pair<Boolean, Session?>?>(null) }
    if (!open) return
    LaunchedEffect(Unit) {
        // The picker knows the session's current model (✔) and effort — fresher than the last reply in the transcript.
        ultracode = null
        val read = control.reading(address)
        val m = control.models(address)
        m?.running?.let(onModel)
        m?.effort?.let(onEffort)
        // Looking opens a menu, and that can be what the conversation begins with. Any other change, and it is not known whose this is.
        val now = control.reading(address)
        val same = now?.foregroundPid == read?.foregroundPid && (read?.conversation == null || now?.conversation?.id == read.conversation?.id)
        ultracode = m?.ultracode?.takeIf { same }?.let { it to now }
        models = m?.offered.orEmpty()
    }
    ModelEffortDialog(
        model, effort, models, busy, error, t,
        onModel = { m ->
            act({ control.setModel(address, m.label, m.shownAs) }) { r ->
                when {
                    r.ok -> { onModel(m.shownAs); error = null }
                    // Claude Code asks once more (the history is read again): the person answers it here.
                    r.why == "confirm" -> { switching = m to (r.text ?: ""); error = null }
                    else -> error = actionMessage(context, r)
                }
            }
        },
        onEffort = { e -> act({ control.setEffort(address, e) }) { r -> if (r.ok) onEffort(e); error = if (r.ok) null else actionMessage(context, r) } },
        ultracode = ultracode?.first,
        onUltracode = { on -> val of = ultracode?.second; act({ control.setUltracode(address, on, of) }) { r ->
            // Where it is not known whether it went in, or another conversation stands there, nor is it known which it is.
            if (r.ok) ultracode = on to control.reading(address) else if (r.why == "unconfirmed" || r.why == "changed") ultracode = null
            error = if (r.ok) null else actionMessage(context, r)
        } },
        onDismiss = {
            // Leaving with the warning still up would leave it open on the terminal: answer no first.
            switching?.let { (m, _) -> scope.launch { control.confirmSwitch(address, m.shownAs, yes = false) } }
            switching = null; error = null; models = null
            onClose()
        },
        confirm = switching?.second,
        onConfirm = { yes ->
            switching?.let { (m, _) ->
                act({ control.confirmSwitch(address, m.shownAs, yes) }) { r ->
                    switching = null
                    if (yes && r.ok) onModel(m.shownAs)
                    error = if (r.ok) null else actionMessage(context, r)
                }
            }
        },
    )
}

/** Model and effort of an Antigravity session, which changes them for every new one too, and says so (D240). */
@Composable
private fun AgyModels(
    open: Boolean, control: SessionControl, address: String, model: String?, effort: String?, busy: Boolean, act: Act, t: Tokens,
    onModel: (String) -> Unit, onEffort: (String) -> Unit, onTerminal: () -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // A look at the picker after a switch goes on when this is closed over it: the efforts it brings are for the pane too.
    val scope = rememberCoroutineScope()
    if (!open) return
    var menu by remember(address) { mutableStateOf<AgyPickers.ModelMenu?>(null) }
    var error by remember(address) { mutableStateOf<String?>(null) }
    fun effortIn(m: AgyPickers.ModelMenu) = m.effortCursor?.let { m.efforts.getOrNull(it) }?.let(onEffort)
    LaunchedEffect(Unit) {
        val loaded = control.agyModelMenu(address)
        if (loaded != null) {
            loaded.options.firstOrNull { it.current }?.let { onModel(it.label) }
            effortIn(loaded)
            menu = loaded
        } else {
            menu = AgyPickers.ModelMenu(emptyList(), 0, emptyList(), null)
            error = resources.getString(R.string.why_picker)
        }
    }
    AgyModelDialog(
        currentModel = model, currentEffort = effort, menu = menu, busy = busy, error = error, t = t,
        onModel = { label ->
            act({ control.setAgyModel(address, label) }) { r ->
                if (r.ok) onModel(label)
                error = if (r.ok) null else actionMessage(context, r)
                // The menu after the switch: its efforts can differ by model (D240). Waits its turn behind any other picker.
                if (r.ok) scope.launch { control.agyModelMenu(address)?.let { menu = it; effortIn(it) } }
            }
        },
        onEffort = { level ->
            act({ control.setAgyEffort(address, level) }) { r ->
                if (r.ok) onEffort(level)
                error = if (r.ok) null else actionMessage(context, r)
            }
        },
        onTerminal = { onClose(); onTerminal() },
        onDismiss = onClose,
    )
}

/**
 * The list that an agent offers its models in at its terminal, or the efforts of one, for as long as it is up there. [stale] = from before the
 * last key. [onKeys] gets the keys for more of the list or none of it.
 */
@Composable
internal fun ListWindow(
    list: CodexPicker, busy: Boolean, stale: Boolean, feedback: String?, t: Tokens,
    onPick: (CodexPicker.Option) -> Unit, onKeys: (List<String>) -> Unit,
) = CodexPickerDialog(
    list, busy, stale, feedback, t,
    onPick = onPick,
    onMore = { down -> onKeys(list.further(down)) },
    onClose = { onKeys(listOf("esc")) },
)
