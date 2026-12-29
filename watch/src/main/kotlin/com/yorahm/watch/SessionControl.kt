package com.yorahm.watch

import com.yorahm.core.hc.ActionCommands
import com.yorahm.core.hc.AgentScreen
import com.yorahm.core.hc.AgyPickers
import com.yorahm.core.hc.AppSkills
import com.yorahm.core.hc.CannotThere
import com.yorahm.core.hc.CodexPicker
import com.yorahm.core.hc.HcSystem
import com.yorahm.core.hc.LaunchTicket
import com.yorahm.core.hc.ActionResult
import com.yorahm.core.hc.withKeyTarget
import com.yorahm.core.hc.Pickers
import com.yorahm.core.hc.Ultracode
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.SessionSystem
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.hc.WeekUsage
import com.yorahm.core.state.ownerOf
import com.yorahm.core.system.Can
import com.yorahm.core.system.OwnReply
import com.yorahm.core.system.OwnSystem
import com.yorahm.core.state.Session
import com.yorahm.core.system.SessionSystems
import com.yorahm.core.transcript.TranscriptParser
import com.yorahm.core.transcript.TranscriptCommands
import com.yorahm.core.transcript.HelperLine
import com.yorahm.core.transcript.Prompt
import com.yorahm.core.transcript.AgyTranscript
import com.yorahm.core.transcript.CodexTranscript
import com.yorahm.core.hc.RemoteCommand
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import com.yorahm.ssh.SshConnection
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * What the phone does to sessions (D17·D18·D23·D25·D98), on the machine that owns each one, over the supervisor's
 * live connection. Addresses are `<machine>/tN` (D19); the session system there gets the bare `tN`. Which one that is, the name of the
 * terminal says: each command goes out with the files of its system, and of no other.
 *
 * What cannot be done with a session is not asked of its machine either (why = cannot). The screens go by the same word ([WatchState.can]) and do
 * not offer it, but one that is up already, or a step that is under way, may not have heard of it yet.
 */
