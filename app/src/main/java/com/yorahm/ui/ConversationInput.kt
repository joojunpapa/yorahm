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
import androidx.compose.ui.input.key.onInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import com.yorahm.core.hc.ActionCommands
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.input.SendKey
import com.yorahm.core.state.DisplayState
import com.yorahm.core.state.Session
import com.yorahm.core.state.WorkTime
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.KeyPadRule
import androidx.compose.ui.res.stringResource
import com.yorahm.R

/** Where an attachment is picked from: the photo picker, or Android's file picker. */
enum class AttachFrom { MEDIA, FILES }

/** What the person can do from the conversation (D17·D18·D23·D25). */
interface ConversationActions {
    fun send(text: String)

    /** [after] runs once the keys went in — a several-question dialog then shows its next step. */
    fun answer(prompt: Prompt, keys: List<String>, after: () -> Unit = {})

    /** D173: the question answered in the person's words, through its 「Type something」 row [key]. */
    fun answerText(prompt: Prompt, key: String, text: String, after: () -> Unit = {})
    fun keys(keys: List<String>)
    fun stop()

    /** Reads the question dialog off the session's screen. */
    fun question(onRead: (QuestionScreen?) -> Unit)
}

/**
 * The bottom of the conversation: what the session is doing, answer buttons while it waits, the stop button while it
 * works, the key pad, and the input box. [feedback] = the last action's failure, in words.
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
    codex: Boolean = false,
    /** D233: files picked for this message, shown in the box with an × each; they go up when it is sent. */
    attachments: List<Attachments.Pending> = emptyList(),
    /** By a card's copy: copying or going up (a turning circle), up (a tick), or failed (a red edge). */
    attachmentStages: Map<String, Attachments.Stage> = emptyMap(),
    onTakeBack: (Attachments.Pending) -> Unit = {},
) {
    val state = session?.state
    val question = rememberQuestion(prompt as? Prompt.Question, actions)
    // D173: a question that takes words of its own makes the input box its answer.
    val freeAnswer = (prompt as? Prompt.Question)?.let { p -> (question.screen as? QuestionScreen.Ask)?.other?.let { p to it } }
    // D151: no band behind it — the box itself is the raised thing, as in the chat apps we compared.
    Column(Modifier.fillMaxWidth().padding(start = Gap.m, end = Gap.m, top = Gap.xs, bottom = Gap.s), verticalArrangement = Arrangement.spacedBy(Gap.xs)) {
        when {
            prompt is Prompt.Permission -> PermissionRow(prompt, busy, t, actions)
            prompt is Prompt.Question -> QuestionBlock(prompt, question, busy, t, actions)
            state == DisplayState.BLOCKED -> Status(
                stringResource(R.string.status_waiting) + (session.status?.msg?.let { " · $it" } ?: "") + " — " + stringResource(R.string.status_answer_with_keys), t.blocked,
            )
            state == DisplayState.WORKING -> Status(
                listOfNotNull(stringResource(R.string.section_work), work?.takeIf { it.working }?.elapsedMs(nowMs)?.let(::elapsed), session.status?.msg).joinToString(" · "), t.working,
            )
            // D139: nothing to stop and nothing to wait for — Claude takes new words while its background work runs.
            state == DisplayState.BACKGROUND -> Status(listOfNotNull(stringResource(R.string.status_background), session.status?.msg).joinToString(" · "), t.muted)
        }
        feedback?.let { Status(it, t.error) }
        if (KeyPadRule.needed(state, prompt, menuOpen)) {
            // While blocked the line above already says it waits; what it waits on shows either way — blocked with
            // keys alone, the person had to go to the terminal to read it.
            if (menuOpen && state != DisplayState.BLOCKED) Status(stringResource(R.string.status_menu_open), t.blocked)
            if (menuOpen) menuText?.takeIf { it.isNotBlank() }?.let { MenuScreen(it, t) }
            KeyPad(busy, actions, sideways)
        }
        SlashSuggestions(text, slashNames, t, includeClaude = !codex) { onText("/$it ") }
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
            val canSend = (text.isNotBlank() || (attachments.isNotEmpty() && freeAnswer == null)) && !busy &&
                attachmentStages.values.none { it == Attachments.Stage.COPYING } && !blocked && (!codex || !menuOpen)
            // Cleared first: a refused send (blocked command, open menu) puts the words back (D118·D119).
            val send = {
                val words = text
                onText("")
                freeAnswer?.let { (p, key) -> actions.answerText(p, key, words) { question.reads++ } } ?: actions.send(words)
            }
            AttachButton(enabled = !busy, t, onAttach) // D14·D24: a file to the session
            BasicTextField(
                text, onText,
                Modifier.weight(1f).align(Alignment.CenterVertically).padding(vertical = Gap.s)
                    .onInterceptKeyBeforeSoftKeyboard { e -> enterSends(e.nativeKeyEvent) { if (canSend) send() } },
                textStyle = SctType.body.copy(color = t.text), maxLines = 5, cursorBrush = SolidColor(t.text),
                decorationBox = { field ->
                    Box {
                        val hint = stringResource(when { freeAnswer != null -> R.string.input_free_answer; blocked -> R.string.input_answer_first; else -> R.string.input_hint })
                        if (text.isEmpty()) Text(hint, color = t.muted, style = SctType.body, maxLines = 1)
                        field()
                    }
                },
            )
            // While it works and the box is empty the button stops it (2026-12-02: one button, not a row above);
            // words typed meanwhile still go (Claude Code queues them). D151: black and white, as the other apps.
            if (state == DisplayState.WORKING && text.isBlank()) {
                RoundIconButton(SctIcons.Stop, stringResource(R.string.stop), t, actions::stop, fill = t.text, tint = t.background, enabled = !busy)
            } else {
                RoundIconButton(
                    SctIcons.Send, stringResource(R.string.send), t, send, fill = if (canSend) t.text else t.raisedHigh,
                    tint = if (canSend) t.background else t.muted, enabled = canSend,
                )
            }
        }
        }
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
private fun PermissionRow(prompt: Prompt.Permission, busy: Boolean, t: Tokens, actions: ConversationActions) {
    // The whole command, never cut short (D181): a harmless first line could hide what the later lines run.
    val head = if (prompt.lines > 1) pluralStringResource(R.plurals.permission_waiting_lines, prompt.lines, prompt.lines)
    else stringResource(R.string.permission_waiting)
    Text(head, Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.sub)
    Text(
        prompt.what.trimEnd(), style = SctType.code,
        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).background(t.raised, Corner.control)
            .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(Gap.s),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
        Button(onClick = { actions.answer(prompt, prompt.allow) }, enabled = !busy) { Text(stringResource(R.string.allow)) }
        OutlinedButton(onClick = { actions.answer(prompt, prompt.refuse) }, enabled = !busy) { Text(stringResource(R.string.deny)) }
    }
}

