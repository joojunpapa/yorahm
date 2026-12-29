package com.yorahm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.yorahm.core.input.Attachments
import com.yorahm.core.transcript.FileKind
import com.yorahm.core.transcript.Previews
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import com.yorahm.core.hc.ActionCommands
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.input.SendKey
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.Ability
import com.yorahm.watch.DialogReads
import com.yorahm.watch.DialogView
import com.yorahm.watch.KeyPadRule
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** Where an attachment is picked from: the photo picker, or Android's file picker. */
enum class AttachFrom { MEDIA, FILES }

/** What the person can do from the conversation (D17·D18·D23·D25). */
interface ConversationActions {
    fun send(text: String)

    /**
     * Allow or deny a tool. [unlike] gets the terminal's screen when that is not what stands there — its first choice is no
     * plain 「Yes」, or a menu is open over it (D253): nothing was pressed, and what the terminal shows takes the place of
     * the two buttons.
     */
    fun permit(prompt: Prompt.Permission, allow: Boolean, unlike: (TerminalScreen) -> Unit)

    /** Allow or deny what Codex or Antigravity asks to do. */
    fun decide(request: Prompt.Request, allow: Boolean)

    /** One of the terminal's own choices for it ([Prompt.Request.choices]). */
    fun decide(request: Prompt.Request, choice: String)

    /**
     * A choice by its number, for the dialog [view] shows. [after] runs once the machine has answered: what the card shows is
     * then the step before.
     */
    fun choose(prompt: Prompt, view: DialogView, key: String, after: () -> Unit)

    /** A key that names no choice: cancel, and the pad over a dialog without buttons. */
    fun answer(prompt: Prompt, view: DialogView, key: String, after: () -> Unit)

    /** D173: a dialog answered in the person's words, through its row for them. */
    fun answerText(prompt: Prompt, view: DialogView, text: String, after: () -> Unit)

    /** The general pad: a menu, or a dialog that has no card of its own. */
    fun keys(keys: List<String>)
    fun stop()

    /** The terminal's screen, null when it cannot be read: a dialog is only there. Waits while the app is not in front. */
    suspend fun screen(): TerminalScreen?
}

/**
 * The bottom of the conversation: what the session is doing, answer buttons while it waits, the stop button while it
 * works, the key pad, and the input box. [feedback] = the last action's failure, in words. [can] = what of all this
 * there is here; where words cannot be sent that stands in place of the box ([NoWords]).
 */