class SessionControl(
    private val connection: suspend (host: String) -> SshConnection?,
    /** What a wait for a screen goes by, and how long ago a session was opened. */
    internal val time: TimeSource = TimeSource.Monotonic,
    /** The session system that a new session on this machine goes to ([Supervisor.startsIn]); null: it has none, so none is started. */
    private val startsIn: suspend (host: String) -> SessionSystem? = { null },
    private val systems: SessionSystems = SessionSystems.KNOWN,
    /** What is known of the sessions at this moment. */
    private val state: () -> WatchState = { WatchState(known = systems) },
) {
    private val actions = ActionCommands(systems)
    private val claude = TranscriptCommands(systems)
    private val codex = CodexTranscript(systems)
    private val agy = AgyTranscript(systems)

    suspend fun send(address: String, text: String) = prepareSend(address, text)()

    fun prepareSend(address: String, text: String, shown: Session? = state().sessions[address]) = prepareWords(address, shown) { actions.send(it, text) }

    /** D233: uploaded files and words, as a person pastes them (see talk.py send_files). */
    suspend fun sendFiles(address: String, paths: List<String>, text: String) = prepareFiles(address, text)(paths)

    fun prepareFiles(address: String, text: String, shown: Session? = state().sessions[address]): suspend (List<String>) -> ActionResult {
        return { paths -> pressing(address, needs = arrayOf(Can.WORDS), lost = UNCONFIRMED, shown = shown) { actions.sendFiles(it, paths, text) } }
    }

    private fun prepareWords(address: String, shown: Session?, build: (String) -> String): suspend () -> ActionResult {
        return { pressing(address, needs = arrayOf(Can.WORDS), lost = UNCONFIRMED, shown = shown, build = build) }
    }

    suspend fun screen(address: String): String? =
        on(address, Can.READ) { actions.read(it, history = 120) }.text

    /** What stands in front of a Codex or Antigravity session; null when it cannot be read. */
    suspend fun agentScreen(address: String): AgentScreen? = on(address, Can.READ) { actions.look(it) }.agent

    /** Allow or Deny for [request] alone: once anything else stands there nothing is pressed (why = stale). */
    suspend fun codexAnswer(address: String, request: Prompt.Request, allow: Boolean) =
        pressing(address) { actions.codexAnswer(it, request.dialog, allow) }

    /** The choice of the terminal's own in these words, as long as it stands there for [request] (D279). */
    suspend fun codexAnswer(address: String, request: Prompt.Request, choice: String) =
        pressing(address) { actions.codexAnswer(it, request.dialog, choice) }

    suspend fun codexPick(address: String, heading: String, choice: String) =
        pressing(address) { actions.codexPick(it, heading, choice) }

    /** The pad over a menu or dialog of Codex, [dialog] = the one the phone shows ([AgentScreen]). */
    suspend fun codexKeys(address: String, dialog: String?, keys: List<String>) =
        pressing(address) { actions.codexKeys(it, dialog, keys) }

    suspend fun codexCommand(address: String, command: String) = prepareCodexCommand(address, command)()

    fun prepareCodexCommand(address: String, command: String, shown: Session? = state().sessions[address]) = prepareWords(address, shown) { actions.codexCommand(it, command) }

    suspend fun linkCodexConversation(address: String): ActionResult =
        on(address, Can.LABEL, Can.WORDS, Can.KEYS) { codex.link(it) }

    suspend fun codexPage(address: String, known: String?, start: Long, end: Long = -1): CodexTranscript.Page? =
        codexExec(ownerOf(address), codex.page(address.substringAfter('/'), known, start, end))?.let(codex::parse)

    suspend fun codexUsage(host: String, terminals: List<String>): CodexTranscript.AccountUsageBatch? =
        accounts(host, terminals, 18_000, codex::accountUsage, codex::parseAccountUsage, CodexTranscript.AccountUsageBatch::and)

    /**
     * What a machine says of the accounts that these [terminals] use. Each session system there is asked for its own, all at the same time.
     * Null when one of them has not answered: a part of it would pass for the whole, and the accounts of the others for gone.
     */
    private suspend fun <B : Any> accounts(
        host: String, terminals: List<String>, withinMs: Long, command: (List<String>) -> String, parse: (String) -> B?, both: (B, B) -> B,
    ): B? = try {
        coroutineScope {
            val own = terminals.groupBy { systems.find(it) }.values.ifEmpty { listOf(emptyList()) }
            own.map { async { withTimeoutOrNull(withinMs) { connection(host)?.lines(RemoteCommand.untilStdinCloses(command(it)))?.firstOrNull()?.let(parse) } } }
                .awaitAll().reduce { all, more -> if (all == null || more == null) null else both(all, more) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun codexModels(host: String): List<CodexTranscript.Model> =
        codexExec(host, codex.models())?.let(codex::parseModels).orEmpty()

    suspend fun agyAnswer(address: String, request: Prompt.Request, allow: Boolean) =
        pressing(address) { actions.agyAnswer(it, request.dialog, allow) }

    suspend fun agyAnswer(address: String, request: Prompt.Request, choice: String) =
        pressing(address) { actions.agyAnswer(it, request.dialog, choice) }

    /** The pad over a menu or dialog of Antigravity, as [codexKeys]. */
    suspend fun agyKeys(address: String, dialog: String?, keys: List<String>) =
        pressing(address) { actions.agyKeys(it, dialog, keys) }

    suspend fun agyPage(address: String, known: String?, start: Long, end: Long = -1): AgyTranscript.Page? =
        codexExec(ownerOf(address), agy.page(address.substringAfter('/'), known, start, end))?.let(agy::parse)

    suspend fun agyUsage(host: String, terminals: List<String>): AgyTranscript.AccountUsageBatch? =
        accounts(host, terminals, 20_000, agy::accountUsage, agy::parseAccountUsage, AgyTranscript.AccountUsageBatch::and)

    suspend fun agyModels(host: String): List<AgyTranscript.Model> =
        codexExec(host, agy.models())?.let(agy::parseModels).orEmpty()

    /** D240: reads the open agy session's /model picker (options, current model, efforts) then closes it with Esc. */
    suspend fun agyModelMenu(address: String): AgyPickers.ModelMenu? = inAgyPicker(address) {
        if (!openAgyPicker(address, "/model").ok) return@inAgyPicker null
        awaitScreen(address) { AgyPickers.modelMenu(it) }
    }

    /**
     * D240: one agy picker at a time, and none left open. Two opens close together typed the second `/model` into
     * the first picker's search (measured 2026-12-17); a read cancelled between its open and its esc (the dialog
     * closed) left the picker on the terminal. The closing runs even when cancelled.
     */
    private val agyPicker = Mutex()

    /** A picker this app opened and has not seen closed (guarded by [agyPicker]). */
    private var agyPickerUp = false

    /** True while this app is driving an agy `/model` or `/effort` picker on the terminal (D240). */
    fun isAgyPickerRunning(): Boolean = agyPicker.isLocked

    private suspend fun <T> inAgyPicker(address: String, body: suspend () -> T): T = agyPicker.withLock {
        try {
            body()
        } finally {
            if (agyPickerUp) withContext(NonCancellable) { closeAgyPicker(address) }
            agyPickerUp = false
        }
    }

    /** Counted as up before it is sent: cancelled mid-send, the open may still reach the terminal. */
    private suspend fun openAgyPicker(address: String, command: String): ActionResult {
        agyPickerUp = true
        return pressing(address, needs = arrayOf(Can.WORDS)) { actions.agyCommand(it, command) }.also { if (!it.ok) agyPickerUp = false }
    }

    /**
     * Esc once the picker shows (it may still be drawing after a cancelled open), then wait for it to go. Not a whole wait again for
     * one that has not shown in the last: no other picker opens until this is over.
     */
    private suspend fun closeAgyPicker(address: String) {
        fun up(screen: String) = AgyPickers.modelMenu(screen) != null || AgyPickers.effortMenu(screen) != null
        awaitScreen(address, atMost = 3.seconds) { s -> true.takeIf { up(s) } } ?: return
        keys(address, listOf("esc"))
        awaitScreen(address) { s -> true.takeIf { !up(s) } }
    }

    /** D240: picks a model in agy's /model menu (updates host global default as warned in the dialog). */
    suspend fun setAgyModel(address: String, label: String): ActionResult = inAgyPicker(address) {
        val opened = openAgyPicker(address, "/model")
        if (!opened.ok) return@inAgyPicker opened
        val moves = awaitScreen(address) { screen ->
            AgyPickers.modelMenu(screen)?.let { m ->
                m.options.indexOfFirst { it.label == label }.takeIf { it >= 0 }
                    ?.let { AgyPickers.moves(m.cursor, it, "up", "down") to screen }
            }
        } ?: return@inAgyPicker ActionResult(false, "picker", null, emptyList())
        val sent = keys(address, moves.first, shown = moves.second)
        if (!sent.ok) return@inAgyPicker sent
        val closed = awaitScreen(address) { s -> true.takeIf { AgyPickers.modelMenu(s) == null } }
        if (closed != null) agyPickerUp = false
        if (closed != null) ActionResult(true, null, null, emptyList()) else ActionResult(false, "unconfirmed", null, emptyList())
    }

    /** D240: picks an effort level in agy's /effort menu (updates host global default as warned in the dialog). */
    suspend fun setAgyEffort(address: String, level: String): ActionResult = inAgyPicker(address) {
        val opened = openAgyPicker(address, "/effort")
        if (!opened.ok) return@inAgyPicker opened
        val moves = awaitScreen(address) { screen ->
            AgyPickers.effortMenu(screen)?.let { m ->
                m.levels.indexOf(level).takeIf { it >= 0 }
                    ?.let { AgyPickers.moves(m.cursor, it, "left", "right") to screen }
            }
        } ?: return@inAgyPicker ActionResult(false, "picker", null, emptyList())
        val sent = keys(address, moves.first, shown = moves.second)
        if (!sent.ok) return@inAgyPicker sent
        val closed = awaitScreen(address) { s -> true.takeIf { AgyPickers.effortMenu(s) == null } }
        if (closed != null) agyPickerUp = false
        if (closed != null) ActionResult(true, null, null, emptyList()) else ActionResult(false, "unconfirmed", null, emptyList())
    }

    private suspend fun codexExec(host: String, command: String): String? = try {
        connection(host)?.exec(command)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }


    /** A key is for the program that the phone knows in front there, and nothing goes in once it is another. Of its conversation only the session system's own
     *  word counts: what the phone has read of it comes later, and right behind a /clear it is still the one before. */
    private suspend fun pressing(address: String, screen: String? = null, needs: Array<Can> = arrayOf(Can.KEYS), lost: ActionResult = OFFLINE, shown: Session? = state().sessions[address], build: (String) -> String): ActionResult =
        on(address, *needs, lost = lost) { withKeyTarget(build(it), shown, screen) }

    suspend fun keys(address: String, keys: List<String>, shown: String? = null) = pressing(address, screen = shown) { actions.keys(it, keys) }

    /** The pad over a menu, [dialog] = the one it stands under: nothing pressed once it is closed, or another has come (why = changed). */
    suspend fun menuKey(address: String, dialog: String?, key: String) = pressing(address) { actions.menuKey(it, dialog, key) }

    /** D119 C: a bare / command typed as keys — refused (why = input·menu) rather than typed after someone's words. */
    suspend fun command(address: String, command: String) = prepareCommand(address, command)()

    fun prepareCommand(address: String, command: String, shown: Session? = state().sessions[address]) = prepareWords(address, shown) { actions.command(it, command) }

    /** D24: files in the session's folder for an @ mention (empty when it cannot be reached). */
    suspend fun files(address: String, folder: String, query: String): List<String> =
        on(address) { actions.files(folder, query) }.files

    /** D119: the session machine's skills and commands for the / suggestions (empty when it cannot be reached). */
    suspend fun commands(address: String, folder: String?): List<String> =
        on(address) { actions.commands(folder) }.files

    /**
     * Allow or Deny (D18). Nothing is pressed once another request stands there (why = changed), when unsent words at the
     * terminal would take the key (draft, D253), when the first choice is no plain 「Yes」 (not-yes) or a menu stands over the
     * request (menu) — with those two the screen comes back, for its own choices.
     */
    suspend fun permit(address: String, prompt: Prompt.Permission, allow: Boolean) =
        pressing(address) { actions.permit(it, prompt.turn, prompt.asked, allow) }

    /** A numbered choice of the [dialog] the phone shows, while the terminal still does. [words] = its row for own words. */
    suspend fun choose(address: String, prompt: Prompt, dialog: String, key: String, words: String?) =
        pressing(address) { actions.choose(it, prompt.turn, prompt.kind, dialog, key, words, typedInto(address, prompt), (prompt as? Prompt.Permission)?.asked ?: (prompt as? Prompt.Untold)?.asked) }

    /** Cancel, or a key of the pad: same guard. [dialog] null = the phone shows nothing of it yet, so nothing is pressed. */
    suspend fun answer(address: String, prompt: Prompt, dialog: String?, key: String) =
        if (dialog == null) CHANGED else pressing(address) { actions.answer(it, prompt.turn, prompt.kind, dialog, key, typedInto(address, prompt)) }

    /** D173: a question or a plan answered in the person's words, through its row for them, [words]. */
    suspend fun answerText(address: String, prompt: Prompt, dialog: String, words: String, text: String): ActionResult {
        val answered = pressing(address, needs = arrayOf(Can.WORDS, Can.KEYS), lost = UNCONFIRMED) { actions.answerText(it, prompt.turn, prompt.kind, dialog, words, text) }
        // Unconfirmed: they may be in it all the same.
        if (answered.ok || answered.why == "unconfirmed") typed[address] = prompt.turn to typedInto(address, prompt) + text
        return answered
    }

    /**
     * The phone's own words in the dialog each session waits with, by its turn: a cancel puts them into Claude Code's input
     * box, and the machine takes them out again as long as nothing else stands there.
     */
    private val typed = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<String>>>()

    private fun typedInto(address: String, prompt: Prompt): List<String> = typed[address]?.takeIf { it.first == prompt.turn }?.second.orEmpty()

    suspend fun stop(address: String, clear: Int) = pressing(address) { actions.stop(it, clear) }

    /** Where nobody has to take it off the list it is not asked to be: it leaves by itself. */
    suspend fun kill(address: String, alsoRemove: Boolean) = on(address, Can.END) { actions.kill(it, alsoRemove && Can.REMOVE in state().can(address)) }

    suspend fun rm(address: String) = on(address, Can.REMOVE) { actions.rm(it) }

    /** What the window for it has offered as somebody tapped ([EndRule]), though the session may have gone on since. */
    suspend fun end(address: String, entry: EndRule.Entry, alsoRemove: Boolean): ActionResult = when (entry) {
        EndRule.Entry.END -> kill(address, alsoRemove)
        EndRule.Entry.REMOVE -> rm(address)
        EndRule.Entry.ONLY_THERE, EndRule.Entry.LEAVES_ITSELF -> CANNOT
    }

    /**
     * D14: a phone file up to the session's machine, into ~/yorahm-files/<session>/ — outside the project (git stays
     * clean) and outside hc's own file folder (hc rm would delete it, and it renames Korean names). Returns the
     * absolute path, or null when the machine is not up. D245: the folder takes the product's name (it was
     * ~/sct-files until 2026-12-18; what is there stays, older messages name it).
     */
    suspend fun upload(address: String, sessionName: String?, fileName: String, input: java.io.InputStream): String? {
        // The picker is another app: while it is open this app is in the background and only the background machine stays connected
        // (D47). Coming back, the other machines reconnect within seconds — wait for them instead of failing.
        val c = connectionWithin(ownerOf(address), RECONNECT_WAIT_MS) ?: return null
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return runCatching { c.upload("$UPLOAD_DIR/${safeName(sessionName ?: address.substringAfter('/'))}/$stamp-${safeName(fileName)}", input) }.getOrNull()
    }

    /** D113: a file's size on the session's machine; null when it cannot be reached or there is no such file. */
    suspend fun size(address: String, remotePath: String): Long? =
        connection(ownerOf(address))?.let { c -> runCatching { c.size(remotePath) }.getOrNull() }

    /** D113: a piece of a file, for thumbnails; null on any failure. */
    suspend fun readRange(address: String, remotePath: String, offset: Long, length: Int): ByteArray? =
        connection(ownerOf(address))?.let { c -> runCatching { c.readRange(remotePath, offset, length) }.getOrNull() }

    /**
     * D14: a file of the session's machine to the phone; null = not up or failed, [TooLarge] passes through. [max] is
     * enforced while copying, whatever size the machine reported.
     */
    suspend fun download(address: String, remotePath: String, output: java.io.OutputStream, max: Long = MAX_DOWNLOAD): Long? {
        val c = connection(ownerOf(address)) ?: return null
        return try {
            c.download(remotePath, output, max)
        } catch (e: com.yorahm.ssh.TooLarge) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** D29: the freshest weekly usage among [hosts] (each machine caches its own; the latest reply wins, like hcl). */
    suspend fun weekUsage(hosts: List<String>): WeekUsage? =
        hosts.mapNotNull { exec(it, actions.usage()).usage }.maxByOrNull { it.asOfSec }

    /** Personas on [host] (global + [project]'s own) for the new-agent window (D101). */
    suspend fun agents(host: String, project: String?): List<String> = exec(host, actions.agents(project)).files

    /** MCP config files on [host] for the new-agent window (D101); empty when it cannot be reached. */
    suspend fun mcps(host: String): List<String> = exec(host, actions.mcps()).files

    /** D103: the models the session's /model picker offers (opened, read, closed with Esc — Esc keeps the model). */
    suspend fun models(address: String): Pickers.ModelMenu? {
        if (!on(address, Can.WORDS) { actions.command(it, "/model") }.ok) return null
        val menu = awaitScreen(address) { Pickers.modelMenu(it) }
        keys(address, listOf("esc"))
        return menu
    }

    /** D103: effort for this session only — arrows on the /effort picker, then s; checked by the line it prints. */
    suspend fun setEffort(address: String, level: String): ActionResult {
        val target = Pickers.EFFORTS.indexOf(level).also { require(it >= 0) }
        return throughPicker(address, "/effort", { Pickers.effortTold(it, level) }) { screen ->
            Pickers.effortCursor(screen)?.let { Pickers.moves(it, target, "left", "right") }
        }
    }

    /**
     * Ultracode for this session only. By the command, not in the picker: it saves nothing in this one case, is taken while Claude Code works as
     * well, and says why where it is not to be had — then why = not_taken, message = its words. [shown] = the session as the phone read it
     * ([reading]): nothing goes to another conversation in its place, and what stands there is not taken for this one's.
     */
    suspend fun setUltracode(address: String, wanted: Boolean, shown: Session?): ActionResult {
        val talk = shown?.conversation?.id
        // A session that has just begun gets its conversation with the first thing that is said in it, which this can be.
        fun gone() = reading(address).let { it?.foregroundPid != shown?.foregroundPid || talk != null && it?.conversation?.id != talk }
        val read = on(address, Can.READ) { actions.read(it) }
        val before = Ultracode.seen(read.text ?: return unread(read))
        // After the look, which takes a while: the machine compares what goes with it, but knows of no conversation where the phone knew of none.
        if (gone() || talk != reading(address)?.conversation?.id) return ActionResult(false, "changed", null, emptyList())
        val sent = prepareSend(address, Ultracode.command(wanted), shown)()
        if (!sent.ok) return sent
        return awaitScreen(address) { screen ->
            val now = Ultracode.seen(screen)
            when {
                gone() -> UNCONFIRMED
                now.on == wanted || wanted && now.named == true && before.named == false -> ActionResult(true, null, null, emptyList())
                // The same refusal as before the command may still be the one before.
                now.refused != null && (now.refused != before.refused || now.asked > before.asked) -> ActionResult(false, "not_taken", null, emptyList(), message = now.refused)
                else -> null
            }
        } ?: UNCONFIRMED
    }

    /** The session as the phone has it now, for what is asked of it by what is read next. */
    fun reading(address: String): Session? = state().sessions[address]

    /** D103: model for this session only — arrows on the /model picker, then s. [label] as the picker lists it. */
    suspend fun setModel(address: String, label: String, shownAs: String): ActionResult =
        throughPicker(address, "/model", { Pickers.modelTold(it, shownAs) }) { screen ->
            Pickers.modelMenu(screen)?.let { m -> m.options.indexOfFirst { it.label == label }.takeIf { it >= 0 }?.let { Pickers.moves(m.cursor, it, "up", "down") } }
        }

    /**
     * Opens a picker, works out the keys from what is on screen, presses them, and compares what Claude Code has [told] of the change before
     * and after — an old line from an earlier change must not pass for this one. Anything unexpected: Esc (= cancel).
     */
    private suspend fun throughPicker(address: String, open: String, told: (String) -> Pickers.Told, plan: (String) -> List<String>?): ActionResult {
        // Read off the screen alone (120 rows): right after a change `hc read --lines` took 2.5 s, the screen 0.06 s
        // (measured 2026-12-02); the new line lands just above the input box, on screen.
        val read = on(address, Can.READ) { actions.read(it) }
        val before = read.text?.let(told) ?: return unread(read)
        val sent = on(address, Can.WORDS) { actions.command(it, open) }
        if (!sent.ok) return sent
        val keys = awaitScreen(address) { screen -> plan(screen)?.let { it to screen } }
        if (keys == null) {
            keys(address, listOf("esc"))
            return ActionResult(false, "picker", null, emptyList())
        }
        val picked = keys(address, keys.first, shown = keys.second)
        if (!picked.ok) return picked
        // Done, or Claude Code asks once more before switching models (why = confirm, text = its warning): the
        // person answers that in the app — [confirmSwitch].
        val outcome = awaitScreen(address) { screen ->
            if (told(screen).since(before)) ActionResult(true, null, null, emptyList())
            else Pickers.switchConfirm(screen)?.let { ActionResult(false, "confirm", null, emptyList(), text = it) }
        }
        return outcome ?: ActionResult(false, "unconfirmed", null, emptyList())
    }

    /**
     * Answers the 「Switch model?」 warning [setModel] stopped at. Yes = its first choice, checked by the line the
     * switch prints; no = Esc, then Esc again for the picker it goes back to. Pressed only while the warning is
     * still on screen.
     */
    suspend fun confirmSwitch(address: String, shownAs: String, yes: Boolean): ActionResult {
        val read = on(address, Can.READ) { actions.read(it) }
        val screen = read.text ?: return unread(read)
        if (Pickers.switchConfirm(screen) == null) return ActionResult(false, "changed", null, emptyList())
        if (!yes) {
            keys(address, listOf("esc"))
            awaitScreen(address) { s -> true.takeIf { Pickers.switchConfirm(s) == null } }
            return keys(address, listOf("esc"))
        }
        val before = Pickers.modelTold(screen, shownAs)
        val picked = keys(address, listOf("1"), shown = screen)
        if (!picked.ok) return picked
        val done = awaitScreen(address) { s -> true.takeIf { Pickers.modelTold(s, shownAs).since(before) } }
        return if (done != null) ActionResult(true, null, null, emptyList()) else ActionResult(false, "unconfirmed", null, emptyList())
    }

    /**
     * Reads the screen until [ready] gives a value, for [atMost] by the clock, the last time after that. A fixed wait (1.2 s,
     * twice per change) was most of the time left once the open itself got fast; a read takes ~60 ms, over a slow link many
     * times that: the pauses alone do not say how long it has been.
     */
    private suspend fun <T> awaitScreen(address: String, atMost: Duration = PICKER_WAIT, ready: (String) -> T?): T? {
        val begun = time.markNow()
        while (true) {
            on(address, Can.READ) { actions.read(it) }.text?.let(ready)?.let { return it }
            if (begun.elapsedNow() >= atMost) return null
            delay(POLL_MS)
        }
    }

    /**
     * D124: the opening line of the session's last answer, for the done alert. From its own machine when that is
     * linked, else through [relay] (the watching machine reaches it by the same name). Null on any failure — the alert
     * then stays as it was.
     */
    suspend fun lastAnswer(address: String, relay: String?): String? {
        val owner = ownerOf(address)
        val direct = connection(owner)
        val out = runCatching {
            val command = claude.last(address.substringAfter('/'))
            when {
                direct != null -> direct.exec(command)
                relay != null && relay != owner -> connection(relay)?.exec(claude.via(owner, command))
                else -> null
            }
        }.getOrNull() ?: return null
        return (out.lineSequence().firstOrNull { it.isNotBlank() }?.let(TranscriptParser::parse) as? HelperLine.Last)?.text
    }

    /** The Claude session's screen as it stands: its dialogs and menus are only there. Null when it cannot be read. */
    suspend fun claudeScreen(address: String): TerminalScreen? = on(address, Can.READ) { actions.read(it) }.screen

    /**
     * D104: a menu waits for keys on the session's terminal; null when the screen cannot be read. [Menu.sideways] = D119 D.
     * [waiting] = hc says a dialog does: then what stands there shows whether or not it has hints the app knows.
     */
    suspend fun menuOnScreen(address: String, waiting: Boolean = false): Menu? =
        claudeScreen(address)?.let { Menu.of(it, open = waiting || QuestionScreen.menuOnScreen(it.text)) }

    /**
     * [text] = the menu's lines while one is open (D127), shown above the key pad; [dialog] = which one, to go with a key
     * for a dialog that waits ([answer]). For Codex and Antigravity the rest too: what is asked for, in place of the pad;
     * whether a part of it may be missing, and the pad then has no OK; Codex's lists for buttons.
     */
    data class Menu(
        val open: Boolean, val sideways: Boolean, val text: String? = null, val dialog: String? = null,
        val request: Prompt.Request? = null, val hidden: Boolean = false, val picker: CodexPicker? = null,
    ) {
        companion object {
            /** The menu on [screen]; [open] is given when the helper has just refused a send over it. */
            fun of(screen: String, open: Boolean = QuestionScreen.menuOnScreen(screen)) =
                Menu(open, QuestionScreen.arrowsOnScreen(screen), if (open) QuestionScreen.menuText(screen) else null)

            fun of(screen: TerminalScreen, open: Boolean) = of(screen.text, open).copy(dialog = screen.dialog.takeIf { open })

            /** Codex or Antigravity, as its machine reads it. Arrows to the sides are always there: a foot does not say. */
            fun of(screen: AgentScreen) = Menu(
                screen.menu, sideways = true, screen.text.takeIf { screen.menu }, screen.dialog.takeIf { screen.menu },
                screen.request, screen.hidden, screen.picker,
            )
        }
    }

    /** D98. The result's address comes back as `<host>/tN`, ready to open. */
    suspend fun create(host: String, project: String, folder: String?, command: String, bases: List<String> = emptyList(), ticket: String? = null): ActionResult {
        val system = startsIn(host) ?: return NO_SYSTEM
        when (state().noStart(host)?.why) {
            NoStart.Why.NO_SYSTEM -> return NO_SYSTEM
            NoStart.Why.CANNOT -> return CANNOT
            NoStart.Why.NOT_RUNNING -> return NOT_RUNNING
            null -> Unit
        }
        val r = run(host) { actions.create(system, project, folder, command, bases, ticket) }
        // Whatever the machine calls it goes into commands from here on, so it has to be a name, and one of that system's (D187).
        val address = r.address?.takeIf { systems.find(it) == system }?.let { "$host/$it" }
        if (r.ok && r.why != "exists" && address != null) opened[address] = time.markNow()
        return r.copy(address = address)
    }

    /**
     * Opens a session that was cut off once more, with its conversation. It comes back under a new address, as [create] gives it; why = not_typed: it is
     * there, and the command for the conversation did not go in. A second tap meanwhile asks for nothing (why = busy).
     */
    suspend fun reopen(address: String): ActionResult {
        if (!reopening.add(address)) return BUSY
        try {
            if (Can.AGAIN !in state().can(address)) return CANNOT
            val (host, terminal) = ownerOf(address) to address.substringAfter('/')
            val system = systems.find(terminal) ?: return CANNOT
            val command = try { system.again(terminal) } catch (_: CannotThere) { return CANNOT }
            val at = connection(host) ?: return OFFLINE
            val reply = try { OwnReply.parseOrNull(at.exec(command)) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return UNCONFIRMED
            val new = reply.address?.takeIf { systems.find(it) == system }?.let { "$host/$it" }
            if (!reply.ok) return ActionResult(false, REOPEN_WHY[reply.why] ?: reply.why, null, emptyList())
            if (new != null) opened[new] = time.markNow()
            return ActionResult(new != null, if (new == null) "unconfirmed" else "not_typed".takeIf { reply.typed == false }, new, emptyList())
        } finally {
            reopening -= address
        }
    }

    private val reopening: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val opened = java.util.concurrent.ConcurrentHashMap<String, TimeMark>()

    /** The phone has opened this session a moment ago: its command has been typed, and what that starts may not be there yet. */
    fun justOpened(address: String): Boolean = opened[address]?.let { it.elapsedNow() < STARTS_WITHIN } == true

    /** How far that start has come ([SessionStart]). */
    suspend fun startup(address: String, launch: LaunchTicket) = on(address, Can.READ) {
        when (launch.program) {
            LaunchTicket.Program.CODEX -> actions.codexStartup(it, launch.ticket)
            LaunchTicket.Program.AGY -> actions.agyStartup(it, launch.ticket)
        }
    }

    /** Once more, as [next], in the shell that is back after an update. */
    suspend fun restart(address: String, launch: LaunchTicket, next: LaunchTicket) = on(address, Can.WORDS, Can.KEYS) {
        when (launch.program) {
            LaunchTicket.Program.CODEX -> actions.restartCodex(it, launch.ticket, next.ticket, next.command)
            LaunchTicket.Program.AGY -> actions.restartAgy(it, launch.ticket, next.ticket, next.command)
        }
    }

    /** D126: the new-session window's folders on [host] — where its sessions work, and under each base folder. */
    suspend fun folders(host: String, bases: List<String>): Folders? =
        startsIn(host)?.let { exec(host, actions.folders(it, bases)) }?.takeIf { it.ok }?.let { Folders(it.folders, it.bases, it.home) }

    /**
     * D144 · D159: the app's skills on [host] — [action] = status, install or remove; null when it cannot be reached.
     * Settings asks once, as it opens — often just as the app comes back and the machines other than the background
     * one are still reconnecting (2026-12-06: one machine showed "could not check" while the others answered).
     */
    suspend fun skill(host: String, action: String): SkillState? {
        if (connectionWithin(host, RECONNECT_WAIT_MS) == null) return null
        val there = state().systemsCan[host].orEmpty().keys + state().systems[host].orEmpty().keys // what keeps sessions there an agent opens them with
        return exec(host, actions.skill(action, if (action == "remove") emptyMap() else AppSkills.of(hc = HcSystem.name in there, own = OwnSystem.name in there)), RECONNECT_WAIT_MS)
            .takeIf { it.ok }?.let { SkillState(it.installed, it.current) }
    }

    data class SkillState(val installed: Boolean, val current: Boolean)

    /** [bases] keeps the order the machine gave (most used first); a null list = that base folder is not there. */
    data class Folders(val used: List<String>, val bases: Map<String, List<String>?>, val home: String?)

    private suspend fun connectionWithin(host: String, waitMs: Long): SshConnection? {
        var waited = 0L
        while (true) {
            connection(host)?.let { return it }
            if (waited >= waitMs) return null
            delay(500); waited += 500
        }
    }

    /** [takes] = what has to be possible with that session. [lost] = what to say when the machine was asked and its answer never came. */
    private suspend fun on(address: String, vararg takes: Can, lost: ActionResult = OFFLINE, build: (terminal: String) -> String): ActionResult {
        val can = state().can(address)
        return if (takes.any { it !in can }) CANNOT else run(ownerOf(address), lost) { build(address.substringAfter('/')) }
    }

    /** Nothing goes out where the phone does not know yet how to type. */
    private suspend fun run(host: String, lost: ActionResult = OFFLINE, build: () -> String): ActionResult {
        val command = try { build() } catch (_: CannotThere) { return CANNOT }
        return exec(host, command, lost = lost)
    }

    /** [waitMs] = how long to wait for the machine's connection; 0 = fail at once when it is not up. */
    private suspend fun exec(host: String, command: String, waitMs: Long = 0, lost: ActionResult = OFFLINE): ActionResult {
        val c = connectionWithin(host, waitMs) ?: return OFFLINE
        return try {
            // One that breaks off without a word may have done as asked, like one whose connection goes.
            c.exec(command).let { if (it.isBlank() && lost === UNCONFIRMED) lost else ActionResult.parse(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            lost
        }
    }

    /** There is no screen in this answer. Whatever the reason, for the person the machine does not answer, unless it was not asked at all. */
    private fun unread(answer: ActionResult) = if (answer === CANNOT) CANNOT else OFFLINE

    private companion object {
        val OFFLINE = ActionResult(false, "offline", null, emptyList())
        /** The words may have gone in before the connection went: nobody is told that they have not (D268). */
        val UNCONFIRMED = ActionResult(false, "unconfirmed", null, emptyList())
        val CHANGED = ActionResult(false, "changed", null, emptyList())
        val CANNOT = ActionResult(false, "cannot", null, emptyList())
        val BUSY = ActionResult(false, "busy", null, emptyList())

        /** Why one is not opened again, in words that do not say it of something else already. */
        val REOPEN_WHY = mapOf("exists" to "already_open", "live" to "already_open", "gone" to "not_there", "not_here" to "not_there")
        val NO_SYSTEM = ActionResult(false, "no-system", null, emptyList())
        val NOT_RUNNING = ActionResult(false, "not_running", null, emptyList())
        /** D245: where phone files go on a machine, under the login's home. */
        const val UPLOAD_DIR = "yorahm-files"
        val PICKER_WAIT = 8.seconds

        /** For the program of a new session to come up, on a slow machine too. */
        val STARTS_WITHIN = 20.seconds
        const val POLL_MS = 150L
        const val MAX_DOWNLOAD = 100L * 1024 * 1024 // D14
        const val RECONNECT_WAIT_MS = 15_000L

        /** A file or folder name kept as typed (Korean included) minus what breaks a path or a shell line. */
        fun safeName(name: String): String =
            name.replace(Regex("[/\\\\\\u0000-\\u001f'\"`$\\s]"), "_").trim().trimStart('.').ifEmpty { "file" }.take(120)
    }
}