/** The question dialog as last read off the screen; [reads] goes up to read it again (after each answer). */
private class QuestionState {
    var screen by mutableStateOf<QuestionScreen?>(null)
    var reads by mutableIntStateOf(0)
}

/** Held over the whole input area: the buttons and the input box (D173) answer the same dialog. */
@Composable
private fun rememberQuestion(prompt: Prompt.Question?, actions: ConversationActions): QuestionState {
    val q = remember(prompt) { QuestionState() }
    // Opened from an alert the app was in the background: the session's machine is still connecting and the first
    // read fails — keep reading until the dialog is there (2026-12-02: no buttons until reopened).
    LaunchedEffect(prompt, q.reads) {
        q.screen = null
        if (prompt == null) return@LaunchedEffect
        repeat(QUESTION_TRIES) {
            actions.question { if (it != null) q.screen = it }
            kotlinx.coroutines.delay(1_500)
            if (q.screen != null) return@LaunchedEffect
        }
    }
    return q
}

/**
 * A question dialog, step by step as the terminal shows it: the screen is read now and after every tap, so several
 * questions and the final review step each get their own buttons. Several answers at once: the key pad.
 */
@Composable
private fun QuestionBlock(prompt: Prompt.Question, q: QuestionState, busy: Boolean, t: Tokens, actions: ConversationActions) {
    val answer = { key: String -> actions.answer(prompt, listOf(key)) { q.reads++ } }
    when (val s = q.screen) {
        null -> Status(stringResource(R.string.question_waiting, prompt.msg ?: stringResource(R.string.question)), t.blocked)
        is QuestionScreen.Ask -> {
            val step = if (s.tabs.size > 1) " (${s.tabs.count { it.answered } + 1}/${s.tabs.size})" else ""
            Text(s.text + step, Modifier.padding(horizontal = Gap.xs), color = t.blocked, style = SctType.row)
            s.choices.forEach { c ->
                OutlinedButton(onClick = { answer(c.key) }, enabled = !busy, modifier = Modifier.fillMaxWidth(), shape = Corner.control) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(c.label, style = SctType.row)
                        c.detail?.let { Text(it, color = t.muted, style = SctType.meta) }
                    }
                }
            }
            // D173: what the terminal offers besides the choices. Cancel stops Claude; chat lets it ask instead.
            Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                s.chat?.let { key -> TextButton(onClick = { answer(key) }, enabled = !busy) { Text(stringResource(R.string.question_chat), style = SctType.sub) } }
                TextButton(onClick = { answer("esc") }, enabled = !busy) { Text(stringResource(R.string.cancel), style = SctType.sub) }
            }
        }
        is QuestionScreen.Review -> {
            Text(s.answers.joinToString("\n") { (q, a) -> "$q → $a" }, color = t.text, style = SctType.sub)
            Row(horizontalArrangement = Arrangement.spacedBy(Gap.s)) {
                s.choices.forEachIndexed { i, c ->
                    if (i == 0) Button(onClick = { answer(c.key) }, enabled = !busy) { Text(c.label) }
                    else OutlinedButton(onClick = { answer(c.key) }, enabled = !busy) { Text(c.label) }
                }
            }
        }
        QuestionScreen.Unsupported -> {
            Status(stringResource(R.string.question_multi, prompt.msg ?: stringResource(R.string.question)), t.blocked)
            KeyPad(busy, actions)
        }
    }
}