@Composable
fun ConversationInput(
    session: Session?,
    work: WorkTime?,
    prompt: Prompt?,
    nowMs: Long,
    busy: Boolean,
    feedback: String?,
    menuOpen: Boolean,
    t: Tokens,
    actions: ConversationActions,
    /** The input box, held by the caller so an attached file's path can be added to it (D14). */
    text: String,
    onText: (String) -> Unit,
    onAttach: (AttachFrom) -> Unit,
    sideways: Boolean = false,
    slashNames: List<String> = emptyList(),
    menuText: String? = null,
    /** D24: files in the session's folder holding the words after @. */
    onMention: suspend (String) -> List<String> = { emptyList() },
    can: Set<Ability>,
    /** D233: files picked for this message, shown in the box with an × each; they go up when it is sent. */
    attachments: List<Attachments.Pending> = emptyList(),
    /** By a card's copy: copying or going up (a turning circle), up (a tick), or failed (a red edge). */
    attachmentStages: Map<String, Attachments.Stage> = emptyMap(),
    onTakeBack: (Attachments.Pending) -> Unit = {},
    menuStale: Boolean = false,
    menuHidden: Boolean = false,
    onTerminal: () -> Unit = {},
) {
    val state = session?.state
    val dialog = rememberDialog(prompt, actions)
    val view = dialog.view
    // D173: a question or a plan that takes words of one's own makes the input box its answer.
    val freeAnswer = prompt?.let { p -> view?.takeIf { it.words != null }?.let { p to it } }
    val inputFocus = remember { FocusRequester() }
    // D151: no band behind it — the box itself is the raised thing, as in the chat apps we compared.
    Column(Modifier.fillMaxWidth().padding(start = Gap.m, end = Gap.m, top = Gap.xs, bottom = Gap.s), verticalArrangement = Arrangement.spacedBy(Gap.xs)) {
        // Over the keys where the card brings its own: a refusal can say 「with the keys below」.
        val overKeys = view is DialogView.Keys
        if (overKeys) feedback?.let { Status(it, t.error) }
        when {
            // The card takes what the input box leaves and scrolls: with the keyboard up, a plan and its choices can be
            // taller than that, and would squeeze out the box they are answered in.
            prompt != null && view != null && !(prompt is Prompt.Permission && view == DialogView.Reading) -> Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gap.xs),
            ) {
                val write = { inputFocus.requestFocus(); Unit }
                DialogBlock(prompt, view, busy, dialog.stale, t, actions, dialog::again, write.takeIf { Ability.TALK in can })
            }
            prompt is Prompt.Permission -> PermissionRow(prompt, busy, t, actions, dialog::refused)
            prompt is Prompt.Request -> RequestCard(prompt, busy || menuStale, t, actions)
            state == DisplayState.BLOCKED -> Status(
                stringResource(R.string.status_waiting) + (session.status?.msg?.let { " · " + waitingWords().of(session) } ?: "") + if (Ability.KEYS in can) " — " + stringResource(R.string.status_answer_with_keys) else "", t.blocked,
            )
            state == DisplayState.WORKING -> Status(
                listOfNotNull(stringResource(R.string.section_work), work?.takeIf { it.working }?.elapsedMs(nowMs)?.let(::elapsed), session.status?.msg).joinToString(" · "), t.working,
            )
            // D139: nothing to stop and nothing to wait for — Claude takes new words while its background work runs.
            state == DisplayState.BACKGROUND -> Status(listOfNotNull(stringResource(R.string.status_background), session.status?.msg).joinToString(" · "), t.muted)
        }
        if (!overKeys) feedback?.let { Status(it, t.error) }
        if (KeyPadRule.needed(state, prompt, menuOpen, can = Ability.KEYS in can)) {
            // While blocked the line above already says it waits; what it waits on shows either way — blocked with
            // keys alone, the person had to go to the terminal to read it.
            if (menuOpen && state != DisplayState.BLOCKED) Status(stringResource(R.string.status_menu_open), t.blocked)
            if (menuOpen) menuText?.takeIf { it.isNotBlank() }?.let { MenuScreen(it, t) }
            // OK and Pick would say yes to what nobody has seen: the terminal view shows it as it stands, and has keys of its own.
            val partial = menuOpen && menuHidden
            if (partial) {
                Text(stringResource(R.string.menu_hidden), Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.sub)
                TextButton(onClick = onTerminal) { Text(stringResource(R.string.terminal_view), style = SctType.sub) }
            }
            KeyPad(busy, sideways, menuStale || partial) { actions.keys(listOf(it)) }
        }
        val stops = KeyPadRule.stops(state, can = Ability.KEYS in can)
        if (Ability.TALK !in can) {
            NoWords(keys = Ability.KEYS in can, t, onTerminal.takeIf { Ability.TERMINAL in can }) { if (stops) StopButton(busy, t, actions::stop) }
            return@Column
        }
        SlashSuggestions(text, slashNames, t) { onText("/$it ") }
        FileMentions(text, onMention, t) { path -> onText(text.substring(0, text.lastIndexOf('@') + 1) + path + " ") }
        // D151: one rounded box holding +, the words and the send button (the gap between box and button is gone with
        // it). Buttons stay at the bottom while the words grow upward.
        Column(
            Modifier.fillMaxWidth().background(t.raised, Corner.floating).border(1.dp, t.line, Corner.floating).padding(Gap.xs + 2.dp),
            verticalArrangement = Arrangement.spacedBy(Gap.xs),
        ) {
        if (attachments.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = Gap.xs, top = Gap.xs), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                attachments.forEach { file -> PendingCard(file, attachmentStages[file.local], enabled = !busy, t) { onTakeBack(file) } }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Gap.s),
        ) {
            val blocked = state == DisplayState.BLOCKED && freeAnswer == null
            // D233: files alone are a message too (a picture with no words).
            val canSend = (text.isNotBlank() || (attachments.isNotEmpty() && freeAnswer == null)) && !busy && !(freeAnswer != null && dialog.stale) &&
                attachmentStages.values.none { it == Attachments.Stage.COPYING } && !blocked && (Ability.TALK_OVER_MENU in can || !menuOpen)
            // Cleared first: a refused send (blocked command, open menu) puts the words back (D118·D119).
            val send = {
                val words = text
                onText("")
                freeAnswer?.let { (p, shown) -> actions.answerText(p, shown, words, dialog::again) } ?: actions.send(words)
            }
            AttachButton(enabled = !busy, t, onAttach) // D14·D24: a file to the session
            BasicTextField(
                text, onText,
                Modifier.weight(1f).align(Alignment.CenterVertically).padding(vertical = Gap.s).focusRequester(inputFocus)
                    .onInterceptKeyBeforeSoftKeyboard { e -> enterSends(e.nativeKeyEvent) { if (canSend) send() } },
                textStyle = SctType.body.copy(color = t.text), maxLines = 5, cursorBrush = SolidColor(t.text),
                decorationBox = { field ->
                    Box {
                        val hint = stringResource(
                            when {
                                freeAnswer != null -> if (prompt is Prompt.Plan) R.string.input_plan_change else R.string.input_free_answer
                                blocked -> R.string.input_answer_first
                                else -> R.string.input_hint
                            },
                        )
                        if (text.isEmpty()) Text(hint, color = t.muted, style = SctType.body, maxLines = 1)
                        field()
                    }
                },
            )
            // While it works and the box is empty the button stops it (2026-12-02: one button, not a row above);
            // words typed meanwhile still go (Claude Code queues them). D151: black and white, as the other apps.
            if (stops && text.isBlank()) StopButton(busy, t, actions::stop)
            else RoundIconButton(
                SctIcons.Send, stringResource(R.string.send), t, send, fill = if (canSend) t.text else t.raisedHigh,
                tint = if (canSend) t.background else t.muted, enabled = canSend,
            )
        }
        }
    }
}

@Composable
private fun StopButton(busy: Boolean, t: Tokens, onStop: () -> Unit) =
    RoundIconButton(SctIcons.Stop, stringResource(R.string.stop), t, onStop, fill = t.text, tint = t.background, enabled = !busy)

/**
 * In place of the input box where no words can be sent to the session from here: whoever looks for the box is told so. [keys] = these can be
 * pressed. [onTerminal] = a look at its terminal, null where there is none to offer. [beside] = what else of the box there is here.
 */
@Composable
internal fun NoWords(keys: Boolean, t: Tokens, onTerminal: (() -> Unit)?, beside: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().background(t.raised, Corner.floating).border(1.dp, t.line, Corner.floating).padding(horizontal = Gap.m, vertical = Gap.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(if (keys) R.string.session_keys_only else R.string.session_read_only), Modifier.weight(1f).padding(vertical = Gap.s), color = t.muted, style = SctType.sub)
        onTerminal?.let { TextButton(onClick = it) { Text(stringResource(R.string.terminal_view), style = SctType.sub) } }
        beside()
    }
}

/** D233: a picked file waiting in the box — its picture (or its name), and an × that takes it back. */
@Composable
private fun PendingCard(file: Attachments.Pending, stage: Attachments.Stage?, enabled: Boolean, t: Tokens, onTakeBack: () -> Unit) {
    val kind = Previews.kindOf(file.name)
    val copying = stage == Attachments.Stage.COPYING
    val picture by produceState<ImageBitmap?>(null, file.local, copying) {
        if (copying) return@produceState
        value = if (kind == FileKind.OTHER) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { localThumb(file.local, kind) }
    }
    val edge = if (stage == Attachments.Stage.FAILED) Modifier.border(2.dp, t.error, Corner.control) else Modifier
    Box(Modifier.size(64.dp).then(edge).clip(Corner.control).background(t.raisedHigh)) {
        picture?.let { Image(it, file.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            ?: Column(Modifier.fillMaxSize().padding(4.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (kind == FileKind.VIDEO) "🎞" else "📄", style = SctType.sub)
                Text(file.name, color = t.text, style = SctType.tiny, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        if (kind == FileKind.VIDEO && picture != null && stage == null) Text("▶", Modifier.align(Alignment.Center), color = Color.White, style = SctType.sub)
        // As the Gemini app shows a picture going up: dimmed, a circle turning in the middle; a tick once it is up.
        when (stage) {
            Attachments.Stage.COPYING, Attachments.Stage.UPLOADING -> Box(Modifier.fillMaxSize().background(Color(0x88000000)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.5.dp)
            }
            Attachments.Stage.SENT -> Box(Modifier.fillMaxSize().background(Color(0x44000000)), contentAlignment = Alignment.Center) {
                Text("✓", color = Color.White, style = SctType.title)
            }
            else -> Unit
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(3.dp).size(22.dp).clip(CircleShape).background(Color(0xCC000000))
                .clickable(enabled = enabled, onClick = onTakeBack),
            contentAlignment = Alignment.Center,
        ) { Text("✕", color = Color.White, style = SctType.tiny) }
    }
}

/** A small picture of a file on the phone, made smaller as it is read. */
private fun localThumb(path: String, kind: FileKind): ImageBitmap? = runCatching {
    if (kind == FileKind.VIDEO) {
        android.media.ThumbnailUtils.createVideoThumbnail(java.io.File(path), android.util.Size(192, 192), null).asImageBitmap()
    } else {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 192 && bounds.outHeight / (sample * 2) >= 192) sample *= 2
        android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }
}.getOrNull()

/** The line over the input box: what the session is doing, or what went wrong. */
@Composable
private fun Status(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(text, Modifier.padding(horizontal = Gap.xs), color = color, style = SctType.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/**
 * D143: a hardware Enter that sends ([SendKey]) is taken from the field, down and up, so it never adds a newline; it
 * sends once on the first press (a held key repeats). Anything else — Shift+Enter, the on-screen keyboard — goes on.
 * Caught before the keyboard app: with a hardware keyboard the keyboard app gets keys first and makes Enter a newline
 * (measured on the emulator with Gboard — a key handler on the field never saw it).
 */
private fun enterSends(e: android.view.KeyEvent, send: () -> Unit): Boolean {
    if (e.keyCode != android.view.KeyEvent.KEYCODE_ENTER && e.keyCode != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) return false
    val soft = e.flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD != 0
    if (!SendKey.sends(soft, e.isShiftPressed, e.isCtrlPressed, e.isAltPressed, e.isMetaPressed)) return false
    if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) send()
    return true
}

@Composable
private fun PermissionRow(prompt: Prompt.Permission, busy: Boolean, t: Tokens, actions: ConversationActions, unlike: (TerminalScreen) -> Unit) {
    // The whole command, never cut short (D181): a harmless first line could hide what the later lines run.
    val head = if (prompt.lines > 1) pluralStringResource(R.plurals.permission_waiting_lines, prompt.lines, prompt.lines)
    else stringResource(R.string.permission_waiting)
    Text(head, Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.sub)
    AskedFor(prompt.what.trimEnd(), t)
    Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
        Button(onClick = { actions.permit(prompt, allow = true, unlike) }, enabled = !busy) { Text(stringResource(R.string.allow)) }
        OutlinedButton(onClick = { actions.permit(prompt, allow = false, unlike) }, enabled = !busy) { Text(stringResource(R.string.deny)) }
    }
}

/** What Codex or Antigravity asks to do, with where and why (D257): row by row, a file of thousands of lines can be in it. */
@Composable
private fun RequestCard(request: Prompt.Request, waits: Boolean, t: Tokens, actions: ConversationActions) {
    val act = stringResource(
        when (request.act) {
            Prompt.Request.Act.RUN -> R.string.asks_run
            Prompt.Request.Act.EDIT -> R.string.asks_edit
            Prompt.Request.Act.TOOL -> R.string.asks_tool
            Prompt.Request.Act.RIGHTS -> R.string.asks_rights
            Prompt.Request.Act.INPUT -> R.string.asks_input
            Prompt.Request.Act.NETWORK -> R.string.asks_network
        },
    )
    val (lines, rows) = remember(request) { request.lines.size to request.rows }
    val head = if (lines > 1) pluralStringResource(R.plurals.permission_waiting_lines, lines, lines) else stringResource(R.string.permission_waiting)
    Text("$head · $act", Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.sub)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp).background(t.raised, Corner.control).padding(Gap.s)) {
        items(rows) { row -> Text(if (request.act == Prompt.Request.Act.EDIT) coloured(row, "diff", t) else AnnotatedString(row), color = t.text, style = SctType.code) }
    }
    // However much a model has to say for it, the buttons stay in sight.
    Column(Modifier.heightIn(max = 110.dp).verticalScroll(rememberScrollState())) {
        listOfNotNull(
            request.folder?.let { stringResource(R.string.asks_folder, it) },
            request.reason?.let { stringResource(R.string.asks_reason, it) },
            request.rights?.let { stringResource(R.string.asks_more, it) },
            request.who?.let { stringResource(R.string.subagent_title, it) },
        ).forEach { Text(it, Modifier.padding(horizontal = Gap.xs), color = t.muted, style = SctType.sub) }
    }
    if (request.choices.isEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
        Button(onClick = { actions.decide(request, true) }, enabled = !waits) { Text(stringResource(R.string.allow)) }
        OutlinedButton(onClick = { actions.decide(request, false) }, enabled = !waits) { Text(stringResource(R.string.deny)) }
    } else Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gap.xs)) {
        // D279: as they stand in the terminal. Codex sets what one does behind it, in a column of its own.
        request.choices.forEach { choice ->
            val (label, detail) = choice.split(Regex(" {2,}"), limit = 2).let { it.first() to it.getOrNull(1) }
            ChoiceButton(label, detail, waits, t) { actions.decide(request, choice) }
        }
    }
}