private const val QUESTION_TRIES = 10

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

@Composable
private fun KeyPad(busy: Boolean, actions: ConversationActions, sideways: Boolean = false) {
    val label = mapOf("left" to "←", "right" to "→", "up" to "↑", "down" to "↓", "space" to stringResource(R.string.key_select), "enter" to stringResource(R.string.key_confirm), "esc" to stringResource(R.string.cancel))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gap.xs)) {
        (if (sideways) listOf("left", "right") + ActionCommands.PAD else ActionCommands.PAD).forEach { key ->
            // Narrow padding: seven keys on a phone left no room for the labels — ← → showed as specks on a phone held upright.
            OutlinedButton(
                onClick = { actions.keys(listOf(key)) }, enabled = !busy, modifier = Modifier.weight(1f), shape = Corner.control,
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
private fun SlashSuggestions(text: String, sessionNames: List<String>, t: Tokens, includeClaude: Boolean, onPick: (String) -> Unit) {
    if (!text.startsWith("/") || ' ' in text) return
    val typed = text.drop(1).lowercase()
    val names = ((if (includeClaude) com.yorahm.core.hc.SlashCommands.SUGGESTED else emptyList()) + sessionNames).distinct().filter { it.lowercase().startsWith(typed) }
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

fun actionMessage(context: android.content.Context, why: String?): String = context.getString(
    when (why) {
        "changed" -> R.string.why_changed
        "codex-link-busy" -> R.string.codex_link_busy
        "codex-link-failed" -> R.string.codex_link_failed
        "blocked" -> R.string.why_blocked
        "offline" -> R.string.why_offline
        "timeout" -> R.string.why_timeout
        "live" -> R.string.why_live
        "no-folder" -> R.string.why_no_folder
        "two-folders" -> R.string.why_two_folders
        "picker" -> R.string.why_picker
        "menu" -> R.string.why_menu
        "input" -> R.string.why_input
        "unconfirmed" -> R.string.why_unconfirmed
        null -> R.string.why_failed
        else -> return context.getString(R.string.why_failed_with, why)
    },
)