/** What is to be approved, all of it: a long command or plan scrolls inside its box. */
@Composable
private fun AskedFor(text: String, t: Tokens) = Text(
    text, style = SctType.code,
    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).background(t.raised, Corner.control)
        .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(Gap.s),
)

/**
 * The dialog as last read off the screen, [view] null while [prompt] has no need of it. [round] goes up to read it again (after each answer), [stale] until that is done.
 */
private class DialogState(prompt: Prompt?) {
    private val reads = prompt?.let { DialogReads(it) }
    var view by mutableStateOf(reads?.view.takeIf { prompt is Prompt.Question || prompt is Prompt.Plan || prompt is Prompt.Permission || prompt is Prompt.Untold })
        private set
    var round by mutableIntStateOf(0)
        private set
    var stale by mutableStateOf(false)
        private set

    suspend fun load(screen: suspend () -> TerminalScreen?) {
        if (stale) kotlinx.coroutines.delay(DialogReads.DRAW_MS)
        while (reads != null && view != null) {
            show(reads.read(screen()))
            if (!reads.more) return
            kotlinx.coroutines.delay(DialogReads.PAUSE_MS)
        }
    }

    fun again() {
        reads?.again()
        stale = reads?.current == false
        round++
    }

    fun refused(screen: TerminalScreen) {
        reads?.let { show(it.refused(screen)) }
    }

    private fun show(read: DialogView) {
        view = read
        stale = reads?.current == false
    }
}

/** Held over the whole input area: the buttons and the input box (D173) answer the same dialog. */
@Composable
private fun rememberDialog(prompt: Prompt?, actions: ConversationActions): DialogState {
    val d = remember(prompt) { DialogState(prompt) }
    // Opened from an alert the app was in the background: the session's machine is still connecting and the first
    // read fails — keep reading until the dialog is there (2026-12-02: no buttons until reopened).
    LaunchedEffect(d, d.round) { d.load(actions::screen) }
    return d
}

/**
 * A dialog answered from the terminal's screen, step by step as it stands there: read now and after every tap, so
 * several questions and the final review step each get their own buttons. What the app cannot turn into buttons shows
 * as the terminal has it, over the key pad ([DialogReads]). [write] puts the cursor in the input box; null: there is none, so words of one's own
 * are no answer here.
 */
@Composable
private fun DialogBlock(
    prompt: Prompt, view: DialogView, busy: Boolean, stale: Boolean, t: Tokens, actions: ConversationActions, again: () -> Unit, write: (() -> Unit)?,
) {
    val asked = (prompt as? Prompt.Question)?.msg ?: stringResource(R.string.question)
    val waiting = when (prompt) {
        is Prompt.Plan -> stringResource(R.string.plan_waiting)
        is Prompt.Permission, is Prompt.Untold -> stringResource(R.string.permission_waiting)
        else -> stringResource(R.string.question_waiting, asked)
    }
    // Until the screen is read again the card shows the step before: a second tap on it would be meant for that one.
    val waits = busy || stale
    val cancel = @Composable { TextButton(onClick = { actions.answer(prompt, view, "esc", again) }, enabled = !waits) { Text(stringResource(R.string.cancel), style = SctType.sub) } }
    when (view) {
        DialogView.Reading -> Status(waiting, t.blocked)
        is DialogView.Ask -> {
            val s = view.screen
            val step = if (s.tabs.size > 1) " (${s.tabs.count { it.answered } + 1}/${s.tabs.size})" else ""
            Text(s.text + step, Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.row)
            s.choices.forEach { c -> ChoiceButton(c.label, c.detail, waits, t) { actions.choose(prompt, view, c.key, again) } }
            // D173: what the terminal offers besides the choices. Cancel stops Claude; chat lets it ask instead.
            Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                s.chat?.let { c -> TextButton(onClick = { actions.choose(prompt, view, c.key, again) }, enabled = !waits) { Text(stringResource(R.string.question_chat), style = SctType.sub) } }
                cancel()
            }
        }
        is DialogView.Review -> {
            val s = view.screen
            Text(s.answers.joinToString("\n") { (q, a) -> "$q → $a" }, color = t.text, style = SctType.sub)
            Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                s.choices.forEachIndexed { i, c ->
                    val choose = { actions.choose(prompt, view, c.key, again) }
                    if (i == 0) Button(onClick = choose, enabled = !waits) { Text(c.label) } else OutlinedButton(onClick = choose, enabled = !waits) { Text(c.label) }
                }
            }
        }
        is DialogView.Approval -> {
            val s = view.screen
            Text(waiting, Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.sub)
            AskedFor(s.text, t)
            if (s.more) Text(stringResource(R.string.plan_more), Modifier.padding(horizontal = Gap.xs), color = t.muted, style = SctType.meta)
            // A long choice wraps in the terminal: its second line is the rest of it, not a description.
            s.choices.forEach { c -> ChoiceButton(listOfNotNull(c.label, c.detail).joinToString(" "), null, waits, t) { actions.choose(prompt, view, c.key, again) } }
            s.other?.let { own -> if (write != null) ChoiceButton(own.label, null, waits, t, write) }
            cancel()
        }
        is DialogView.Keys -> {
            Status(if (view.several) stringResource(R.string.question_multi, asked) else waiting + " — " + stringResource(R.string.status_answer_with_keys), t.blocked)
            view.menu.text?.takeIf { it.isNotBlank() }?.let { MenuScreen(it, t) }
            KeyPad(busy, view.menu.sideways, stale) { actions.answer(prompt, view, it, again) }
        }
    }
}

@Composable
private fun ChoiceButton(label: String, detail: String?, busy: Boolean, t: Tokens, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = !busy, modifier = Modifier.fillMaxWidth(), shape = Corner.control) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, color = if (busy) t.muted else t.text, style = SctType.row)
            detail?.let { Text(it, color = t.muted, style = SctType.meta) }
        }
    }
}

/**
 * D127: what the menu on the terminal shows, so the keys are pressed knowing what they pick — the app has no
 * terminal view (Orca switches to its terminal for such commands). Read only; read again after every key.
 */
@Composable
private fun MenuScreen(text: String, t: Tokens) {
    val down = androidx.compose.foundation.rememberScrollState(Int.MAX_VALUE)
    Box(
        Modifier.fillMaxWidth().heightIn(max = 260.dp).background(t.raised, Corner.control)
            .verticalScroll(down).horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(Gap.s),
    ) {
        Text(text, color = t.text, style = SctType.codeDense, softWrap = false)
    }
}

/** [stale] = the text over it is from before the last key. Keys that move can follow each other; OK and Pick take what is shown. */
@Composable
private fun KeyPad(busy: Boolean, sideways: Boolean, stale: Boolean = false, press: (String) -> Unit) {
    val label = mapOf("left" to "←", "right" to "→", "up" to "↑", "down" to "↓", "space" to stringResource(R.string.key_select), "enter" to stringResource(R.string.key_confirm), "esc" to stringResource(R.string.cancel))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gap.xs)) {
        (if (sideways) listOf("left", "right") + ActionCommands.PAD else ActionCommands.PAD).forEach { key ->
            // Narrow padding: seven keys on a phone left no room for the labels — ← → showed as specks on a phone held upright.
            OutlinedButton(
                onClick = { press(key) }, enabled = !busy && !(stale && key in listOf("enter", "space")), modifier = Modifier.weight(1f), shape = Corner.control,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 2.dp, vertical = Gap.s),
            ) {
                Text(label.getValue(key), style = SctType.sub, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** An action's failure, in words (D98: hc's own reasons come through as kinds). */
/**
 * D119: while the box holds a / command without arguments yet, the matching names — a few built-ins first, then the
 * session's own skills and commands. A tap fills the box; nothing is sent until the person sends it.
 */
@Composable
private fun SlashSuggestions(text: String, all: List<String>, t: Tokens, onPick: (String) -> Unit) {
    if (!text.startsWith("/") || ' ' in text) return
    val typed = text.drop(1).lowercase()
    val names = all.distinct().filter { it.lowercase().startsWith(typed) }
    if (names.isEmpty() || names == listOf(typed)) return
    // One line that scrolls sideways: the keyboard already takes half the screen.
    Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
        names.forEach { n ->
            androidx.compose.material3.SuggestionChip(onClick = { onPick(n) }, label = { Text("/$n", style = SctType.meta) }, shape = Corner.pill)
        }
    }
}

/**
 * D24: while the last word starts with @, files of the session's folder that hold what follows — Claude Code reads
 * an @path in a message as that file. A tap completes the word; nothing is sent until the person sends it.
 */
@Composable
private fun FileMentions(text: String, find: suspend (String) -> List<String>, t: Tokens, onPick: (String) -> Unit) {
    val query = Regex("(^|\\s)@([^\\s@]*)$").find(text)?.groupValues?.get(2)
    var found by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(query) {
        if (query == null) { found = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(250) // typing on: ask once it rests
        found = find(query)
    }
    if (query == null || found.isEmpty()) return
    Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
        found.forEach { p ->
            androidx.compose.material3.SuggestionChip(onClick = { onPick(p) }, label = { Text("@$p", style = SctType.meta) }, shape = Corner.pill)
        }
    }
}

/**
 * + opens a choice: photos and videos (the photo picker) or any files (Android's file picker). D151: a
 * round card of icon rows, as ChatGPT and Claude show theirs.
 */
@Composable
private fun AttachButton(enabled: Boolean, t: Tokens, onAttach: (AttachFrom) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundIconButton(SctIcons.Plus, stringResource(R.string.attach), t, { open = true }, fill = t.raisedHigh, enabled = enabled)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = Corner.floating, containerColor = t.raised) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.attach_media), style = SctType.row) }, onClick = { open = false; onAttach(AttachFrom.MEDIA) },
                leadingIcon = { Icon(SctIcons.Photo, contentDescription = null, tint = t.text, modifier = Modifier.size(20.dp)) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.attach_files), style = SctType.row) }, onClick = { open = false; onAttach(AttachFrom.FILES) },
                leadingIcon = { Icon(SctIcons.File, contentDescription = null, tint = t.text, modifier = Modifier.size(20.dp)) },
            )
        }
    }
}

fun actionMessage(context: android.content.Context, result: com.yorahm.core.hc.ActionResult): String =
    actionMessage(context, result.why, result.message, result.left, result.typed)

fun actionMessage(context: android.content.Context, why: String?, detail: String? = null, left: Boolean = false, typed: Boolean? = null): String {
    val main = when {
        // Many things go by that word, so the reason stands under it. It comes from the machine, in English.
        why == "cannot" && !detail.isNullOrBlank() -> "${context.getString(R.string.why_cannot)}\n$detail"
        why == "codex-link-busy" -> context.getString(R.string.link_busy, "Codex")
        why == "command-gone" -> context.getString(R.string.why_gone)
        why?.startsWith("command-") == true -> context.getString(if (typed == false) R.string.why_no_command else R.string.why_command_unconfirmed)
        else -> when (why) {
            "gone" -> context.getString(R.string.why_gone)
            "changed", "stale" -> context.getString(R.string.why_changed)
            "codex-link-failed" -> context.getString(R.string.link_failed)
            "blocked" -> context.getString(R.string.why_blocked)
            "dialog" -> context.getString(R.string.why_dialog)
            "offline" -> context.getString(R.string.why_offline)
            "no-system" -> context.getString(R.string.why_no_system)
            "cannot" -> context.getString(R.string.why_cannot)
            "not_here" -> context.getString(R.string.why_not_here)
            "not_running" -> context.getString(R.string.why_not_running)
            "timeout" -> context.getString(R.string.why_timeout)
            "output", "unavailable" -> context.getString(R.string.why_no_answer)
            "usage" -> context.getString(R.string.why_usage)
            "live" -> context.getString(R.string.why_live)
            "exists" -> context.getString(R.string.why_exists)
            "no_folder", "no-folder" -> context.getString(R.string.why_no_folder)
            "two-folders" -> context.getString(R.string.why_two_folders)
            "picker" -> context.getString(R.string.why_picker)
            "menu" -> context.getString(R.string.why_menu)
            "input" -> context.getString(R.string.why_input)
            "draft" -> context.getString(R.string.why_draft)
            "program" -> context.getString(R.string.why_program)
            "talk" -> context.getString(R.string.why_talk)
            "unknown" -> context.getString(R.string.why_unknown)
            "busy" -> context.getString(R.string.why_busy)
            "input-left" -> context.getString(R.string.why_input_left)
            "not-yes" -> context.getString(R.string.why_not_yes)
            "no-cancel" -> context.getString(R.string.why_no_cancel)
            "hidden" -> context.getString(R.string.menu_hidden)
            "unconfirmed" -> context.getString(R.string.why_unconfirmed)
            "already_open" -> context.getString(R.string.why_already_open)
            "not_there" -> context.getString(R.string.why_not_there)
            "not_typed" -> context.getString(R.string.why_not_typed)
            "not_taken" -> context.getString(R.string.why_not_taken, detail.orEmpty())
            null -> context.getString(R.string.why_failed)
            else -> context.getString(R.string.why_failed) + "\n" + why
        }
    }
    return if (left && why != "input-left") "$main\n${context.getString(R.string.why_input_left)}" else main
}
